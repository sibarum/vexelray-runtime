package dev.vexelray.runtime.core;

import org.junit.jupiter.api.Test;
import sibarum.atchung.Topic;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Q11's additions in the runtime (clean-slate plan §2.9.1): a stage's payload (A1–A3), a stage that fires each time
 * (A4), and a daemon's {@code started} waited for as long as its stall (B6).
 */
final class StagePayloadTest {

    record Args(String file) {
    }

    record WindowKey(String id) {
    }

    record Put(String value) {
        static final Topic<Put> TOPIC = Topic.edge(Put.class);
    }

    private static final Lifecycle.Stage ARGS_PARSED =
            new Lifecycle.Stage("args-parsed", Lifecycle.Order.FORWARD, Lifecycle.Failure.HALT, Args.class);

    private static final Lifecycle.Stage WINDOW_OPENED = Lifecycle.Stage.each("window-opened", WindowKey.class);

    private static Host host() {
        return new Host(Launch.parse(new String[0], "demo", Set.of()), new RuntimeInfo("demo"), status -> { });
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(5, TimeUnit.SECONDS), "timed out");
    }

    // ---- A: a payload ---------------------------------------------------------------------------------------

    @Test
    void aStageHandsItsPayloadToAHookThatTakesItAndNotToOneThatDoesNot() {
        Lifecycle lc = new Lifecycle().declare(ARGS_PARSED);
        List<String> said = new ArrayList<>();
        lc.on("args-parsed", "cli", Args.class, args -> said.add("parsed " + args.file()));
        lc.on("args-parsed", "log", () -> said.add("parsed, unread"));
        lc.fire("args-parsed", new Args("a.txt"));
        assertEquals(List.of("parsed a.txt", "parsed, unread"), said);
    }

    @Test
    void aHookTakingAnotherTypeIsRefusedNamingBoth() {
        Lifecycle lc = new Lifecycle().declare(ARGS_PARSED);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> lc.on("args-parsed", "cli", String.class, s -> { }));
        assertTrue(e.getMessage().contains("java.lang.String"), e.getMessage());
        assertTrue(e.getMessage().contains(Args.class.getName()), e.getMessage());
    }

    @Test
    void aStageFiredWithoutItsPayloadOrWithAnotherIsRefused() {
        Lifecycle lc = new Lifecycle().declare(ARGS_PARSED);
        assertThrows(IllegalArgumentException.class, () -> lc.fire("args-parsed"));
        assertThrows(IllegalArgumentException.class, () -> lc.fire("args-parsed", "a.txt"));
        assertThrows(IllegalArgumentException.class, () -> lc.fire("started", new Args("a.txt")));
    }

    @Test
    void theBuiltInStagesCarryNothing() {
        for (Lifecycle.Stage s : Lifecycle.BUILT_IN) {
            assertEquals(Void.class, s.payload(), s.name());
            assertEquals(Lifecycle.Fires.ONCE, s.fires(), s.name());
        }
    }

    // ---- A4: each time --------------------------------------------------------------------------------------

    @Test
    void aStageThatFiresEachTimeHasAPayloadAndNoOrderOrFailureOfItsOwn() {
        assertThrows(IllegalArgumentException.class, () -> Lifecycle.Stage.each("window-opened", Void.class));
        assertThrows(IllegalArgumentException.class, () -> new Lifecycle.Stage("window-opened",
                Lifecycle.Order.REVERSE, Lifecycle.Failure.HALT, WindowKey.class, Lifecycle.Fires.EACH));
    }

    @Test
    void aStageThatFiresEachTimeIsHeardInTheDaemonsMailboxInArrivalOrderWithItsMail() throws Exception {
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch heard = new CountDownLatch(4);
        try (Host host = host()) {
            host.lifecycle().declare(WINDOW_OPENED);
            Daemons d = host.daemons();
            Daemons.Daemon tools = d.daemon("tools");
            d.mailbox(tools, "Tools#put", Put.TOPIC, (put, s) -> {
                said.add("put " + put.value() + " on " + Thread.currentThread().getName());
                heard.countDown();
            }, Daemons.CAPACITY);
            d.hook(host.lifecycle(), tools, "window-opened", WindowKey.class, key -> {
                said.add("opened " + key.id() + " on " + Thread.currentThread().getName());
                heard.countDown();
            });
            host.start();
            host.bus().publish(Put.TOPIC, new Put("one"));
            host.lifecycle().fire("window-opened", new WindowKey("main"));
            host.bus().publish(Put.TOPIC, new Put("two"));
            host.lifecycle().fire("window-opened", new WindowKey("tools"));
            await(heard);
        }
        assertEquals(List.of("put one on vexel-daemon-tools", "opened main on vexel-daemon-tools",
                "put two on vexel-daemon-tools", "opened tools on vexel-daemon-tools"), said);
    }

    @Test
    void aHookThatIgnoresTheEachPayloadIsAMailboxToo() throws Exception {
        CountDownLatch heard = new CountDownLatch(2);
        try (Host host = host()) {
            host.lifecycle().declare(WINDOW_OPENED);
            Daemons.Daemon tools = host.daemons().daemon("tools");
            host.daemons().hook(host.lifecycle(), tools, "window-opened", heard::countDown);
            host.start();
            host.lifecycle().fire("window-opened", new WindowKey("a"));
            host.lifecycle().fire("window-opened", new WindowKey("b"));
            await(heard);
        }
    }

    @Test
    void aComponentHearsAStageThatFiresEachTimeOnItsLaneInArrivalOrderWithItsMail() throws Exception {
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch heard = new CountDownLatch(4);
        String lane = dev.vexelray.runtime.api.Component.DEFAULT_LANE;
        try (Host host = host()) {
            host.lifecycle().declare(WINDOW_OPENED);
            Inboxes.of(host, "app.Tabs", lane, Put.TOPIC);       // @Hears(Put): the stage's topic is not listed
            Inboxes.mailbox(host, "app.Tabs", lane, "app.Tabs#put", Put.TOPIC, put -> {
                said.add("put " + put.value() + " on " + Thread.currentThread().getName());
                heard.countDown();
            }, Daemons.CAPACITY);
            Inboxes.hook(host, "app.Tabs", lane, "window-opened", WindowKey.class, key -> {
                said.add("opened " + key.id() + " on " + Thread.currentThread().getName());
                heard.countDown();
            });
            host.start();
            host.bus().publish(Put.TOPIC, new Put("one"));
            host.lifecycle().fire("window-opened", new WindowKey("main"));
            host.bus().publish(Put.TOPIC, new Put("two"));
            host.lifecycle().fire("window-opened", new WindowKey("tools"));
            await(heard);
        }
        assertEquals(List.of("put one on vexel-logic", "opened main on vexel-logic",
                "put two on vexel-logic", "opened tools on vexel-logic"), said);
    }

    @Test
    void aComponentsHookForAStageThatFiresOnceIsRegisteredAsBefore() {
        List<String> said = new ArrayList<>();
        try (Host host = host()) {
            host.lifecycle().declare(ARGS_PARSED);
            String lane = dev.vexelray.runtime.api.Component.DEFAULT_LANE;
            Inboxes.hook(host, "app.Cli", lane, "args-parsed", Args.class, a -> said.add("parsed " + a.file()));
            Inboxes.hook(host, "app.Cli", lane, "started", () -> said.add("started"));
            host.start();
            host.lifecycle().fire("args-parsed", new Args("a.txt"));
        }
        assertEquals(List.of("started", "parsed a.txt"), said);
    }

    @Test
    void aStageThatFiresEachTimeIsNotRegisteredAndNotFiredBeforeStarted() {
        Lifecycle lc = new Lifecycle(Duration.ofSeconds(5), sibarum.atchung.Atchung.create()).declare(WINDOW_OPENED);
        assertThrows(IllegalArgumentException.class, () -> lc.on("window-opened", "tools", () -> { }));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> lc.fire("window-opened", new WindowKey("main")));
        assertTrue(e.getMessage().contains("before started"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> lc.topic("started", Void.class));
    }

    // ---- B1–B3: after -----------------------------------------------------------------------------------------

    @Test
    void aPartComesAfterTheOnesItNamesGoingUpAndBeforeThemGoingDown() {
        Lifecycle lc = new Lifecycle();
        List<String> said = new ArrayList<>();
        for (String part : List.of("listener", "cache", "journal")) {    // registration order: listener first
            lc.on("started", part, () -> said.add("started " + part));
            lc.on("stopping", part, () -> said.add("stopping " + part));
        }
        lc.after("listener", List.of("journal"));
        lc.fire("started");
        lc.fire("stopping");
        assertEquals(List.of("started cache", "started journal", "started listener",
                "stopping listener", "stopping journal", "stopping cache"), said);
    }

    @Test
    void afterIsFollowedThroughAPartWithNoHookForTheStage() {
        Lifecycle lc = new Lifecycle();
        List<String> said = new ArrayList<>();
        lc.on("started", "c", () -> said.add("c"));
        lc.on("started", "a", () -> said.add("a"));
        lc.after("c", List.of("b"));      // b hooks nothing, and comes after a
        lc.after("b", List.of("a"));
        lc.fire("started");
        assertEquals(List.of("a", "c"), said);
    }

    @Test
    void aLoopOfAftersIsRefusedNamingBoth() {
        Lifecycle lc = new Lifecycle();
        lc.after("a", List.of("b"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> lc.after("b", List.of("a")));
        assertTrue(e.getMessage().contains("loop"), e.getMessage());
    }

    @Test
    void aDaemonsStartedHookWaitsForTheDaemonsItComesAfter() {
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        try (Host host = host()) {
            Daemons d = host.daemons();
            Daemons.Daemon listener = d.daemon("listener");
            Daemons.Daemon journal = d.daemon("journal");
            d.hook(host.lifecycle(), listener, "started", () -> said.add("bound"));
            d.hook(host.lifecycle(), journal, "started", () -> said.add("opened"));
            d.after(host.lifecycle(), listener, "journal");
            host.start();
        }
        assertEquals(List.of("opened", "bound"), said);
    }

    // ---- B6: a slow start -----------------------------------------------------------------------------------

    @Test
    void aDaemonsStartedHookIsWaitedForAsLongAsItsStallNotTheOwnBound() {
        try (Host host = host()) {
            Daemons d = host.daemons();
            Pacing patient = d.pacing().stall("10s");
            Daemons.Daemon replay = d.daemon("replay", false, patient);
            Daemons.Daemon flush = d.daemon("flush", false, patient);
            long ownBound = host.lifecycle().ownBound().toMillis();
            List<String> said = Collections.synchronizedList(new ArrayList<>());
            d.hook(host.lifecycle(), replay, "started", () -> {
                sleep(ownBound + 300);      // past the own bound, inside the stall
                said.add("replayed");
            });
            d.hook(host.lifecycle(), flush, "started", () -> said.add("after it"));
            host.start();
            assertEquals(List.of("replayed", "after it"), said);
        }
    }

    @Test
    void aDaemonsStartedHookPastItsStallFailsTheStart() {
        try (Host host = host()) {
            Daemons d = host.daemons();
            Daemons.Daemon replay = d.daemon("replay", false, d.pacing().stall("100ms"));
            d.hook(host.lifecycle(), replay, "started", () -> sleep(1_000));
            Lifecycle.HaltedStage e = assertThrows(Lifecycle.HaltedStage.class, host::start);
            assertTrue(e.getMessage().contains("did not run within 100 ms"), e.getMessage());
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

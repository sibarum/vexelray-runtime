package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Superseded;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Sender;
import sibarum.atchung.Topic;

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
 * Daemons as the runtime's unit, run from a hand-written wiring's calls: their threads, their mailboxes, their hooks,
 * and the ordered close (components.md section 14; clean-slate plan §2.4, §2.9).
 */
final class DaemonsTest {

    record Put(String value) {
        static final Topic<Put> TOPIC = Topic.edge(Put.class);
    }

    record Stored(String value) {
        static final Topic<Stored> TOPIC = Topic.edge(Stored.class);
    }

    record Slow(int steps) {
        static final Topic<Slow> TOPIC = Topic.edge(Slow.class);
    }

    private static Host host() {
        return new Host(Launch.parse(new String[0], "demo", Set.of()), new RuntimeInfo("demo"), status -> { });
    }

    private static <T> void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(5, TimeUnit.SECONDS), "timed out");
    }

    @Test
    void aStartedHookRunsOnTheDaemonsThreadBeforeItsFirstDelivery() throws Exception {
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch delivered = new CountDownLatch(1);
        try (Host host = host()) {
            Daemons.Daemon store = host.daemons().daemon("store");
            host.daemons().mailbox(store, "Store#put", Put.TOPIC, (put, s) -> {
                said.add("put " + put.value() + " on " + Thread.currentThread().getName());
                delivered.countDown();
            }, Daemons.CAPACITY);
            host.daemons().hook(host.lifecycle(), store, "started",
                    () -> said.add("started on " + Thread.currentThread().getName()));

            host.bus().publish(Put.TOPIC, new Put("early"));   // waits in the mailbox until the daemon is open
            host.start();
            await(delivered);
        }
        assertEquals(List.of("started on vexel-daemon-store", "put early on vexel-daemon-store"), said);
    }

    record Wake(String step) {
        static final Topic<Wake> TOPIC = Topic.state(Wake.class, Wake::step);
    }

    /**
     * {@code @Subscribe(key = ...)} on a daemon: each mailbox hears only its own key, and another key is never queued
     * for it (found by the knowledge engine's step daemons, which heard every step's wakes).
     */
    @Test
    void aKeyedMailboxHearsOnlyItsKeys() throws Exception {
        List<String> heard = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(2);
        try (Host host = host()) {
            Daemons d = host.daemons();
            for (String step : List.of("sequencer", "compactor")) {
                d.mailbox(d.daemon(step), step + "#wake", Wake.TOPIC, (wake, s) -> {
                    heard.add(step + " heard " + wake.step());
                    done.countDown();
                }, 64, null, java.util.Set.of(step));
            }
            host.start();
            host.bus().publish(Wake.TOPIC, new Wake("sequencer"));
            host.bus().publish(Wake.TOPIC, new Wake("compactor"));
            await(done);
            Thread.sleep(50);
        }
        assertEquals(java.util.Set.of("sequencer heard sequencer", "compactor heard compactor"),
                java.util.Set.copyOf(heard));
        assertEquals(2, heard.size(), heard.toString());
    }

    @Test
    void twoDaemonsTalkByMessagesOnly() throws Exception {
        List<String> heard = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(3);
        try (Host host = host()) {
            Daemons d = host.daemons();
            Daemons.Daemon store = d.daemon("store");
            Daemons.Daemon listener = d.daemon("listener");
            Sender<Stored> stored = d.sender(store, Stored.TOPIC);
            d.mailbox(store, "Store#put", Put.TOPIC, (put, s) -> stored.send(new Stored(put.value())), 64);
            d.mailbox(listener, "Listener#stored", Stored.TOPIC, (st, s) -> {
                heard.add(st.value());
                done.countDown();
            }, 64);
            host.start();
            for (String v : List.of("a", "b", "c")) {
                host.bus().publish(Put.TOPIC, new Put(v));
            }
            await(done);
        }
        assertEquals(List.of("a", "b", "c"), heard);
    }

    /**
     * The ordered close: a long delivery sees {@link Superseded#now()} answer true and returns, every {@code stopping}
     * hook then runs on its own daemon's thread in reverse order, and {@code stopped} runs after the threads have ended.
     */
    @Test
    void theCloseSupersedesThenStopsInReverseOnEachDaemonsThread() throws Exception {
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch working = new CountDownLatch(1);
        Host host = host();
        Daemons d = host.daemons();
        Daemons.Daemon first = d.daemon("first");
        Daemons.Daemon second = d.daemon("second");
        d.mailbox(second, "Second#slow", Slow.TOPIC, (slow, superseded) -> {
            working.countDown();
            for (int i = 0; i < slow.steps(); i++) {
                if (superseded.now()) {
                    said.add("superseded");
                    return;
                }
                sleep(5);
            }
            said.add("ran to the end");
        }, 64);
        for (Daemons.Daemon each : List.of(first, second)) {
            d.hook(host.lifecycle(), each, "stopping",
                    () -> said.add("stopping " + each.name() + " on " + Thread.currentThread().getName()));
            d.hook(host.lifecycle(), each, "stopped", () -> said.add("stopped " + each.name()));
        }
        host.start();
        host.bus().publish(Slow.TOPIC, new Slow(100_000));
        await(working);
        host.close();

        assertEquals(List.of("superseded",
                "stopping second on vexel-daemon-second", "stopping first on vexel-daemon-first",
                "stopped second", "stopped first"), said);
        assertTrue(first.ended() && second.ended());
        assertTrue(host.closeFailures().isEmpty(), host.closeFailures().toString());
    }

    @Test
    void aFailingStoppingHookIsReportedAndTheCloseContinues() {
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        Host host = host();
        Daemons d = host.daemons();
        Daemons.Daemon a = d.daemon("a");
        Daemons.Daemon b = d.daemon("b");
        d.hook(host.lifecycle(), a, "stopping", () -> said.add("a flushed"));
        d.hook(host.lifecycle(), b, "stopping", () -> {
            throw new IllegalStateException("disk full");
        });
        host.start();
        host.close();
        assertEquals(List.of("a flushed"), said);
        assertEquals(1, host.closeFailures().size());
        assertEquals("daemon b", host.closeFailures().get(0).part());
    }

    /** A headless runtime gives the main thread to its host, which may hand it to one daemon (plan §2.3). */
    @Test
    void aMainThreadDaemonRunsOnTheThreadThatAsksAndReturnsWhenClosed() throws Exception {
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch delivered = new CountDownLatch(1);
        Host host = host();
        Daemons.Daemon loop = host.daemons().daemon("loop", true);
        host.daemons().mailbox(loop, "Loop#put", Put.TOPIC, (put, s) -> {
            said.add(put.value() + " on " + Thread.currentThread().getName());
            delivered.countDown();
        }, 64);
        host.daemons().hook(host.lifecycle(), loop, "started",
                () -> said.add("started on " + Thread.currentThread().getName()));
        Thread runner = Thread.ofPlatform().name("the-main-thread").start(() -> {
            host.start();                   // on the main thread: the main daemon's started hook runs here, inline
            host.daemons().runOnMain();     // then its loop, until the close ends it
        });
        host.bus().publish(Put.TOPIC, new Put("x"));
        await(delivered);
        host.close();
        runner.join(5_000);
        assertEquals(List.of("started on the-main-thread", "x on the-main-thread"), said);
    }

    @Test
    void aRuntimeHasOneMainThread() {
        Daemons d = new Daemons(sibarum.atchung.Atchung.create());
        d.daemon("one", true);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> d.daemon("two", true));
        assertTrue(e.getMessage().contains("one") && e.getMessage().contains("two"), e.getMessage());
    }

    @Test
    void daemonsAreFixedOnceTheyStart() {
        Daemons d = new Daemons(sibarum.atchung.Atchung.create());
        d.start();
        assertThrows(IllegalStateException.class, () -> d.daemon("late"));
        d.close();
    }

    @Test
    void aDaemonsNameIsAName() {
        Daemons d = new Daemons(sibarum.atchung.Atchung.create());
        assertThrows(IllegalArgumentException.class, () -> d.daemon("two words"));
        d.daemon("store");
        assertThrows(IllegalArgumentException.class, () -> d.daemon("store"));
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

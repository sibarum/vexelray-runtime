package dev.vexelray.runtime.core;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The lifecycle's stages, order, thread and failure rules (clean-slate plan §2.9). */
final class LifecycleTest {

    @Test
    void everyRuntimeHasTheThreeBuiltInStages() {
        List<String> names = new Lifecycle().stages().stream().map(Lifecycle.Stage::name).toList();
        assertEquals(List.of("started", "stopping", "stopped"), names);
    }

    @Test
    void aForwardStageRunsInRegistrationOrderAndAReverseOneBackwards() {
        Lifecycle lc = new Lifecycle();
        List<String> said = new ArrayList<>();
        for (String part : List.of("a", "b", "c")) {
            lc.on("started", part, () -> said.add("started " + part));
            lc.on("stopping", part, () -> said.add("stopping " + part));
        }
        lc.fire("started");
        lc.fire("stopping");
        assertEquals(List.of("started a", "started b", "started c", "stopping c", "stopping b", "stopping a"), said);
    }

    /** The pattern for any kind of executable: a stage nobody built in, declared by a host and hooked the same way. */
    @Test
    void aKindOfExecutableDeclaresItsOwnStage() {
        Lifecycle lc = new Lifecycle().declare(new Lifecycle.Stage("args-parsed", Lifecycle.Order.FORWARD,
                Lifecycle.Failure.HALT));
        List<String> said = new ArrayList<>();
        lc.on("args-parsed", "cli", () -> said.add("parsed"));
        lc.fire("args-parsed");
        assertEquals(List.of("parsed"), said);
    }

    @Test
    void aHookForAStageNobodyDeclaredIsRefusedNamingIt() {
        Lifecycle lc = new Lifecycle();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> lc.on("window-opened", "app.Editor", () -> { }));
        assertTrue(e.getMessage().contains("window-opened"), e.getMessage());
        assertTrue(e.getMessage().contains("app.Editor"), e.getMessage());
    }

    @Test
    void aStageFiresOnce() {
        Lifecycle lc = new Lifecycle();
        lc.fire("started");
        assertTrue(lc.fired("started"));
        assertThrows(IllegalStateException.class, () -> lc.fire("started"));
        assertThrows(IllegalStateException.class, () -> lc.on("started", "late", () -> { }));
    }

    @Test
    void aHaltStageStopsAtTheFirstFailure() {
        Lifecycle lc = new Lifecycle();
        List<String> said = new ArrayList<>();
        lc.on("started", "a", () -> said.add("a"));
        lc.on("started", "b", () -> {
            throw new IllegalStateException("no disk");
        });
        lc.on("started", "c", () -> said.add("c"));
        Lifecycle.HaltedStage e = assertThrows(Lifecycle.HaltedStage.class, () -> lc.fire("started"));
        assertEquals("b", e.failed().part());
        assertEquals(List.of("a"), said);
    }

    /** One daemon's bad flush does not keep the others' data from reaching disk. */
    @Test
    void aContinueStageRunsEveryHookAndSaysWhatFailed() {
        Lifecycle lc = new Lifecycle();
        List<String> said = new ArrayList<>();
        lc.on("stopping", "a", () -> said.add("a"));
        lc.on("stopping", "b", () -> {
            throw new IllegalStateException("flush failed");
        });
        lc.on("stopping", "c", () -> said.add("c"));
        List<Lifecycle.Failed> failed = lc.fire("stopping");
        assertEquals(List.of("c", "a"), said);
        assertEquals(1, failed.size());
        assertEquals("b", failed.get(0).part());
    }

    @Test
    void aHookWithAnExecutorRunsThereAndIsWaitedFor() throws Exception {
        ExecutorService own = Executors.newSingleThreadExecutor(r -> new Thread(r, "own-thread"));
        try {
            Lifecycle lc = new Lifecycle();
            String[] ranOn = new String[1];
            lc.on("started", "part", own, () -> ranOn[0] = Thread.currentThread().getName());
            lc.fire("started");
            assertEquals("own-thread", ranOn[0]);
        } finally {
            own.shutdownNow();
        }
    }

    @Test
    void aHookItsExecutorNeverRunsFailsAfterTheBound() {
        Lifecycle lc = new Lifecycle(Duration.ofMillis(50));
        lc.on("stopping", "stuck", task -> { }, () -> { });
        List<Lifecycle.Failed> failed = lc.fire("stopping");
        assertEquals(1, failed.size());
        assertTrue(failed.get(0).toString().contains("did not run within"), failed.get(0).toString());
    }

    @Test
    void anAwareValueIsToldEveryStageByName() {
        Lifecycle lc = new Lifecycle().declare(new Lifecycle.Stage("listening", Lifecycle.Order.FORWARD,
                Lifecycle.Failure.HALT));
        List<String> heard = new ArrayList<>();
        lc.aware("pool", heard::add);
        lc.fire("started");
        lc.fire("listening");
        lc.fire("stopping");
        assertEquals(List.of("started", "listening", "stopping"), heard);
        assertFalse(lc.fired("stopped"));
    }

    @Test
    void aStageNameIsLowerCaseWordsJoinedByDashes() {
        assertThrows(IllegalArgumentException.class,
                () -> new Lifecycle.Stage("WindowOpened", Lifecycle.Order.FORWARD, Lifecycle.Failure.HALT));
        assertThrows(IllegalArgumentException.class, () -> new Lifecycle().declare(
                new Lifecycle.Stage("started", Lifecycle.Order.REVERSE, Lifecycle.Failure.HALT)));
    }
}

package dev.vexelray.runtime.host;

import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.core.Wiring;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A runtime launched in the background of a process that is not its own ({@link Background}). */
final class BackgroundTest {

    static final Duration WITHIN = Duration.ofSeconds(30);

    /** A runtime whose one daemon says when it starts and stops, after {@code building} has run. */
    static final class Said extends Wiring {
        final List<String> said = new CopyOnWriteArrayList<>();
        Runnable building = () -> { };
        Runnable started = () -> { };

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("said", Set.of("said.greeting"));
        }

        @Override
        public void run(Host host) {
            building.run();
            var daemon = host.daemons().daemon("said");
            host.daemons().hook(host.lifecycle(), daemon, "started", () -> {
                started.run();
                said.add("started " + host.setting("said.greeting", "-"));
            });
            host.daemons().hook(host.lifecycle(), daemon, "stopping", () -> said.add("stopping"));
        }
    }

    @Test
    void itReturnsOnceTheRuntimeRunsAndStopClosesIt() throws Exception {
        Said wiring = new Said();
        Background b = Background.launch(wiring, WITHIN, "--said.greeting=hi");
        assertEquals(List.of("started hi"), wiring.said);
        assertFalse(b.ended().isDone());
        assertEquals(0, b.stop(WITHIN));
        assertEquals(0, b.stop(WITHIN), "stopping again answers the same");
        assertEquals(List.of("started hi", "stopping"), wiring.said);
        assertEquals(0, b.ended().get(1, TimeUnit.SECONDS));
        b.close();
    }

    @Test
    void aRuntimeThatStopsItselfIsHeardToEnd() throws Exception {
        Background b = Background.launch(new Said(), WITHIN);
        b.host().stop(3, "enough");
        assertEquals(3, b.ended().get(30, TimeUnit.SECONDS));
        IllegalStateException e = assertThrows(IllegalStateException.class, b::close);
        assertTrue(e.getMessage().contains("status 3"), e.getMessage());
    }

    @Test
    void aFailedStartSaysItsStatusOrItsCause() {
        Said hook = new Said();
        hook.started = () -> {
            throw new IllegalStateException("no disk");
        };
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> Background.launch(hook, WITHIN));
        assertTrue(e.getMessage().contains("said did not start") && e.getMessage().contains("status "
                + Headless.START_FAILED), e.getMessage());

        e = assertThrows(IllegalStateException.class, () -> Background.launch(new Said(), WITHIN, "--nonsense"));
        assertTrue(e.getMessage().contains("status " + Headless.USAGE), e.getMessage());

        Said thrown = new Said();
        IllegalArgumentException cause = new IllegalArgumentException("no such address");
        thrown.building = () -> {
            throw cause;
        };
        assertSame(cause, assertThrows(IllegalStateException.class, () -> Background.launch(thrown, WITHIN)).getCause());
    }

    /** A start that takes too long is given up on, and the runtime is closed when it can be, not left running. */
    @Test
    void aStartThatTakesTooLongIsStopped() throws Exception {
        Said slow = new Said();
        CountDownLatch release = new CountDownLatch(1);
        slow.building = () -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        assertThrows(IllegalStateException.class, () -> Background.launch(slow, Duration.ofMillis(100)));
        release.countDown();
        long deadline = System.nanoTime() + WITHIN.toNanos();
        while (Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.getName().equals("vexel-background-said"))) {
            assertTrue(System.nanoTime() < deadline, "the runtime still runs");
            Thread.sleep(10);
        }
    }
}

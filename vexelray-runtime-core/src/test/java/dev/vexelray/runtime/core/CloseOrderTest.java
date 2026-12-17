package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Component;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import sibarum.atchung.Topic;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The lanes stop before any component on them is closed, so a component's {@code close()} never frees what one of its
 * own handlers is still using.
 */
@Timeout(30)
final class CloseOrderTest {

    private static final Topic<String> WORK = Topic.edge("test.close.work", String.class);

    private static Host host(String... args) {
        return new Host(Launch.parse(args, "demo", Set.of()), new RuntimeInfo("demo"));
    }

    /** A component closed while its handler runs on a lane of its own: the handler returns first. */
    @Test
    void aComponentIsClosedOnlyOnceItsHandlerOnANamedLaneHasReturned() throws Exception {
        List<String> said = new CopyOnWriteArrayList<>();
        CountDownLatch inside = new CountDownLatch(1);
        Host host = host();
        Inboxes.mailbox(host, "test.Physics", "physics", "test.Physics#step", WORK, w -> {
            said.add("step begins");
            inside.countDown();
            busyFor(300);
            said.add("step returned");
        }, 16);
        host.disposer().register(() -> said.add("closed"));
        host.start();

        host.bus().publish(WORK, "step");
        assertTrue(inside.await(5, TimeUnit.SECONDS), "the step never began");
        host.close();

        assertEquals(List.of("step begins", "step returned", "closed"), said);
    }

    /** The same on the logic lane, and where the ticks run on the closing thread: what was queued finds it open. */
    @ParameterizedTest
    @ValueSource(strings = {"--logic=thread", "--logic=main"})
    void theLastTickIsDeliveredBeforeAComponentIsClosed(String where) {
        List<String> said = new CopyOnWriteArrayList<>();
        Host host = host(where);
        Inboxes.mailbox(host, "test.Writer", Component.DEFAULT_LANE, "test.Writer#write", WORK, w -> {
            busyFor(50);
            said.add(w);
        }, 16);
        host.disposer().register(() -> said.add("closed"), Component.DEFAULT_LANE);
        host.start();

        host.bus().publish(WORK, "one");
        host.bus().publish(WORK, "two");
        host.close();

        assertEquals(List.of("one", "two", "closed"), said);
    }

    /** A job in flight is waited for too, before any part is closed. */
    @Test
    void aJobInFlightReturnsBeforeAnyPartIsClosed() throws Exception {
        List<String> said = new CopyOnWriteArrayList<>();
        CountDownLatch inside = new CountDownLatch(1);
        Host host = host();
        Jobs.effect(host, "test.Save", WORK, w -> {
            inside.countDown();
            busyFor(300);
            said.add("saved");
        });
        host.disposer().register(() -> said.add("closed"));
        host.start();

        host.bus().publish(WORK, "save");
        assertTrue(inside.await(5, TimeUnit.SECONDS), "the job never began");
        host.close();

        assertEquals(List.of("saved", "closed"), said);
    }

    /**
     * A lane that outstays its bound: the close goes on without it, its component is left open, a component on another
     * lane is closed, and nothing more is delivered to either once the wedged handler returns.
     */
    @Test
    void aComponentWhoseLaneOutstaysTheBoundIsLeftOpenAndTheRestAreClosed() throws Exception {
        List<String> said = new CopyOnWriteArrayList<>();
        CountDownLatch inside = new CountDownLatch(1);
        AtomicBoolean release = new AtomicBoolean();
        AtomicReference<Thread> lane = new AtomicReference<>();
        Host host = host();
        host.disposer().register(() -> said.add("device closed"));
        Inboxes.mailbox(host, "test.Physics", "physics", "test.Physics#step", WORK, w -> {
            said.add("physics " + w);
            lane.set(Thread.currentThread());
            inside.countDown();
            while (!release.get()) {
                Thread.onSpinWait();
            }
        }, 16);
        host.disposer().register(() -> said.add("physics closed"), "physics");
        Inboxes.mailbox(host, "test.Writer", Component.DEFAULT_LANE, "test.Writer#write", WORK, w ->
                said.add("writer " + w), 16);
        host.disposer().register(() -> said.add("writer closed"), Component.DEFAULT_LANE);
        host.start();
        host.bus().publish(WORK, "one");
        assertTrue(inside.await(5, TimeUnit.SECONDS), "the step never began");
        host.bus().publish(WORK, "two");

        long began = System.nanoTime();
        host.close();
        long took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began);

        release.set(true);
        lane.get().join(5_000);
        assertFalse(lane.get().isAlive(), "the lane's thread did not end once its handler returned");
        assertEquals(Set.of("physics one", "writer one", "writer closed", "device closed"), Set.copyOf(said));
        assertEquals(4, said.size(), said.toString());
        assertTrue(took < 5_000, "the close took " + took + " ms");
    }

    /** Work that no interrupt ends early, as a GPU step is. */
    private static void busyFor(long millis) {
        long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        while (System.nanoTime() - until < 0) {
            Thread.onSpinWait();
        }
    }
}

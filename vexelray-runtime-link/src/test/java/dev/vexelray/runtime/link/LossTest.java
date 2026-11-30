package dev.vexelray.runtime.link;

import org.junit.jupiter.api.Test;
import sibarum.elektro.queue.netcode.reliable.ReliableTransport;
import sibarum.elektro.queue.netcode.sim.SimParams;
import sibarum.elektro.queue.netcode.sim.SimTransport;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The link under loss (clean-slate plan R5's acceptance, "robust under loss"): the same conversation over a link whose
 * frames are dropped, duplicated, delayed and reordered by elektro-Q's {@code SimTransport}, under its reliable layer
 * ({@code ReliableTransport}), which resends what is lost and drops what is doubled; and, past what any connection
 * holds, a child process restarted while its parent goes on sending, the parent's outbox carrying what it sent. Run
 * through the two-runtime harness ({@link Runtimes}).
 */
final class LossTest {

    /** 25% of frames lost, 5% doubled, 15 ms ± 10 ms each way, so frames overtake each other: a seed, for a replay. */
    static final SimParams LOSSY = new SimParams(15, 10, 0.25, 0.05, 7);

    /** Each end's raw transport impaired, under the reliable layer; each simulator kept in {@code sims}. */
    static Link.Wrap impaired(List<SimTransport> sims) {
        return (raw, server) -> {
            SimTransport sim = new SimTransport(raw, LOSSY);
            sims.add(sim);
            return ReliableTransport.of(sim, server ? ReliableTransport.Role.SERVER : ReliableTransport.Role.CLIENT,
                    20, 5_000);
        };
    }

    /**
     * What found elektro-Q's handshake race (fixed there, 2026-11-30): {@code DefaultConduit} sends its hello the moment
     * a peer connects, which over {@code ReliableTransport} is when the server takes the client's {@code CONNECT}, so
     * under jitter the hello could reach the child before the {@code ACCEPT}. The child dropped it and acknowledged it
     * anyway, and the ordered channel waited for it for ever: no ping, or none past some point, was ever answered.
     */
    @Test
    void theConversationIsAnsweredOnceEachAndInOrderOverALossyLink() throws Exception {
        ProcessTest.Parent parent = new ProcessTest.Parent(Link.Transport.LOCAL, true, 0);
        parent.in = Link.In.SAME_PROCESS;
        List<SimTransport> sims = new java.util.concurrent.CopyOnWriteArrayList<>();
        parent.wrap = impaired(sims);
        try (Runtimes.Running app = parent.launch()) {
            for (int n = 1; n <= 50; n++) {
                ProcessTest.ping(app, n);
            }
            app.await(LinkTest.Pong.TOPIC, 50, Duration.ofSeconds(60));
            Thread.sleep(300);      // room for a late duplicate, which must not arrive
            assertEquals(IntStream.rangeClosed(1, 50).map(n -> n * 10).boxed().toList(),
                    app.heard(LinkTest.Pong.TOPIC).stream().map(LinkTest.Pong::n).toList(),
                    "every ping answered, once, in order, though a quarter of the frames were lost and some doubled");
            long dropped = sims.stream().mapToLong(s -> s.stats().dropped()).sum();
            long doubled = sims.stream().mapToLong(s -> s.stats().duplicated()).sum();
            assertEquals(2, sims.size(), "both ends impaired");
            assertTrue(dropped > 0 && doubled > 0, "frames were really lost (" + dropped + ") and doubled ("
                    + doubled + ")");
            assertEquals(0, app.stop());
        }
    }

    /** What the parent sends while its child process is down is held, and sent to it once it is started again. */
    @Test
    void theOutboxCarriesWhatIsSentWhileAChildProcessIsRestarted() throws Exception {
        ProcessTest.Parent parent = new ProcessTest.Parent(Link.Transport.UDS, true, 1);
        parent.outbox = 2;
        try (Runtimes.Running app = parent.launch()) {
            ProcessTest.ping(app, -2);      // the child fails, and is started again after its backoff
            assertEquals(3, app.awaitExit("worker", ProcessTest.WAIT).status());
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (parent.child.open() && System.nanoTime() < until) {
                Thread.sleep(5);        // the transport's report of the dropped link, on its own thread
            }
            assertFalse(parent.child.open(), "the link is down");
            for (int n = 5; n <= 7; n++) {
                ProcessTest.ping(app, n);
            }
            int[] counts = parent.child.outboxCounts();
            assertEquals(2, counts[0], "held while the child is down");
            assertEquals(1, counts[1], "the third past the capacity of 2, refused and counted");

            List<LinkTest.Pong> pongs = ProcessTest.pongs(app, 2);
            assertEquals(List.of(50, 60), pongs.stream().map(LinkTest.Pong::n).toList(),
                    "sent to the restarted child, in order, once it was ready");
            long second = parent.child.pids().get(1);
            assertTrue(pongs.stream().allMatch(p -> p.thread().equals("vexel-daemon-worker@" + second)),
                    pongs.toString());
            assertEquals(0, parent.child.outboxCounts()[0], "drained");
            assertEquals(0, app.stop());
        }
    }
}

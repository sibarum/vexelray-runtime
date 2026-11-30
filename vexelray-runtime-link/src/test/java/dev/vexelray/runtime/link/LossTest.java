package dev.vexelray.runtime.link;

import dev.vexelray.runtime.host.HeadlessHost;
import org.junit.jupiter.api.Test;
import sibarum.elektro.queue.netcode.reliable.ReliableTransport;
import sibarum.elektro.queue.netcode.sim.SimParams;
import sibarum.elektro.queue.netcode.sim.SimTransport;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The link under loss (clean-slate plan R5's acceptance, "robust under loss"): the same conversation over a link whose
 * frames are dropped, duplicated, delayed and reordered by elektro-Q's {@code SimTransport}, under its reliable layer
 * ({@code ReliableTransport}), which resends what is lost and drops what is doubled; and, past what any connection
 * holds, a child process restarted while its parent goes on sending, the parent's outbox carrying what it sent.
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
     * <b>Disabled</b> (2026-11-30): elektro-Q's {@code ReliableTransport} does not yet keep a reliable-ordered stream
     * whole under {@code SimTransport}. Over the in-VM transport, latency alone passes; jitter alone (frames reordered,
     * none lost) stalls the stream for good after some messages, and so does loss; and elektro-Q alone, with no
     * runtime code, a server emitting 50 messages to a client, stalls in 11 seeds of 12 at 25% loss. Waiting after the
     * connection before sending does not help, so it is not only the handshake. To be enabled when elektro-Q's
     * netcode is fixed (clean-slate plan R5, "robust under loss").
     */
    @org.junit.jupiter.api.Disabled("elektro-Q's ReliableTransport stalls a reliable-ordered stream under SimTransport"
            + " reordering or loss; see the javadoc")
    @Test
    void theConversationIsAnsweredOnceEachAndInOrderOverALossyLink() throws Exception {
        ProcessTest.Parent parent = new ProcessTest.Parent(Link.Transport.LOCAL, true, 0);
        parent.in = Link.In.SAME_PROCESS;
        List<SimTransport> sims = new java.util.concurrent.CopyOnWriteArrayList<>();
        parent.wrap = impaired(sims);
        CompletableFuture<Integer> status = parent.launch();
        HeadlessHost host = parent.running();
        for (int n = 1; n <= 50; n++) {
            parent.ping(n);
        }
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (parent.pongs.size() < 50 && System.nanoTime() < until) {
            Thread.sleep(20);
        }
        Thread.sleep(300);      // room for a late duplicate, which must not arrive
        List<Integer> heard = parent.pongs.stream().map(LinkTest.Pong::n).toList();
        assertEquals(IntStream.rangeClosed(1, 50).map(n -> n * 10).boxed().toList(), heard,
                "every ping answered, once, in order, though a quarter of the frames were lost and some doubled");
        long dropped = sims.stream().mapToLong(s -> s.stats().dropped()).sum();
        long doubled = sims.stream().mapToLong(s -> s.stats().duplicated()).sum();
        assertEquals(2, sims.size(), "both ends impaired");
        assertTrue(dropped > 0 && doubled > 0, "frames were really lost (" + dropped + ") and doubled (" + doubled
                + ")");
        host.stop();
        assertEquals(0, status.get(60, TimeUnit.SECONDS));
    }

    /** What the parent sends while its child process is down is held, and sent to it once it is started again. */
    @Test
    void theOutboxCarriesWhatIsSentWhileAChildProcessIsRestarted() throws Exception {
        ProcessTest.Parent parent = new ProcessTest.Parent(Link.Transport.UDS, true, 1);
        parent.outbox = 2;
        CompletableFuture<Integer> status = parent.launch();
        HeadlessHost host = parent.running();
        long first = parent.child.pids().get(0);

        parent.ping(-2);        // the child fails, and is started again after its backoff
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while ((parent.child.open() || ProcessHandle.of(first).map(ProcessHandle::isAlive).orElse(false))
                && System.nanoTime() < until) {
            Thread.sleep(5);
        }
        assertTrue(!parent.child.open(), "the link is down");
        for (int n = 5; n <= 7; n++) {
            parent.ping(n);
        }
        int[] counts = parent.child.outboxCounts();
        assertEquals(2, counts[0], "held while the child is down");
        assertEquals(1, counts[1], "the third past the capacity of 2, refused and counted");

        until = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (parent.pongs.size() < 2 && System.nanoTime() < until) {
            Thread.sleep(20);
        }
        List<String> threads = new ArrayList<>();
        parent.pongs.forEach(p -> threads.add(p.thread()));
        assertEquals(List.of(50, 60), parent.pongs.stream().map(LinkTest.Pong::n).toList(),
                "sent to the restarted child, in order, once it was ready");
        long second = parent.child.pids().get(1);
        assertEquals(List.of("vexel-daemon-worker@" + second, "vexel-daemon-worker@" + second), threads);
        assertEquals(0, parent.child.outboxCounts()[0], "drained");
        host.stop();
        assertEquals(0, status.get(60, TimeUnit.SECONDS));
    }
}

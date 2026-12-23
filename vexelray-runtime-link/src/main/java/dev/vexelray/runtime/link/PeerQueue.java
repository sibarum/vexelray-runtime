package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Host;
import sibarum.probe.Log;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * What waits to be written to one peer, and the writer that empties it (clean-slate plan Q23, Q24): an accept end's peer
 * and a many end's link each have one while connected. A send only queues, so a peer that reads slowly, or not at all,
 * holds up neither the daemon that sent nor another peer. Past its capacity a message is refused and reported as
 * {@link Overflow}, never waited for.
 */
final class PeerQueue {

    private static final Log LOG = Log.of("runtime.link");

    /** Writes one message to the peer's connection, which may block; throws when it fails. */
    interface Out {
        void emit(Link.Carried<?> carried, Object message);
    }

    private final Host host;
    private final Peer peer;
    private final int capacity;
    private final Out out;
    private final Runnable failed;
    private final Outbox outbox;
    /** How many were refused for this peer so far, which outlives a connection when the peer does. */
    private final AtomicLong refused;
    private boolean full;
    private boolean ended;
    private boolean written;
    private volatile boolean closing;
    private volatile Thread writer;

    /** {@code failed} runs on the writer when the connection fails under a write. */
    PeerQueue(Host host, Peer peer, int capacity, AtomicLong refused, Out out, Runnable failed) {
        this.host = host;
        this.peer = peer;
        this.capacity = capacity;
        this.refused = refused;
        this.out = out;
        this.failed = failed;
        this.outbox = new Outbox(capacity);
    }

    void start() {
        writer = Thread.ofVirtual().name("vexel-peer-" + peer.name()).start(this::write);
    }

    /** Queue {@code message}; when the queue is full, refuse it and say so, once each time it fills. */
    <T> void offer(Link.Carried<T> carried, Object message) {
        Overflow report = null;
        synchronized (this) {
            if (ended || closing) {
                return;
            }
            @SuppressWarnings("unchecked") T typed = (T) message;
            if (outbox.hold(carried, typed)) {
                notifyAll();
                return;
            }
            long n = refused.incrementAndGet();
            if (!full) {
                full = true;
                report = new Overflow(peer, carried.topic().name(), Overflow.FULL, n);
            }
        }
        if (report != null) {
            LOG.warn("{}'s peer {} is sent faster than it reads: its queue of {} is full, and what is sent to it is"
                    + " refused", host.info().name(), peer, capacity);
            host.bus().publish(Overflow.TOPIC, report);
        }
    }

    private void write() {
        while (true) {
            List<Outbox.Held> batch = new ArrayList<>();
            synchronized (this) {
                while (outbox.size() == 0 && !ended && !closing) {
                    try {
                        wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (ended || outbox.size() == 0) {
                    written = true;
                    notifyAll();
                    return;
                }
                outbox.drain((c, m) -> batch.add(new Outbox.Held(c, m)));
                full = false;
            }
            for (Outbox.Held held : batch) {
                try {
                    out.emit(held.carried(), held.event());
                } catch (Bounded.TooLarge e) {
                    LOG.error("{} could not send {} to {}: {}", host.info().name(), held.carried().topic().name(),
                            peer, e.getMessage());
                    host.bus().publish(Overflow.TOPIC, new Overflow(peer, held.carried().topic().name(),
                            Overflow.TOO_LARGE, refused.incrementAndGet()));
                } catch (RuntimeException e) {
                    failed.run();
                    return;
                }
            }
        }
    }

    /** Whether it was asked to close: it takes nothing more, and what it holds is still written. */
    boolean isClosing() {
        return closing;
    }

    /**
     * Take nothing more, write what is queued within {@link Acceptor#CLOSE_BOUND}, then run {@code drop}, on a thread of
     * its own. Nothing, if it was closing or had ended.
     */
    void close(Runnable drop) {
        synchronized (this) {
            if (closing || ended) {
                return;
            }
            closing = true;
            notifyAll();
        }
        Thread.ofVirtual().name("vexel-peer-close-" + peer.name()).start(() -> {
            if (!awaitWritten(Acceptor.CLOSE_BOUND)) {
                LOG.warn("{} closes its peer {} with messages it did not read in {} ms", host.info().name(), peer,
                        Acceptor.CLOSE_BOUND.toMillis());
            }
            drop.run();
            interrupt();
        });
    }

    /** End a write the connection's own drop does not: an in-VM peer's full inbox holds one. */
    void interrupt() {
        Thread w = writer;
        if (w != null) {
            w.interrupt();
        }
    }

    /** Wait until the writer has written everything, or the peer has gone; false if {@code within} passed first. */
    private synchronized boolean awaitWritten(Duration within) {
        long until = System.nanoTime() + within.toNanos();
        while (!written && !ended) {
            long left = (until - System.nanoTime() + 999_999) / 1_000_000;
            if (left <= 0) {
                return false;
            }
            try {
                wait(left);
            } catch (InterruptedException e) {
                return false;
            }
        }
        return true;
    }

    /** Stop: drop what is queued and end the writer; how many were dropped. */
    synchronized int end() {
        ended = true;
        notifyAll();
        return outbox.discard();
    }
}

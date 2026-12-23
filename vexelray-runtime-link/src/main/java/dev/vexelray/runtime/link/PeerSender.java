package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import sibarum.atchung.Sender;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * How a daemon sends a topic down its runtime's accept ends, and up its connect ends declared many (clean-slate plan
 * Q23, Q24): to one peer, by the end it is linked by, or to every peer that hears it. Over {@link Sender}s of the daemon's own, one per end, so a send belongs to the
 * daemon's round as any send does; the end then queues it for the peer. A peer whose queue is full is not waited for:
 * the message is refused and reported as {@link Overflow}, which the sender may hear.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class PeerSender<T> {

    private final Map<String, Sender<Peered<T>>> byEnd = new LinkedHashMap<>();

    /** Over one sender per end, each on {@link Peers#to} for its end and the topic. */
    public PeerSender(List<Sender<Peered<T>>> senders) {
        for (Sender<Peered<T>> s : senders) {
            byEnd.put(Peers.endOf(s.topic()), s);
        }
        if (byEnd.isEmpty()) {
            throw new IllegalArgumentException("a PeerSender sends down at least one accept end");
        }
    }

    /** Over one end's sender. */
    public PeerSender(Sender<Peered<T>> sender) {
        this(List.of(Objects.requireNonNull(sender, "sender")));
    }

    /** Send {@code message} to {@code peer} alone. A peer that has gone is not sent anything. */
    public void send(Peer peer, T message) {
        Objects.requireNonNull(message, "message");
        endOf(peer).send(new Peered<>(peer, message));
    }

    /**
     * Close {@code peer}'s link, and leave every other peer's up: for a peer that may not stay, such as one whose login
     * failed. It takes its place among the daemon's sends, on this sender or another.
     *
     * <ul>
     *   <li>What was sent to the peer before is written first, within {@link Acceptor#CLOSE_BOUND}; a peer that does
     *       not read is cut off then. What is sent to it after is dropped.</li>
     *   <li>Nothing more is heard from it, but what is already in a mailbox is still delivered.</li>
     *   <li>Its {@link LinkState} is then {@link LinkState#CLOSED}. A peer that has gone already is ignored.</li>
     * </ul>
     *
     * <p>The peer is not told why: send it that first. Its connect end sees a dropped link and tries again, as a new
     * peer, so this does not keep a program out.
     */
    public void close(Peer peer) {
        endOf(peer).send(new Peered<>(peer, null));
    }

    private Sender<Peered<T>> endOf(Peer peer) {
        Objects.requireNonNull(peer, "peer");
        Sender<Peered<T>> s = byEnd.get(peer.end());
        if (s == null) {
            throw new IllegalArgumentException(peer + " came by the end " + peer.end() + ", which does not carry "
                    + "this topic down: " + byEnd.keySet());
        }
        return s;
    }

    /** Send {@code message} to every peer, of every end, that hears its topic. */
    public void sendAll(T message) {
        Objects.requireNonNull(message, "message");
        for (Sender<Peered<T>> s : byEnd.values()) {
            s.send(new Peered<>(null, message));
        }
    }
}

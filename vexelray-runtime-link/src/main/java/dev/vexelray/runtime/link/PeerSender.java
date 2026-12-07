package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import sibarum.atchung.Sender;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * How a daemon sends a topic down its runtime's accept ends (clean-slate plan Q23): to one peer, down the end it came
 * by, or to every peer that hears it. Over {@link Sender}s of the daemon's own, one per end, so a send belongs to the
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
        Objects.requireNonNull(peer, "peer");
        Objects.requireNonNull(message, "message");
        Sender<Peered<T>> s = byEnd.get(peer.end());
        if (s == null) {
            throw new IllegalArgumentException(peer + " came by the end " + peer.end() + ", which does not carry "
                    + "this topic down: " + byEnd.keySet());
        }
        s.send(new Peered<>(peer, message));
    }

    /** Send {@code message} to every peer, of every end, that hears its topic. */
    public void sendAll(T message) {
        Objects.requireNonNull(message, "message");
        for (Sender<Peered<T>> s : byEnd.values()) {
            s.send(new Peered<>(null, message));
        }
    }
}

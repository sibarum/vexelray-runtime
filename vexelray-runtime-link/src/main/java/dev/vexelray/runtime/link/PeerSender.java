package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import sibarum.atchung.Sender;

import java.util.Objects;

/**
 * How a daemon sends a topic down an accept end (clean-slate plan Q23): to one peer, or to every peer that hears it.
 * Over a {@link Sender} of the daemon's own, so a send belongs to the daemon's round as any send does; the accept end
 * then queues it for the peer. A peer whose queue is full is not waited for: the message is refused and reported as
 * {@link Overflow}, which the sender may hear.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class PeerSender<T> {

    private final Sender<Peered<T>> sender;

    /** Over {@code sender}, a sender on {@link Peers#to} for the end and topic. */
    public PeerSender(Sender<Peered<T>> sender) {
        this.sender = Objects.requireNonNull(sender, "sender");
    }

    /** Send {@code message} to {@code peer} alone. A peer that has gone is not sent anything. */
    public void send(Peer peer, T message) {
        sender.send(new Peered<>(Objects.requireNonNull(peer, "peer"), Objects.requireNonNull(message, "message")));
    }

    /** Send {@code message} to every peer of the end that hears its topic. */
    public void sendAll(T message) {
        sender.send(new Peered<>(null, Objects.requireNonNull(message, "message")));
    }
}

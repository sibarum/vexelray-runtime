package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;

/**
 * A peer connected to an accept end (clean-slate plan Q23, ruled A): its link's key and its name. A daemon that hears a
 * topic from an accept end is handed the peer that sent each message, and answers that peer alone with
 * {@link PeerSender#send}. A value of this runtime, never sent over a link.
 *
 * @param end     the accept end's name
 * @param id      the peer's number on that end, unique while the end is open; a peer that reconnects is a new one
 * @param runtime the peer runtime's name, as it said when it connected
 */
@Stability(Stability.Level.EXPERIMENTAL)
public record Peer(String end, long id, String runtime) {

    /** The peer's link name, {@code <end>-<id>}: its key in {@link LinkState}. */
    public String name() {
        return end + "-" + id;
    }

    @Override
    public String toString() {
        return name() + " (" + runtime + ")";
    }
}

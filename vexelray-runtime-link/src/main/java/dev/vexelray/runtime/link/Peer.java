package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import sibarum.intrabuf.annotation.IntrabufMessage;

/**
 * A peer connected to an accept end, or one a connect end declared many connects to (clean-slate plan Q23, Q24): its
 * link's key and its name. A daemon that hears a
 * topic from an accept end is handed the peer that sent each message, and answers that peer alone with
 * {@link PeerSender#send}. A value of this runtime: a link never carries it to the peer it names. It is an intrabuf
 * record so that what reports on a peer, such as {@link Overflow}, is one a daemon may hear.
 *
 * @param end     the name of the end it is linked by
 * @param id      its number on that end. An accept end's is unique while the end is open, and a peer that reconnects is a
 *                new one; a many end's is its address's place in the list, from 0, and does not change
 * @param runtime for an accept end's, the peer runtime's name, as it said when it connected; else empty
 */
@IntrabufMessage(name = "vexelray.link.Peer")
@Stability(Stability.Level.EXPERIMENTAL)
public record Peer(String end, long id, String runtime) {

    /**
     * The peer at the other end of link {@code index} of a connect end declared many (clean-slate plan Q24): the
     * {@code index}th of its addresses, from 0. A daemon may so send to it before it has heard anything from it.
     */
    public static Peer at(String end, int index) {
        return new Peer(end, index, "");
    }

    /** The peer's link name, {@code <end>-<id>}: its key in {@link LinkState}. */
    public String name() {
        return end + "-" + id;
    }

    @Override
    public String toString() {
        return runtime.isEmpty() ? name() : name() + " (" + runtime + ")";
    }
}

package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.api.TopicKind;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/**
 * A message an accept end could not send to a peer (clean-slate plan Q23, the engine's G3 and G4), on the bus of the
 * runtime that sent it. A send is never waited for: a peer whose queue is full has the message refused, and the
 * application decides what that peer deserves (the knowledge engine ends that client's feed). Reported once each time
 * a peer's queue fills, with the count refused so far, not once per message.
 *
 * <p><b>A keyed state</b>, one value per peer and topic ({@link #key}), as {@link LinkState} is one per link: each report
 * carries the count so far, so the latest says all an earlier one did, and a daemon that hears it late, or has one
 * superseded, misses nothing. A daemon hears it in its mailbox (the engine's G9): it is an intrabuf record, so the
 * portability rule (§2.5) admits it, and its topic is marked, so a daemon in another module knows its kind.
 *
 * @param peer    whom it was for
 * @param topic   the carried topic's name
 * @param why     {@link #FULL} or {@link #TOO_LARGE}
 * @param refused how many messages for this peer were refused so far
 */
@IntrabufMessage(name = "vexelray.link.Overflow")
@Stability(Stability.Level.EXPERIMENTAL)
public record Overflow(Peer peer, String topic, String why, long refused) {

    /** Marked, so a daemon in another module may hear it: a class file keeps no initializer to read its kind from. */
    @TopicKind(TopicKind.Kind.KEYED_STATE)
    public static final Topic<Overflow> TOPIC = Topic.state(Overflow.class, Overflow::key);

    /** The peer's queue was full: it reads slower than it is sent to. */
    public static final String FULL = "full";

    /** The message is larger than a link sends in one frame, {@link Link#MAX_FRAME}. */
    public static final String TOO_LARGE = "too large";

    /** Its key: the peer's link name and the topic, {@code <end>-<id> <topic>}. */
    public String key() {
        return peer.name() + " " + topic;
    }
}

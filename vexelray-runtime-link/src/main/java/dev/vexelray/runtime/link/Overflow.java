package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import sibarum.atchung.Topic;

/**
 * A message an accept end could not send to a peer (clean-slate plan Q23, the engine's G3 and G4), on the bus of the
 * runtime that sent it. A send is never waited for: a peer whose queue is full has the message refused, and the
 * application decides what that peer deserves (the knowledge engine ends that client's feed). Reported once each time
 * a peer's queue fills, with the count refused so far, not once per message.
 *
 * @param peer    whom it was for
 * @param topic   the carried topic's name
 * @param why     {@link #FULL} or {@link #TOO_LARGE}
 * @param refused how many messages for this peer were refused so far
 */
@Stability(Stability.Level.EXPERIMENTAL)
public record Overflow(Peer peer, String topic, String why, long refused) {

    public static final Topic<Overflow> TOPIC = Topic.edge(Overflow.class);

    /** The peer's queue was full: it reads slower than it is sent to. */
    public static final String FULL = "full";

    /** The message is larger than a link sends in one frame, {@link Link#MAX_FRAME}. */
    public static final String TOO_LARGE = "too large";
}

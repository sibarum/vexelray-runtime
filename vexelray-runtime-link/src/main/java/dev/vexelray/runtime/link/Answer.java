package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import sibarum.intrabuf.annotation.IntrabufMessage;

/**
 * The accept end's answer to a {@link Hello} (clean-slate plan Q23): welcome, with the peer's number, or refused, with
 * why, naming the topic that does not match.
 *
 * @param peer    the peer's number on the accept end; 0 when refused
 * @param refusal empty for a welcome; else why it is refused
 */
@IntrabufMessage(name = "vexelray.link.Answer")
@Stability(Stability.Level.EXPERIMENTAL)
public record Answer(long peer, String refusal) {

    boolean welcome() {
        return refusal.isEmpty();
    }
}

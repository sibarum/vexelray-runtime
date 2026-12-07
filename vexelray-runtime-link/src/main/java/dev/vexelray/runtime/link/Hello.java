package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import sibarum.intrabuf.annotation.IntrabufMessage;

/**
 * The first message up a connect end's link (clean-slate plan Q23): who connects, and what it carries, so the accept
 * end can compare the two programs before any message crosses.
 *
 * @param runtime the connecting runtime's name
 * @param end     the accept end it expects
 * @param carries one line per carried topic, as {@link Carries} writes it
 */
@IntrabufMessage(name = "vexelray.link.Hello")
@Stability(Stability.Level.EXPERIMENTAL)
public record Hello(String runtime, String end, String carries) {
}

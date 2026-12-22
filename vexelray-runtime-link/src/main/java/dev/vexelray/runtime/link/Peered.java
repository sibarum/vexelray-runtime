package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;

/**
 * A message with the peer it came from or goes to, on the bus of a runtime with an accept end (clean-slate plan Q23).
 * Its topics are derived from the carried topic by {@link Peers#from} and {@link Peers#to}; neither crosses a link.
 *
 * @param peer    who sent it, or whom it is for; {@code null} going down is every peer that hears it
 * @param message the carried message; {@code null} going down closes the peer's link ({@link PeerSender#close})
 */
@Stability(Stability.Level.EXPERIMENTAL)
public record Peered<T>(Peer peer, T message) {
}

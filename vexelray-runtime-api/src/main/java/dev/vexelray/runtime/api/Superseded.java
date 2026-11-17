package dev.vexelray.runtime.api;

/**
 * The question a {@link Daemon}'s delivery asks between its own steps: <i>has this been superseded?</i>
 * ({@code components.md} section 14, question 1).
 *
 * <p>Taken as a {@link Subscribe} method's second parameter, after the message. A delivery is superseded when a newer
 * message for the same key waits on its own topic and that topic is a state topic, when the stop message its
 * subscription names waits, or when the runtime is shutting down. A method that never asks runs to its end.
 *
 * <p>Not an interrupt and not a token: nothing is thrown, and the delivery decides where it can stop.
 */
@Stability(Stability.Level.EXPERIMENTAL)
@FunctionalInterface
public interface Superseded {

    /** Whether this delivery should return now. Cheap: a lock or two, no allocation. Only on the daemon's thread. */
    boolean now();
}

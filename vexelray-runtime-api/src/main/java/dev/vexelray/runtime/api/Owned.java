package dev.vexelray.runtime.api;

import java.util.function.UnaryOperator;

/**
 * The one writer of a {@link Bindable} state (bindings plan §2.2).
 *
 * <p>Taken in a part's constructor. Exactly one part in a runtime takes {@code Owned<T>} for a type, and none may when
 * a {@link Derive} method produces it: two owners do not start.
 *
 * <p><b>Writes batch.</b> {@link #set} and {@link #update} change the value at once, so the owner reads its own writes
 * through {@link #get}, but the value is published on its topic <b>once, at the end of the part's batch</b>, and only
 * when it differs ({@code equals}) from what was last published. Two handlers writing in one batch publish one
 * message.
 *
 * <p>Only on the part's own thread. A write from a {@link Changed} hook is published at the end of the part's next
 * batch, which the write asks for: that is how a feedback loop is written, and it goes through the batch, never around
 * it.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public interface Owned<T> extends Live<T> {

    /** The value as written so far, this batch's writes included. */
    @Override
    T get();

    /** Replace the value. Null is refused: a bound value is never null. */
    void set(T value);

    /** Replace the value with {@code change} applied to it. */
    default void update(UnaryOperator<T> change) {
        set(change.apply(get()));
    }
}

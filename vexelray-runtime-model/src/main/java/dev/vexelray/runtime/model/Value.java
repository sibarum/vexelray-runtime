package dev.vexelray.runtime.model;

import java.util.Objects;

/**
 * What the front end knows about a value type that the checks and the generator ask: whether it is the main thread's,
 * whether it is deeply immutable, what it is on the wire (clean-slate plan §2.5), and whether it holds a resource the
 * wiring closes. A type the model has no {@code Value} for is taken as shareable, not main-thread, not portable and not
 * closeable, which is what an unknown type of another module is.
 *
 * <p>How "deadline", "idempotency key" and "local" are spelled in Java is Q16; the front end reads its spelling and says
 * here only whether the record has one.
 *
 * @param type           the type
 * @param mainThread     {@code @MainThread} on the type
 * @param unshareable    why it is not deeply immutable, or {@code null} when it is (T2.4, T2.6)
 * @param intrabuf       an intrabuf record: a payload that crosses a link as it is
 * @param deadline       it carries a deadline component (an ask's request, plan §2.5)
 * @param idempotencyKey it carries an idempotency key component (an edge sent to a daemon, plan §2.5)
 * @param closeable      it is {@code AutoCloseable}: the wiring hands what it builds of it to the disposer
 * @param where          its declaration
 */
public record Value(Type type, boolean mainThread, String unshareable, boolean intrabuf, boolean deadline,
                    boolean idempotencyKey, boolean closeable, Where where) {

    public Value {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(where, "where");
    }

    /** A shareable value with nothing else to say. */
    public static Value plain(Type type) {
        return new Value(type, false, null, false, false, false, false, Where.named(type.toString()));
    }

    /** An intrabuf record, with or without a deadline and an idempotency key. */
    public static Value wire(Type type, boolean deadline, boolean idempotencyKey) {
        return new Value(type, false, null, true, deadline, idempotencyKey, false, Where.named(type.toString()));
    }

    /** A value that is not deeply immutable, and why. */
    public static Value unshareable(Type type, String why) {
        return new Value(type, false, Objects.requireNonNull(why, "why"), false, false, false, false,
                Where.named(type.toString()));
    }

    /** A {@code @MainThread} type. */
    public static Value onMain(Type type) {
        return new Value(type, true, null, false, false, false, false, Where.named(type.toString()));
    }

    /** An {@code AutoCloseable} type: what is built of it is closed in reverse order at shutdown. */
    public static Value closeable(Type type) {
        return new Value(type, false, null, false, false, false, true, Where.named(type.toString()));
    }
}

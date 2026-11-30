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
 * @param unshareable    why it is not deeply immutable, or {@code null} when it is: what a provided value and a job's
 *                       field are held to (T2.6)
 * @param intrabuf       an intrabuf record: a payload that crosses a link as it is
 * @param deadline       it carries a deadline component (an ask's request, plan §2.5)
 * @param idempotencyKey it carries an idempotency key component (an edge sent to a daemon, plan §2.5)
 * @param closeable      it is {@code AutoCloseable}: the wiring hands what it builds of it to the disposer
 * @param where          its declaration
 * @param uncrossable    why it cannot cross a lane as a payload, or {@code null} when it can (T2.4): as
 *                       {@code unshareable}, except that a list, set or map of shareable values is accepted in a
 *                       payload, on trust (ROADMAP fork 6)
 * @param identity       a bound state declared {@code @Bindable(identity = true)}: its changes are told by {@code ==},
 *                       not {@code equals} (bindings plan BQ6)
 */
public record Value(Type type, boolean mainThread, String unshareable, boolean intrabuf, boolean deadline,
                    boolean idempotencyKey, boolean closeable, Where where, String uncrossable, boolean identity) {

    public Value {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(where, "where");
    }

    /** A value whose changes, if it is bound, are told by {@code equals}. */
    public Value(Type type, boolean mainThread, String unshareable, boolean intrabuf, boolean deadline,
                 boolean idempotencyKey, boolean closeable, Where where, String uncrossable) {
        this(type, mainThread, unshareable, intrabuf, deadline, idempotencyKey, closeable, where, uncrossable, false);
    }

    /** This value, its changes told by {@code ==} when it is bound. */
    public Value byIdentity() {
        return new Value(type, mainThread, unshareable, intrabuf, deadline, idempotencyKey, closeable, where,
                uncrossable, true);
    }

    /** A value that crosses as a payload exactly when it is shareable. */
    public Value(Type type, boolean mainThread, String unshareable, boolean intrabuf, boolean deadline,
                 boolean idempotencyKey, boolean closeable, Where where) {
        this(type, mainThread, unshareable, intrabuf, deadline, idempotencyKey, closeable, where, unshareable);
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

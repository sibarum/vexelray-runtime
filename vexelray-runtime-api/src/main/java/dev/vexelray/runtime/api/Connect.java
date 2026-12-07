package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * On a runtime's entry: this runtime connects to an accept end of another, which it did not start (clean-slate plan
 * Q23, ruled A).
 *
 * <pre>{@code
 * @VexelRuntime(name = "client")
 * @Connect(name = "server", to = "clients", up = Begin.class, down = Reply.class)
 * public final class Client { ... }
 * }</pre>
 *
 * <p><b>What it carries</b> is listed here, since the other end is another program, built apart: {@link #up()} is
 * sent by parts of this runtime and carried to the accept end, {@link #down()} is sent by the accept end and heard
 * here. Each is an intrabuf record. The accept end compares the two lists when this end connects, and refuses a
 * mismatch, naming the topic.
 *
 * <p><b>Where it connects</b> is the setting {@code connect.<name>.address}; without one, a default over
 * {@link #over()}, the same an accept end named {@link #to()} listens at by default. It connects in the runtime's
 * {@code started}: a {@link #required()} end not welcomed within its bound, or refused, fails the start. A dropped
 * link is tried again with backoff, and its {@code LinkState}, keyed by {@link #name()}, says each step. What is sent up
 * while it is not connected is held, up to {@link #outbox()} edges.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
@Repeatable(Connect.All.class)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Connect {

    /** The end's name: in its setting, its log lines and its {@code LinkState}. */
    String name();

    /** The accept end's name, which refuses this end if it is another; empty for any. */
    String to() default "";

    /** The transport of the default address, when the setting gives none. */
    Spawn.Over over() default Spawn.Over.LOCAL;

    /** Whether the runtime needs the link to start. */
    boolean required() default true;

    /** How many edges are held while it is not connected. */
    int outbox() default 256;

    /** What this runtime sends to the accept end. */
    Class<?>[] up() default {};

    /** What the accept end sends, and this runtime hears. */
    Class<?>[] down() default {};

    /** Several connect ends on one entry. */
    @Target(ElementType.TYPE)
    @Retention(RetentionPolicy.CLASS)
    @interface All {
        Connect[] value();
    }
}

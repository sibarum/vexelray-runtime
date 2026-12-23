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
 * {@link #over()}, the same an accept end named {@link #to()} listens at by default. It may give several, split on
 * commas: they are tried in turn until one welcomes it, such as the servers of a cluster of which one leads. The setting
 * {@code connect.<name>.backoff} ({@code 500ms}, 5 s without it) is the longest it waits before it tries again. It connects in the runtime's
 * {@code started}: a {@link #required()} end not welcomed within its bound, or refused, fails the start. A dropped
 * link is tried again with backoff, and its {@code LinkState}, keyed by {@link #name()}, says each step. What is sent up
 * while it is not connected is held, up to {@link #outbox()} edges.
 *
 * <h2>To several of one kind</h2>
 *
 * <p>With {@link #many()} it is a link to each address in the setting {@code connect.<name>.addresses}, split on
 * commas (clean-slate plan Q24, ruled A): a number its deployment chooses, none among them. Each is a {@code Peer}, and a
 * daemon uses it as it does an accept end's.
 *
 * <pre>{@code
 * @VexelRuntime(name = "replica")
 * @Accept(name = "above", over = Spawn.Over.TCP)
 * @Connect(name = "below", to = "above", many = true, required = false, up = Append.class, down = Append.class)
 * public final class Replica { ... }
 *
 * @Daemon
 * final class Replicator {
 *     Replicator(PeerSender<Append> append) { ... }
 *
 *     @Subscribe
 *     void append(Append a, Peer from) { ... }        // by either end
 * }
 * }</pre>
 *
 * <ul>
 *   <li>Link <i>i</i>, the <i>i</i>th address from 0, is {@code Peer.at(name, i)}, and its {@code LinkState} is keyed
 *       {@code <name>-<i>}. It keeps that name when it reconnects, so a daemon may send to it first.</li>
 *   <li>An edge may be both {@link #up()} and {@link #down()}, between runtimes that are equals. A state may not.</li>
 *   <li>Each link has a queue of {@link #outbox()} edges and a writer of its own, so one that does not read holds up no
 *       one; past that a message is refused and reported as an {@code Overflow}.</li>
 *   <li><b>What is sent to a link that is not connected is dropped</b>, not held.</li>
 *   <li>A link refused is tried again, since its accept end may be restarted with a build that matches.</li>
 * </ul>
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

    /** The transport of the default address, when the setting gives none; nothing to an end that is {@link #many()}. */
    Spawn.Over over() default Spawn.Over.LOCAL;

    /**
     * One link to each of several addresses, given at launch, rather than one link to one. The checks must know, so a
     * setting cannot make a single end many.
     */
    boolean many() default false;

    /** Whether the runtime needs the link to start; each of them, when it is {@link #many()}. */
    boolean required() default true;

    /** How many edges are held while it is not connected; how many each link queues, when it is {@link #many()}. */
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

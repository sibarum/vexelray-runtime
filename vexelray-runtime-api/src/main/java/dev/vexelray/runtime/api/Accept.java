package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * On a runtime's entry: this runtime accepts links from peers it did not spawn (clean-slate plan Q23, ruled A).
 *
 * <pre>{@code
 * @VexelRuntime(name = "server")
 * @Accept(name = "clients", over = Spawn.Over.TCP)
 * public final class Server { ... }
 *
 * @Daemon
 * final class Sessions {
 *     Sessions(PeerSender<Reply> reply) { ... }
 *
 *     @Subscribe
 *     void begin(Begin begin, Peer from) { reply.send(from, ...); }
 * }
 * }</pre>
 *
 * <p><b>What it carries</b> is what the runtime's daemons say: a topic heard by a {@code @Subscribe} method that takes
 * the {@code Peer} as its second parameter is carried up, from the peers, each message with the peer that sent it; the
 * payload of each {@code PeerSender<T>} a daemon takes is carried down, sent to one peer or to all. Each is an intrabuf
 * record. A runtime with several accept ends carries the same on each, and a {@code PeerSender} sends a reply down the
 * end its peer came by.
 *
 * <p><b>Where it listens</b> is the setting {@code accept.<name>.address} ({@code tcp:0.0.0.0:7400},
 * {@code uds:/run/x.sock}, {@code local:x}); without one, a default over {@link #over()}. It listens in the runtime's
 * {@code started} and closes in its close.
 *
 * <p><b>A daemon may close it and open it again</b> (Q25, ruled A) by sending {@code Listen(name, open)}, as a server does
 * that takes clients only while it leads. With {@link #open()} false it does not listen until one does.
 *
 * <p><b>Each peer</b> says what it carries when it connects, and is refused, naming the topic, when the two programs
 * do not match. Each is a link of its own, heard as a {@code LinkState} keyed {@code <name>-<n>}, with a queue of
 * {@link #outbox()} edges; past that a message is refused and reported as an {@code Overflow}, never waited for.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
@Repeatable(Accept.All.class)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Accept {

    /** The end's name: in its setting, its log lines, and each peer's {@code LinkState}. */
    String name();

    /** The transport of the default address, when the setting gives none. */
    Spawn.Over over() default Spawn.Over.LOCAL;

    /**
     * Whether it listens from the start. False waits for a daemon to send {@code Listen(name, true)}, and is refused when
     * none can. The address is still tried once at the start, so a wrong one stops the runtime then.
     */
    boolean open() default true;

    /** How many edges each peer's queue holds before refusing. */
    int outbox() default 256;

    /** Several accept ends on one entry. */
    @Target(ElementType.TYPE)
    @Retention(RetentionPolicy.CLASS)
    @interface All {
        Accept[] value();
    }
}

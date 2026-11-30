package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * On a runtime's entry: this runtime spawns another, in its own JVM, and links the two (clean-slate plan §2.6, R5).
 *
 * <pre>{@code
 * @VexelRuntime(name = "gateway")
 * @Spawn(runtime = Shard.class)
 * public final class Gateway { ... }
 * }</pre>
 *
 * <p>{@link #runtime()} names the child's entry, a {@link VexelRuntime} compiled with the runtime processor, so its
 * generated wiring is there to read: a child is compiled before its parent, in its own compilation or module (Q9, Q13).
 * The child starts in its parent's {@code started} stage, with its own daemons and watchdog, and closes first when its
 * parent closes (Q12, Q14, ruled 2026-11-29).
 *
 * <p><b>What the link carries</b> (Q7, ruled 2026-11-29) is not listed here: a topic crosses from one runtime to the
 * other when a part of the first sends it and a part of the second hears it. A topic marked {@link Local} never
 * crosses, the runtime's own topics never cross, and a link does not relay. The processor refuses a state written on
 * both sides and a topic that would cross both ways, and says what each link carries as a note.
 *
 * <p><b>Draft spelling</b>: {@code in} (a child process, R5b) and a restart policy are not here yet.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
@Repeatable(Spawn.All.class)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Spawn {

    /** The child's entry: a class annotated {@link VexelRuntime}. */
    Class<?> runtime();

    /** The link's name, in its thread, its log lines and its {@code LinkState}; empty for the child's runtime name. */
    String name() default "";

    /**
     * Whether the parent needs the child: a required child that fails to start fails its parent's start, and one that
     * ends on its own closes its parent in order, with a non-zero status. One not required is only reported.
     */
    boolean required() default true;

    /** The transport between the two: in-VM by default; {@code uds} and {@code tcp} work in one JVM too. */
    Over over() default Over.LOCAL;

    /** A transport, as {@code -link} names it. */
    enum Over { LOCAL, UDS, TCP }

    /** Several spawns on one entry. */
    @Target(ElementType.TYPE)
    @Retention(RetentionPolicy.CLASS)
    @interface All {
        Spawn[] value();
    }
}

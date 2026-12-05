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
 * <p><b>Where it runs</b> (Q12): {@link #in()}, in the parent's JVM by default, or as a process of its own, started
 * from the parent's own executable with {@code --runtime=<name>} (Q13), which may be restarted on failure
 * ({@link #restarts()}). A child process whose parent ends without asking closes by itself.
 * What it compiles with is a default: the setting {@code spawn.<name>.in}, {@code same} or {@code child}, on the
 * parent's command line or as {@code -D}, moves it ({@code --spawn.worker.in=child}). Moved out over the in-VM
 * transport it runs over {@code UDS}; moved in, over the in-VM transport, with no restarts.
 *
 * <p><b>Draft spellings</b>: {@code in}, {@code restarts}.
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

    /** Where the child runs: in the parent's JVM, or as a process of its own over {@code UDS} or {@code TCP}. */
    In in() default In.SAME_PROCESS;

    /**
     * How many times a child process that fails while running is started again, after a backoff that doubles; 0, the
     * default, never. An in-JVM child is not restarted (Q14): it fails with its parent.
     */
    int restarts() default 0;

    /**
     * How many of the child to run (clean-slate plan Q22, ruled 2026-11-30). 1, the default, is one child, named as
     * {@link #name()} says. Any other count makes the spawn <b>counted</b>: its instances are named {@code <name>-0} to
     * {@code <name>-<n-1>}, and the setting {@code spawn.<name>.count} sets how many at launch, a deployment's fact as
     * {@code spawn.<name>.in} is. The setting is refused for a spawn declared single, since the checks below are made
     * at compile time and must know whether a spawn may be many.
     *
     * <ul>
     *   <li>Each instance is passed {@code spawn.instance} ({@code shard-3}) and {@code spawn.index} ({@code 3}) when
     *       it declares them as {@code @Setting}s.</li>
     *   <li>A setting passed to an instance may hold {@code {index}} or {@code {instance}}, filled in for each:
     *       {@code --knowledge.dir=data/{instance}}. <code>&#123;&#123;</code> writes a brace.</li>
     *   <li>What the parent carries down reaches every instance. A state carried up must be keyed, by the instance or
     *       by what each writes, or the parent would hold whichever instance spoke last: refused otherwise.</li>
     *   <li>Each instance has its own link, outbox and restarts, and {@link #required()} holds for each.</li>
     * </ul>
     */
    int count() default 1;

    /** Where a child runs (Q12). */
    enum In { SAME_PROCESS, CHILD_PROCESS }

    /** A transport, as {@code -link} names it. */
    enum Over { LOCAL, UDS, TCP }

    /** Several spawns on one entry. */
    @Target(ElementType.TYPE)
    @Retention(RetentionPolicy.CLASS)
    @interface All {
        Spawn[] value();
    }
}

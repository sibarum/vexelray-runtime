package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Written by the runtime processor on every wiring it generates, never by hand: what the runtime's parts send and hear,
 * so a parent compiled elsewhere can work out what a link to it carries (clean-slate plan Q7, ruled 2026-11-29). A
 * processor reads it from the class file, which is how a spawned runtime's ends reach its parent's compilation.
 *
 * <p>Topics marked {@link Local}, and the runtime's own topics, are not listed: they never cross.
 *
 * <p><b>Draft spelling</b> (Q7's ruling keeps it a draft).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Surface {

    /** The payloads a part of the runtime sends: a {@code Sender<T>}, a job's reply, a bound state it writes. */
    Class<?>[] sends() default {};

    /** The payloads a part of the runtime hears: a mailbox, {@code @Hears}, a job's request, a bound state it reads. */
    Class<?>[] hears() default {};

    /**
     * For a runtime {@linkplain VexelRuntime#spawned() spawned only}: the states its parts read that nothing in it owns,
     * which the runtime that spawns it must write.
     */
    Class<?>[] fromParent() default {};

    /** For a runtime spawned only: the replies its parts give that nothing in it hears, which its parent must hear. */
    Class<?>[] toParent() default {};

    /** The entries of the runtimes it spawns, for the note that a link does not relay. */
    Class<?>[] spawns() default {};
}

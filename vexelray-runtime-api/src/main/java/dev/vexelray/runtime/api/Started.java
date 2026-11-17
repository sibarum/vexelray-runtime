package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The {@value Hook#STARTED} lifecycle hook: called once, on the part's own thread (a daemon's thread), after every part is built and every daemon runs, before its first delivery, in construction order. A daemon opens its log here; a listener binds its port. A failure halts the start.
 *
 * <p>No parameters, {@code void}, no checked exception, one per class (clean-slate plan §2.9). See {@link Hook}.
 */
@Hook(Hook.STARTED)
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Started {
}

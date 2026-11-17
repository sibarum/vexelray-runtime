package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The {@value Hook#STOPPED} lifecycle hook: called once, on the host's closing thread after the last tick and every daemon has ended, before parts are closed, in reverse construction order. A failure is reported and the close continues.
 *
 * <p>No parameters, {@code void}, no checked exception, one per class (clean-slate plan §2.9). See {@link Hook}.
 */
@Hook(Hook.STOPPED)
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Stopped {
}

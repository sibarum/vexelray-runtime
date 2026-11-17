package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The {@value Hook#STOPPING} lifecycle hook: called once, on the part's own thread when the orderly close begins, before the bounded wait ends in an interrupt, in reverse construction order. A storage daemon flushes here; a listener stops accepting. A failure is reported and the close continues.
 *
 * <p>No parameters, {@code void}, no checked exception, one per class (clean-slate plan §2.9). See {@link Hook}.
 */
@Hook(Hook.STOPPING)
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Stopping {
}

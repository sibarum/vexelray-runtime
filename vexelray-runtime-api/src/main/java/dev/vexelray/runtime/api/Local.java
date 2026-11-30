package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * On a {@link Daemon}'s constructor parameter: the value is local to this runtime, and the daemon knows it (clean-slate
 * plan §2.5, "injection is portable or explicitly local"). A daemon's runtime may be another process, so a value that
 * does not cross a link as it is (a provided resource, a file handle, a local root) is taken only by saying so.
 *
 * <p><b>Ruled</b> (plan Q16, how "local" is spelled, 2026-11-28). Checked by {@code vexelray-runtime-processor}: an
 * unmarked parameter whose type is not an intrabuf record is a compile error at the parameter.
 *
 * <p><b>On a topic</b> ({@code @Local static final Topic<Tick> TOPIC}): the topic never crosses a link, even when a
 * part of a linked runtime sends it and a part of this one hears it (plan Q7, ruled 2026-11-29). For a topic two linked
 * runtimes each use for their own traffic.
 */
@Target({ElementType.PARAMETER, ElementType.FIELD})
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Local {
}

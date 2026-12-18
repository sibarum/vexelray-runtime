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
 *
 * <p><b>A daemon's payload on a local topic</b> need not be an intrabuf record, since it never crosses a link. It crosses
 * a lane, so it is held to T2.4 instead: deeply immutable, or a type a profile trusts or a library vouches for
 * ({@code dev.vexelray.runtime.spi.Vouch}). So a daemon may hand a job a handle it owns, and hear the job's reply (the
 * knowledge engine's G7, ruled 2026-12-17). The edge's idempotency key and the ask's deadline, which are for a link,
 * are not asked of it either.
 */
@Target({ElementType.PARAMETER, ElementType.FIELD})
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Local {
}

package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * On a request record's component: the deadline its ask carries (clean-slate plan §2.5, "every ask has a deadline"),
 * so a dead peer across a link is an answer and not a wait.
 *
 * <p><b>Proposed, not ruled</b> (plan Q16, how "deadline" is spelled). Checked by {@code vexelray-runtime-processor}: a
 * daemon that asks a job with a request carrying none is a compile error at the daemon's sender.
 */
@Target(ElementType.RECORD_COMPONENT)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Deadline {
}

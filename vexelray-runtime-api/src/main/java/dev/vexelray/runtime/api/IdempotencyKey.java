package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * On an edge payload's record component: what makes a retry over the wire the same request and not a second one
 * (clean-slate plan §2.5, "anything that changes state takes an idempotency key").
 *
 * <p><b>Proposed, not ruled</b> (plan Q16, how "idempotency key" is spelled). Checked by
 * {@code vexelray-runtime-processor}: a daemon hearing an edge whose record has none is a compile error at its
 * {@link Subscribe} method.
 */
@Target(ElementType.RECORD_COMPONENT)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface IdempotencyKey {
}

package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A bound value's hook: run when a {@link Bindable} state this part reads, owns or derives has changed (bindings plan
 * §2.5).
 *
 * <pre>{@code
 * @Changed void show(Status now) { ... }
 * @Changed void diff(Status before, Status now) { ... }
 * }</pre>
 *
 * <p>On the part's own thread, at the end of a batch, <b>after</b> its derivations have run, so it never sees a state
 * part way through settling. Once a batch in which the value changed ({@code equals}), never for an unchanged one, and
 * never for the initial value: a part sets itself up from {@link Live#get} in its constructor.
 *
 * <p>The parameter type is itself a read: a part with a {@code @Changed} method on a state it neither owns nor derives
 * reads that state as if it took a {@link Live} of it.
 *
 * <p>It may write an {@link Owned} or send on an edge. A write is published at the end of the part's next batch.
 *
 * <p>One or two parameters of the same bindable type, {@code void}, no checked exception. A hook that throws is a
 * fault, as a delivery that throws is.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Changed {
}

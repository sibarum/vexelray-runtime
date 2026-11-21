package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A state that parts may bind to: a payload with a <b>state</b> topic and an <b>initial value</b> (bindings plan §2.1).
 *
 * <pre>{@code
 * @Bindable
 * public record Doc(String path, String text) {
 *     public static final Topic<Doc> TOPIC = Topic.state(Doc.class);
 *     public static final Doc INITIAL = new Doc("", "");
 * }
 * }</pre>
 *
 * <p>The topic is the payload's own declared constant, as for any payload (T4.1), and it must be a state topic: a
 * binding is a fact about <i>what is true now</i>, and an edge says <i>what happened</i>. The initial value is a
 * {@code public static final} field named {@code INITIAL} of the record's own type. It is what every {@link Owned} and
 * {@link Live} of the type holds before anything is written, so a bound value is never null and never pending.
 *
 * <p>One part owns it: exactly one {@link Owned} of the type, or one {@link Derive} method returning it, in a runtime.
 *
 * <p><b>Runtime half built, processor half not yet.</b> {@code Bindings} in {@code vexelray-runtime-core} runs bindings
 * from a hand-written wiring, and refuses two owners and a cycle of derivations when the runtime starts. The compile
 * errors (an edge topic, no {@code INITIAL}, two owners, a cycle) are the processor's, with the wiring model (bindings
 * plan B1).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Bindable {
}

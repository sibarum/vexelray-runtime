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
 * <p><b>Checked and generated</b> (bindings plan B1, B2). {@code vexelray-runtime-processor} refuses an edge topic, a
 * keyed topic (unkeyed only in v1, plan BQ1), no {@code INITIAL}, two owners and a cycle of derivations, and writes each
 * part's {@code Bindings} calls into the wiring. A hand-written wiring may still call {@code Bindings} itself.
 *
 * <p><b>What a change is</b> (bindings plan BQ6). A bound value has changed when it is not {@code equals} to the one
 * before, and only then is it published and its {@link Changed} hooks run. {@link #identity()} compares by identity
 * ({@code ==}) instead.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Bindable {

    /**
     * Compare by identity ({@code ==}), not {@code equals}: every new instance written or derived is a change, even
     * one equal to the last, and the same instance written again is not. Cheap where {@code equals} is costly, as for a
     * large value, and right for a value rebuilt only when it changes. Its writer and every reader compare alike.
     */
    boolean identity() default false;
}

package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * On a payload's {@code static final Topic}: the topic's kind, said where a class file keeps it. The processor reads
 * a topic's kind from its initializer ({@code Topic.state(...)} or {@code Topic.edge(...)}), and a topic compiled in
 * another module reaches it as a class file, which keeps no initializer, so without this it is taken as an edge. A
 * library of parts whose payloads are states, which a runtime in another module lists as a starter, says so here:
 *
 * <pre>{@code
 * public record Wake(String step) {
 *     @TopicKind(TopicKind.Kind.KEYED_STATE)
 *     public static final Topic<Wake> TOPIC = Topic.state(Wake.class, Wake::step);
 * }
 * }</pre>
 *
 * <p><b>Checked.</b> Where the processor sees the initializer too, the two must agree, so the annotation cannot
 * drift from what the topic is. A {@link Bindable} payload's topic is a state without it.
 */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface TopicKind {

    /** What the topic's initializer makes it. */
    Kind value();

    /** A topic's kind, as atchung's factories make one. */
    enum Kind {
        /** {@code Topic.edge(...)}: every message, in order. */
        EDGE,
        /** {@code Topic.state(P.class)}: one piece of state as a whole. */
        STATE,
        /** {@code Topic.state(P.class, key)}: a piece of state per key, which a mailbox may filter on. */
        KEYED_STATE
    }
}

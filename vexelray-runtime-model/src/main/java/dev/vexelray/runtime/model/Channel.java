package dev.vexelray.runtime.model;

import java.util.Objects;

/**
 * A declared channel: a payload type's {@code static final Topic}, of one kind (T4.1). Every end names a channel by
 * its payload, so a payload with no channel, or with two, is a compile error at the end that names it.
 *
 * @param payload    the payload type
 * @param expression how the generated wiring names the constant: {@code app.Doc.TOPIC}
 * @param state      a state channel (latest per key wins) rather than an edge
 * @param where      the constant's declaration
 * @param keyed      a state keyed by a part of its payload, so it holds one value per key
 */
public record Channel(Type payload, String expression, boolean state, Where where, boolean keyed) {

    public Channel {
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(expression, "expression");
        Objects.requireNonNull(where, "where");
    }

    /** A channel with no key. */
    public Channel(Type payload, String expression, boolean state, Where where) {
        this(payload, expression, state, where, false);
    }

    /** A state channel keyed by a part of its payload ({@code Topic.state(Doc.class, Doc::path)}). */
    public static Channel keyedState(Type payload, String expression) {
        return new Channel(payload, expression, true, Where.named(expression), true);
    }

    public static Channel state(Type payload, String expression) {
        return new Channel(payload, expression, true, Where.named(expression));
    }

    public static Channel edge(Type payload, String expression) {
        return new Channel(payload, expression, false, Where.named(expression));
    }

    public String kind() {
        return state ? "state" : "edge";
    }
}

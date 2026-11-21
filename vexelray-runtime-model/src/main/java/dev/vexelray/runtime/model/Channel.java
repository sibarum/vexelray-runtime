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
 */
public record Channel(Type payload, String expression, boolean state, Where where) {

    public Channel {
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(expression, "expression");
        Objects.requireNonNull(where, "where");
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

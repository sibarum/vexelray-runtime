package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import sibarum.atchung.Topic;

/**
 * The local topics the traffic of an accept end, or of a connect end declared many, is on (clean-slate plan Q23, Q24). A message heard from a peer is published on
 * {@link #from}, with its peer; one a daemon sends down is published on {@link #to}, with the peer it is for, and the
 * accept end sends it to that peer alone. Both are edges, and neither crosses a link.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Peers {

    private Peers() {
    }

    /** What {@code end}'s peers send on {@code topic}, each with its peer. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <T> Topic<Peered<T>> from(String end, Topic<T> topic) {
        return (Topic) Topic.edge("from:" + end + ":" + topic.name(), Peered.class);
    }

    /** What is sent to {@code end}'s peers on {@code topic}, each with the peer it is for. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <T> Topic<Peered<T>> to(String end, Topic<T> topic) {
        return (Topic) Topic.edge("to:" + end + ":" + topic.name(), Peered.class);
    }

    /** The end a topic made by {@link #from} or {@link #to} is of. */
    static String endOf(Topic<?> derived) {
        String name = derived.name();
        int first = name.indexOf(':');
        int second = first < 0 ? -1 : name.indexOf(':', first + 1);
        if (second < 0) {
            throw new IllegalArgumentException(name + " is not an accept end's topic");
        }
        return name.substring(first + 1, second);
    }
}

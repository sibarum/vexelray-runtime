package dev.vexelray.runtime.link;

import sibarum.atchung.Topic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * What a parent sends a child process while its link is down (clean-slate plan R5; the clusters plan's §4.2), held
 * until the child is ready again, then sent in the order it was published. The rules of §2.5 make it safe:
 *
 * <ul>
 *   <li><b>A state coalesces.</b> Only the latest value per key waits, at the place of its latest publish, so a state
 *       outbox cannot overflow however long the outage.</li>
 *   <li><b>An edge queues</b>, up to the capacity. Each carries an idempotency key, so a resend is the same request,
 *       not a second. Past the capacity the newest is refused, and counted, so an outage is not a memory leak.</li>
 * </ul>
 *
 * <p>Not thread-safe: its link holds it under one lock with whether the link is open, so nothing is sent between a
 * drain and the opening.
 */
final class Outbox {

    /** One held message, by the topic it is carried on. */
    record Held(Link.Carried<?> carried, Object event) {
    }

    /** The default capacity for edges: the clusters plan's {@code @Link(outbox = 256)}. */
    static final int CAPACITY = 256;

    private final int capacity;
    private final Map<Object, Held> held = new LinkedHashMap<>();
    private int edges;
    private long next;
    private int refused;

    Outbox(int capacity) {
        if (capacity < 0) {
            throw new IllegalArgumentException("an outbox holds 0 or more edges: " + capacity);
        }
        this.capacity = capacity;
    }

    /** Hold {@code event}; false when it is an edge past the capacity, refused. */
    <T> boolean hold(Link.Carried<T> carried, T event) {
        Topic<T> topic = carried.topic();
        if (topic.kind() == Topic.Kind.STATE) {
            List<Object> key = List.of(topic.name(), String.valueOf(topic.keyed() ? topic.keyFor(event) : ""));
            held.remove(key);       // the latest, where it was last published
            held.put(key, new Held(carried, event));
            return true;
        }
        if (edges >= capacity) {
            refused++;
            return false;
        }
        edges++;
        held.put(next++, new Held(carried, event));
        return true;
    }

    /** Hand each held message to {@code send}, in order, and empty it. */
    void drain(BiConsumer<Link.Carried<?>, Object> send) {
        List<Held> all = new ArrayList<>(held.values());
        clear();
        for (Held h : all) {
            send.accept(h.carried(), h.event());
        }
    }

    /** Drop everything held, as a link lost for good does; how many were dropped. */
    int discard() {
        int n = held.size();
        clear();
        return n;
    }

    private void clear() {
        held.clear();
        edges = 0;
    }

    /** How many are held now. */
    int size() {
        return held.size();
    }

    /** How many edges were refused past the capacity since this was made. */
    int refused() {
        return refused;
    }
}

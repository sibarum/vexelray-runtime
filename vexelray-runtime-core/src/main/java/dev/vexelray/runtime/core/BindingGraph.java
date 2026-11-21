package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Stability;
import sibarum.atchung.Topic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * A runtime's bound states: who owns each, who reads it, and which derivations take which (bindings plan §4.1).
 *
 * <p>The runtime's backstop for two of the plan's rules until the processor checks them on the wiring model (B1):
 * <b>one owner per state</b>, refused as the second owner is declared, and <b>derivations form no cycle</b>, refused
 * when the runtime starts ({@link #check}). Both are startup errors here, which is a step right of where they belong,
 * and the house rule says so: <i>a compile error beats a startup error</i>.
 *
 * <p>States are told apart by their topic's name. Whether one owner is per state or per key of a keyed state is the
 * plan's BQ1; until it is ruled, it is per state.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class BindingGraph {

    private final Map<String, String> owners = new TreeMap<>();
    private final Map<String, Set<String>> readers = new TreeMap<>();
    /** Each derived state's inputs, by topic name, in declaration order. */
    private final Map<String, List<String>> derivedFrom = new LinkedHashMap<>();

    /**
     * {@code part} owns {@code topic}.
     *
     * @throws IllegalStateException when another part already does, naming both
     */
    public synchronized void own(Topic<?> topic, String part) {
        String was = owners.putIfAbsent(topic.name(), part);
        if (was != null) {
            throw new IllegalStateException(topic.name() + " has two owners, " + was + " and " + part + ": a bound"
                    + " state has one writer, so keep one Owned or one @Derive of it and have the other send what it"
                    + " knows to that one");
        }
    }

    /** {@code part} reads {@code topic}. */
    public synchronized void reads(Topic<?> topic, String part) {
        readers.computeIfAbsent(topic.name(), t -> new LinkedHashSet<>()).add(part);
    }

    /** {@code out} is derived from {@code inputs}. */
    public synchronized void derives(Topic<?> out, List<Topic<?>> inputs) {
        List<String> names = new ArrayList<>(inputs.size());
        for (Topic<?> t : inputs) {
            names.add(t.name());
        }
        derivedFrom.put(out.name(), names);
    }

    /** Each owned or derived state's owner, by topic name. */
    public synchronized Map<String, String> owners() {
        return Map.copyOf(owners);
    }

    /** Each read state's readers, by topic name. */
    public synchronized Map<String, Set<String>> readers() {
        Map<String, Set<String>> copy = new TreeMap<>();
        readers.forEach((k, v) -> copy.put(k, Set.copyOf(v)));
        return copy;
    }

    /**
     * Refuse a cycle of derivations, through any parts: what the host calls as it starts.
     *
     * @throws IllegalStateException naming the cycle, as {@code a <- b <- a}
     */
    public synchronized void check() {
        Map<String, Integer> state = new LinkedHashMap<>();
        for (String s : derivedFrom.keySet()) {
            List<String> path = new ArrayList<>();
            List<String> cycle = visit(s, state, path);
            if (cycle != null) {
                throw new IllegalStateException("derivations form a cycle, " + String.join(" <- ", cycle)
                        + ": a feedback loop between bound states goes through a handler or a @Changed hook writing"
                        + " an Owned, where it is paced by the batch, never through @Derive alone");
            }
        }
    }

    /** Depth first over "is derived from"; the cycle found, closed, or null. 1 is on the path, 2 is done. */
    private List<String> visit(String s, Map<String, Integer> state, List<String> path) {
        Integer at = state.get(s);
        if (at != null && at == 2) {
            return null;
        }
        if (at != null) {
            List<String> cycle = new ArrayList<>(path.subList(path.indexOf(s), path.size()));
            cycle.add(s);
            return cycle;
        }
        state.put(s, 1);
        path.add(s);
        for (String in : derivedFrom.getOrDefault(s, List.of())) {
            List<String> cycle = visit(in, state, path);
            if (cycle != null) {
                return cycle;
            }
        }
        path.remove(path.size() - 1);
        state.put(s, 2);
        return null;
    }
}

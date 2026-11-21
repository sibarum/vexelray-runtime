package dev.vexelray.runtime.model;

import java.util.List;
import java.util.Objects;

/**
 * A part's bound state (bindings plan §2): an {@code Owned<T>} it writes, a {@code Live<T>} it reads, or a
 * {@code @Derive} it computes from its other bound values.
 *
 * @param kind   which
 * @param state  the state's payload type, which names its channel
 * @param inputs for a derivation, the states it reads; empty otherwise
 * @param where  the declaration
 */
public record Bound(Kind kind, Type state, List<Type> inputs, Where where) {

    public enum Kind { OWNS, READS, DERIVES }

    public Bound {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(state, "state");
        inputs = List.copyOf(inputs);
        Objects.requireNonNull(where, "where");
        if (kind != Kind.DERIVES && !inputs.isEmpty()) {
            throw new IllegalArgumentException("only a derivation has inputs");
        }
    }

    public static Bound owns(Type state) {
        return new Bound(Kind.OWNS, state, List.of(), Where.named("Owned<" + state.simple() + ">"));
    }

    public static Bound reads(Type state) {
        return new Bound(Kind.READS, state, List.of(), Where.named("Live<" + state.simple() + ">"));
    }

    public static Bound derives(Type state, Type... inputs) {
        return new Bound(Kind.DERIVES, state, List.of(inputs), Where.named("@Derive " + state.simple()));
    }

    /** Whether this part publishes the state: it owns it or derives it. */
    public boolean writes() {
        return kind != Kind.READS;
    }
}

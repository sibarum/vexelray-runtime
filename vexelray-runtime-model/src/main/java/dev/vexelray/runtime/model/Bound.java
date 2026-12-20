package dev.vexelray.runtime.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A part's bound state (bindings plan §2): an {@code Owned<T>} it writes, a {@code Live<T>} it reads, or a
 * {@code @Derive} it computes from its other bound values, with the {@code @Changed} hooks it has on that state.
 *
 * @param kind    which
 * @param state   the state's payload type, which names its channel
 * @param inputs  for a derivation, the states it reads, in its parameters' order; empty otherwise
 * @param where   the declaration
 * @param method  for a derivation, its static method's name on the part's class; empty otherwise
 * @param changed the part's {@code @Changed} hooks on this state
 */
public record Bound(Kind kind, Type state, List<Type> inputs, Where where, String method, List<OnChanged> changed) {

    /** {@code TIMED} is a view's {@code Timed<T>}: it reads, as {@code READS} does, but on a timeline (B3). */
    public enum Kind { OWNS, READS, DERIVES, TIMED }

    /**
     * A {@code @Changed} hook (bindings plan §2.5).
     *
     * @param method its name
     * @param before whether it takes the value before as well as after
     * @param where  its declaration
     */
    public record OnChanged(String method, boolean before, Where where) {
        public OnChanged {
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(where, "where");
        }

        public static OnChanged of(String method) {
            return new OnChanged(method, false, Where.named(method + "()"));
        }
    }

    public Bound {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(state, "state");
        inputs = List.copyOf(inputs);
        Objects.requireNonNull(where, "where");
        Objects.requireNonNull(method, "method");
        changed = List.copyOf(changed);
        if (kind != Kind.DERIVES && !inputs.isEmpty()) {
            throw new IllegalArgumentException("only a derivation has inputs");
        }
    }

    /** With no method named and no hooks: what a hand-built model of B1 says. */
    public Bound(Kind kind, Type state, List<Type> inputs, Where where) {
        this(kind, state, inputs, where, "", List.of());
    }

    public static Bound owns(Type state) {
        return new Bound(Kind.OWNS, state, List.of(), Where.named("Owned<" + state.simple() + ">"));
    }

    public static Bound reads(Type state) {
        return new Bound(Kind.READS, state, List.of(), Where.named("Live<" + state.simple() + ">"));
    }

    public static Bound timed(Type state) {
        return new Bound(Kind.TIMED, state, List.of(), Where.named("Timed<" + state.simple() + ">"));
    }

    public static Bound derives(Type state, Type... inputs) {
        return new Bound(Kind.DERIVES, state, List.of(inputs), Where.named("@Derive " + state.simple()));
    }

    /** A derivation computed by the static method {@code method}. */
    public static Bound derives(String method, Type state, Type... inputs) {
        return new Bound(Kind.DERIVES, state, List.of(inputs), Where.named(method + "()"), method, List.of());
    }

    /** This bound value, with {@code hook} added. */
    public Bound onChanged(OnChanged hook) {
        List<OnChanged> more = new ArrayList<>(changed);
        more.add(hook);
        return new Bound(kind, state, inputs, where, method, more);
    }

    /** Whether this part publishes the state: it owns it or derives it. */
    public boolean writes() {
        return kind == Kind.OWNS || kind == Kind.DERIVES;
    }

    /** Whether this part reads the state its owner publishes, on its thread or on a timeline. */
    public boolean reads() {
        return kind == Kind.READS || kind == Kind.TIMED;
    }
}

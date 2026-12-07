package dev.vexelray.runtime.model;

import java.util.List;
import java.util.Objects;

/**
 * A {@code @Subscribe} method: one channel a component or daemon hears, by its payload.
 *
 * @param method     the method's name
 * @param payload    what it receives
 * @param capacity   its declared capacity; zero for the runtime's default
 * @param keys       its key filter, empty for every key (T4.8)
 * @param where      the method's declaration
 * @param superseded whether it takes a {@code Superseded} after the message, which a daemon's may (components.md §14,
 *                   question 1): the wiring hands it the delivery's
 * @param peer       whether it takes the {@code Peer} that sent the message after it, which a daemon's may: it hears
 *                   the payload from the runtime's accept ends, and not on the runtime's own bus (clean-slate plan Q23)
 */
public record Mailbox(String method, Type payload, int capacity, List<String> keys, Where where, boolean superseded,
                      boolean peer) {

    public Mailbox {
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(payload, "payload");
        keys = List.copyOf(keys);
        Objects.requireNonNull(where, "where");
    }

    /** One that hears its own runtime's bus. */
    public Mailbox(String method, Type payload, int capacity, List<String> keys, Where where, boolean superseded) {
        this(method, payload, capacity, keys, where, superseded, false);
    }

    /** One that takes the message only. */
    public Mailbox(String method, Type payload, int capacity, List<String> keys, Where where) {
        this(method, payload, capacity, keys, where, false);
    }

    public static Mailbox of(String method, Type payload) {
        return new Mailbox(method, payload, 0, List.of(), Where.named(method));
    }

    public Mailbox keys(String... keys) {
        return new Mailbox(method, payload, capacity, List.of(keys), where, superseded, peer);
    }

    /** This mailbox, taking a {@code Superseded} after the message. */
    public Mailbox takingSuperseded() {
        return new Mailbox(method, payload, capacity, keys, where, true, peer);
    }

    /** This mailbox, hearing its payload from the accept ends' peers, each message with its {@code Peer}. */
    public Mailbox fromPeers() {
        return new Mailbox(method, payload, capacity, keys, where, superseded, true);
    }
}

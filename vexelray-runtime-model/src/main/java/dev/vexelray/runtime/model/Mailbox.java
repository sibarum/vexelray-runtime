package dev.vexelray.runtime.model;

import java.util.List;
import java.util.Objects;

/**
 * A {@code @Subscribe} method: one channel a component or daemon hears, by its payload.
 *
 * @param method   the method's name
 * @param payload  what it receives
 * @param capacity its declared capacity; zero for the runtime's default
 * @param keys     its key filter, empty for every key (T4.8)
 * @param where    the method's declaration
 */
public record Mailbox(String method, Type payload, int capacity, List<String> keys, Where where) {

    public Mailbox {
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(payload, "payload");
        keys = List.copyOf(keys);
        Objects.requireNonNull(where, "where");
    }

    public static Mailbox of(String method, Type payload) {
        return new Mailbox(method, payload, 0, List.of(), Where.named(method));
    }

    public Mailbox keys(String... keys) {
        return new Mailbox(method, payload, capacity, List.of(keys), where);
    }
}

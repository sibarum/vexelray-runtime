package dev.vexelray.runtime.spi;

import java.util.Objects;

/**
 * A host default a part replaces by providing its own: a {@code @Provides} method returning {@link #type()} is handed
 * to the host's {@link #method()}, up to {@link #lastPhase()}. One row of today's {@code Framework.HAND_BACKS}.
 *
 * @param type      the value's type, by canonical name
 * @param method    the host method that takes it
 * @param lastPhase the last phase the host accepts it in, before it reaches for its own
 */
public record HandBack(String type, String method, String lastPhase) {

    public HandBack {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(lastPhase, "lastPhase");
    }
}

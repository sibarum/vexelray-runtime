package dev.vexelray.runtime.model;

import java.util.Objects;

/**
 * Where an element of the model came from: a name a message can say, and the front end's own handle for it (a javac
 * {@code Element}, a Pontif source position), which the model never looks inside. A front end reports a
 * {@link Problem} at {@link #origin()}.
 *
 * @param name   how a message names it: {@code app.Store}, {@code AppConfig.store()}, {@code main.pontif:12}
 * @param origin the front end's handle, or {@code null} for a model written by hand
 */
public record Where(String name, Object origin) {

    public Where {
        Objects.requireNonNull(name, "name");
    }

    /** A place with no front end behind it: a hand-written model's. */
    public static Where named(String name) {
        return new Where(name, null);
    }

    @Override
    public String toString() {
        return name;
    }
}

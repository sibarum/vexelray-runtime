package dev.vexelray.runtime.model;

import java.util.Objects;

/**
 * What a check found: a compile error, or a note shown at the build. The front end reports it at
 * {@link Where#origin()}.
 *
 * @param error   whether it fails the build
 * @param where   the element it is about
 * @param message the whole message, saying what the rule is and what to do
 */
public record Problem(boolean error, Where where, String message) {

    public Problem {
        Objects.requireNonNull(where, "where");
        Objects.requireNonNull(message, "message");
    }

    @Override
    public String toString() {
        return (error ? "error" : "note") + " at " + where + ": " + message;
    }
}

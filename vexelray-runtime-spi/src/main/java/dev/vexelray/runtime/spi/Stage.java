package dev.vexelray.runtime.spi;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A lifecycle stage as the processor sees it: what {@code Lifecycle.Stage} is at run time, plus its hook annotation
 * (clean-slate plan §2.9). Named and not imported, so the processor path does not depend on {@code -core}; a profile's
 * table test holds the two in agreement.
 *
 * @param name          lower case words joined by {@code -}
 * @param reverse       whether its hooks run in reverse construction order
 * @param haltOnFailure whether a failing hook ends the start ({@code HALT}) or the rest still run ({@code CONTINUE})
 * @param hook          the hook annotation's canonical name, meta-annotated {@code @Hook(name)}
 * @param payload       the canonical name of what it hands its hooks, or empty for nothing (plan §2.9.1, A1)
 * @param each          whether it fires any number of times after {@code started}, as a message ({@code EACH}),
 *                      rather than once (A4)
 */
public record Stage(String name, boolean reverse, boolean haltOnFailure, String hook, String payload, boolean each) {

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9]*(-[a-z0-9]+)*");

    /** The three every runtime has, as {@code Lifecycle.BUILT_IN}. */
    public static final List<Stage> BUILT_IN = List.of(
            new Stage("started", false, true, "dev.vexelray.runtime.api.Started"),
            new Stage("stopping", true, false, "dev.vexelray.runtime.api.Stopping"),
            new Stage("stopped", true, false, "dev.vexelray.runtime.api.Stopped"));

    public Stage {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(hook, "hook");
        Objects.requireNonNull(payload, "payload");
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("a stage's name is lower case words joined by '-': '" + name + "'");
        }
        if (each && payload.isEmpty()) {
            throw new IllegalArgumentException("stage '" + name + "' fires each time and carries nothing: it has a"
                    + " payload");
        }
        if (each && (reverse || !haltOnFailure)) {
            throw new IllegalArgumentException("stage '" + name + "' fires each time, so it is a message, with no order"
                    + " or failure of its own");
        }
    }

    /** A stage that fires once and carries nothing. */
    public Stage(String name, boolean reverse, boolean haltOnFailure, String hook) {
        this(name, reverse, haltOnFailure, hook, "", false);
    }

    /** A stage that fires once and hands its hooks a {@code payload}, by canonical name. */
    public Stage(String name, boolean reverse, boolean haltOnFailure, String hook, String payload) {
        this(name, reverse, haltOnFailure, hook, payload, false);
    }

    /** A stage that fires any number of times after {@code started}, each time with a {@code payload}. */
    public static Stage each(String name, String hook, String payload) {
        return new Stage(name, false, true, hook, payload, true);
    }
}

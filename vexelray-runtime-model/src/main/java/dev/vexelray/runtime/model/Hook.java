package dev.vexelray.runtime.model;

import java.util.Objects;

/**
 * A lifecycle hook (clean-slate plan §2.9): a method a part has for one stage, found on its class or a superclass.
 *
 * @param stage     the stage, by name ({@code started}, {@code window-opened})
 * @param method    the method's name
 * @param inherited whether it is declared on a superclass, not the part's own class
 * @param where     the method's declaration
 * @param takes     the type of the one parameter it takes, the stage's payload (plan §2.9.1, A2), or {@code null} when
 *                  it takes none
 */
public record Hook(String stage, String method, boolean inherited, Where where, Type takes) {

    public Hook {
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(where, "where");
    }

    /** A hook that takes no parameter. */
    public Hook(String stage, String method, boolean inherited, Where where) {
        this(stage, method, inherited, where, null);
    }

    public static Hook of(String stage, String method) {
        return new Hook(stage, method, false, Where.named(method));
    }

    /** A hook that takes the stage's payload, of type {@code takes}. */
    public static Hook of(String stage, String method, Type takes) {
        return new Hook(stage, method, false, Where.named(method), takes);
    }

    public Hook asInherited() {
        return new Hook(stage, method, true, where, takes);
    }
}

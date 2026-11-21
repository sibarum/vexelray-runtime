package dev.vexelray.runtime.model;

import java.util.Objects;

/**
 * A lifecycle hook (clean-slate plan §2.9): a method a part has for one stage, found on its class or a superclass.
 *
 * @param stage     the stage, by name ({@code started}, {@code window-opened})
 * @param method    the method's name
 * @param inherited whether it is declared on a superclass, not the part's own class
 * @param where     the method's declaration
 */
public record Hook(String stage, String method, boolean inherited, Where where) {

    public Hook {
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(where, "where");
    }

    public static Hook of(String stage, String method) {
        return new Hook(stage, method, false, Where.named(method));
    }

    public Hook asInherited() {
        return new Hook(stage, method, true, where);
    }
}

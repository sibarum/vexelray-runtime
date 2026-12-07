package dev.vexelray.runtime.model;

import java.util.Map;
import java.util.Objects;

/**
 * The runtime's entry as a front end read it: the class carrying the profile's entry annotation, and that annotation's
 * members, every one, as source text (framework migration plan D4).
 *
 * <p>The model reads {@code name}, {@code formerNames} and {@code starters}, which every entry carries. The rest are the
 * profile's ({@code @VexelApp}'s {@code title}, {@code width}, {@code icon}, {@code startsHidden}), and only its
 * {@code members} hook reads them ({@code Profile.members}). Source text, because that is what a member is written
 * back into the wiring as, and what any front end can give: {@code "Rasterware"} with its quotes, {@code 1200},
 * {@code true}, {@code {"a", "b"}}, {@code app.Mark.class}.
 *
 * @param type        the entry class's canonical name
 * @param annotation  the entry annotation's canonical name
 * @param runtimeName the runtime's name, its {@code name} member
 * @param members     each member of the annotation, defaults included, by name, as source text
 * @param where       the entry, for a problem to be reported at
 */
public record Entry(String type, String annotation, String runtimeName, Map<String, String> members, Where where) {

    public Entry {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(annotation, "annotation");
        Objects.requireNonNull(runtimeName, "runtimeName");
        members = Map.copyOf(members);
        Objects.requireNonNull(where, "where");
    }

    /** The source text of {@code member}, or {@code null} when the annotation has no such member. */
    public String member(String member) {
        return members.get(member);
    }

    /** Whether {@code member} is the literal {@code true}. */
    public boolean isTrue(String member) {
        return "true".equals(members.get(member));
    }
}

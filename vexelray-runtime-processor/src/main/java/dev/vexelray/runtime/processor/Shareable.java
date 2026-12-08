// Copied from vexelray-framework 3aded73:vexelray-framework-processor/src/main/java/dev/vexelray/framework/processor/Shareable.java
// Departs: the generic half. vexelray-gui's handles and values accepted by contract (Node, Feed, ImageSdg,
// TechniqueView, Paint/Role/Ink) are named by no one here: a profile's Trust carries them, values (shared anywhere)
// apart from handles (shared only where a crossing is checked, as a payload), clean-slate plan §1.4. The drawn-state
// rules are the profile's own check. Mirrors.simple is the element's simple name.
package dev.vexelray.runtime.processor;

import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.NestingKind;
import javax.lang.model.element.RecordComponentElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Whether a value can cross a lane as itself: whether it is <b>deeply immutable</b>, so that sharing it is
 * indistinguishable from copying it (T2.4).
 *
 * <p><b>This is the check half of T2.4 and nothing more.</b> The ruled design has the processor emit a copier for
 * anything else, so that a mutable payload crosses as a copy. That is not built. Until it is, a payload that is not
 * provably immutable is refused, which is the same rule with the copy missing: it accepts less, and building the
 * copier later only accepts more, so it is additive. Nothing here is trusted on an annotation's word.
 *
 * <p><b>What is provable from a declaration, and so what is accepted:</b>
 * <ul>
 *   <li>primitives, their boxes, {@code String}, an enum, and a short list of JDK value types;</li>
 *   <li>a record whose every component is itself shareable;</li>
 *   <li>a {@code final} class whose fields, and every superclass's, are all {@code final} and shareable;</li>
 *   <li>a {@code sealed} interface or class whose every permitted subtype is shareable (and, for a class, whose
 *       own fields are);</li>
 *   <li>{@code Optional} of a shareable type;</li>
 *   <li>in a payload only ({@link #crossing}), a {@code List}, {@code Set} or {@code Map} of shareable types.</li>
 * </ul>
 * <b>What is refused, and why it is not a limitation of the check:</b> an array (mutable), an interface that is not
 * sealed (its implementations are unknown), any other generic type, a class with a mutable field, and an inner
 * class (it holds the instance that made it, through a field the declaration does not show). A collection is refused
 * outside a payload: as a job's field it is state the job made and can change.
 *
 * <p><b>Why a collection in a payload is accepted on trust.</b> {@code List<String>} might be an {@code ArrayList} its
 * sender still holds, and the type cannot say. Refusing it made the template send "close these five tabs" as five
 * messages with a count, a protocol written around the checker rather than the problem (ROADMAP fork 6, ruled
 * 2026-10-26). Unmodifiable is the sender's part, kept by building it with {@code List.copyOf}; a record that copies in
 * its compact constructor keeps it for every sender.
 */
public final class Shareable {

    /**
     * What a profile accepts on a type's own contract (clean-slate plan §1.4), where a declaration cannot prove it:
     * {@code values} everywhere, as the GUI's {@code Paint} is; {@code handles} only in what crosses, as its
     * {@code Feed} is, a seam built to be handed over and never state a holder keeps.
     */
    public record Trust(Set<String> values, Set<String> handles) {

        public static final Trust NONE = new Trust(Set.of(), Set.of());

        public Trust {
            values = Set.copyOf(values);
            handles = Set.copyOf(handles);
        }

        /** This and {@code other}: what either accepts. */
        public Trust and(Trust other) {
            Set<String> v = new HashSet<>(values);
            v.addAll(other.values);
            Set<String> h = new HashSet<>(handles);
            h.addAll(other.handles);
            return new Trust(v, h);
        }

        Set<String> crossing() {
            Set<String> all = new HashSet<>(values);
            all.addAll(handles);
            return all;
        }
    }

    private static final Set<String> VALUES = Set.of(
            "java.lang.String", "java.lang.Boolean", "java.lang.Byte", "java.lang.Short", "java.lang.Character",
            "java.lang.Integer", "java.lang.Long", "java.lang.Float", "java.lang.Double",
            "java.math.BigInteger", "java.math.BigDecimal", "java.util.UUID", "java.net.URI", "java.nio.file.Path",
            "java.time.Instant", "java.time.Duration", "java.time.LocalDate", "java.time.LocalTime",
            "java.time.LocalDateTime", "java.time.ZonedDateTime", "java.time.OffsetDateTime");

    /** What a payload may hold when what each holds is shareable: {@link #crossing}. */
    private static final Set<String> COLLECTIONS = Set.of("java.util.List", "java.util.Set", "java.util.Map");

    private Shareable() {
    }

    /**
     * Why a value of this type cannot cross a lane as itself, as a path from the value to the first thing that stops
     * it, or {@code null} when it can. For state that stays, a job's field or a provided value: a collection there is
     * refused, because it is one the holder made and can change.
     */
    public static String why(TypeMirror type, Trust trust) {
        return why(type, "", new HashSet<>(), false, trust.values());
    }

    /**
     * Why a payload of this type cannot cross, as {@link #why(TypeMirror, Trust)}, except that a {@code List},
     * {@code Set} or {@code Map} inside it is accepted when what it holds is shareable (ROADMAP fork 6), and a trusted
     * handle is accepted too.
     */
    public static String crossing(TypeMirror type, Trust trust) {
        return why(type, "", new HashSet<>(), true, trust.crossing());
    }

    private static String why(TypeMirror type, String path, Set<String> visiting, boolean collections, Set<String> trusted) {
        if (type.getKind().isPrimitive()) {
            return null;
        }
        if (type.getKind() == TypeKind.ARRAY) {
            return at(path, type + " is an array, which anyone holding it can change");
        }
        if (type.getKind() != TypeKind.DECLARED) {
            return at(path, type + " is not a type that can be checked");
        }
        DeclaredType declared = (DeclaredType) type;
        TypeElement element = (TypeElement) declared.asElement();
        String name = element.getQualifiedName().toString();
        if (VALUES.contains(name) || trusted.contains(name) || element.getKind() == ElementKind.ENUM) {
            return null;
        }
        if (!declared.getTypeArguments().isEmpty()) {
            if (name.equals("java.util.Optional")) {
                return why(declared.getTypeArguments().get(0), path, visiting, collections, trusted);
            }
            if (collections && COLLECTIONS.contains(name)) {
                for (TypeMirror held : declared.getTypeArguments()) {
                    String why = why(held, join(path, simple(element) + " of " + held), visiting, collections, trusted);
                    if (why != null) {
                        return why;
                    }
                }
                return null;
            }
            return at(path, type + " has type arguments, and what they hold cannot be proven immutable from the"
                    + " type: a " + simple(element) + " may be a mutable one its sender still holds");
        }
        if (!visiting.add(name)) {
            return null; // a recursive type: the first visit decides it
        }
        try {
            return structure(element, path, visiting, collections, trusted);
        } finally {
            visiting.remove(name);
        }
    }

    private static String structure(TypeElement element, String path, Set<String> visiting, boolean collections, Set<String> trusted) {
        String simple = simple(element);
        switch (element.getKind()) {
            case RECORD -> {
                for (RecordComponentElement c : element.getRecordComponents()) {
                    String why = why(c.asType(), join(path, simple + "." + c.getSimpleName()), visiting, collections, trusted);
                    if (why != null) {
                        return why;
                    }
                }
                return null;
            }
            case INTERFACE -> {
                if (!element.getModifiers().contains(Modifier.SEALED)) {
                    return at(path, simple + " is an interface that is not sealed, so what implements it is unknown");
                }
                for (TypeMirror permitted : element.getPermittedSubclasses()) {
                    String why = why(permitted, join(path, simple), visiting, collections, trusted);
                    if (why != null) {
                        return why;
                    }
                }
                return null;
            }
            case CLASS -> {
                if (element.getModifiers().contains(Modifier.SEALED)) {
                    String why = fields(element, path, visiting, collections, trusted);
                    if (why != null) {
                        return why;
                    }
                    for (TypeMirror permitted : element.getPermittedSubclasses()) {
                        why = why(permitted, join(path, simple), visiting, collections, trusted);
                        if (why != null) {
                            return why;
                        }
                    }
                    return null;
                }
                if (!element.getModifiers().contains(Modifier.FINAL)) {
                    return at(path, simple + " is neither final nor sealed, so a subclass could add mutable state");
                }
                return fields(element, path, visiting, collections, trusted);
            }
            default -> {
                return at(path, simple + " is " + element.getKind().toString().toLowerCase(Locale.ROOT)
                        .replace('_', ' ') + ", which cannot be checked");
            }
        }
    }

    /**
     * The instance state of a class: its own fields and every superclass's, up to {@code Object}. Only the class whose
     * finality was checked is asked to be final; a superclass is not, by definition, and what matters about it is what
     * it holds. A class that holds its enclosing instance is refused at any level, because that reference is a field
     * javac never shows.
     */
    private static String fields(TypeElement element, String path, Set<String> visiting, boolean collections, Set<String> trusted) {
        for (TypeElement at = element; at != null; at = superclass(at)) {
            String simple = simple(at);
            if (holdsItsMaker(at)) {
                return at(join(path, simple), "is an inner class, so it holds a reference to the instance that"
                        + " made it, which the sender still has. Declare it static");
            }
            for (VariableElement f : ElementFilter.fieldsIn(at.getEnclosedElements())) {
                if (f.getModifiers().contains(Modifier.STATIC)) {
                    continue;
                }
                String where = join(path, simple + "." + f.getSimpleName());
                if (!f.getModifiers().contains(Modifier.FINAL)) {
                    return at(where, "is not final, so it can change after the value has been sent");
                }
                String why = why(f.asType(), where, visiting, collections, trusted);
                if (why != null) {
                    return why;
                }
            }
        }
        return null;
    }

    /** The superclass, or {@code null} at {@code Object}. */
    private static TypeElement superclass(TypeElement element) {
        TypeMirror parent = element.getSuperclass();
        if (parent.getKind() != TypeKind.DECLARED) {
            return null;
        }
        TypeElement up = (TypeElement) ((DeclaredType) parent).asElement();
        return up.getQualifiedName().contentEquals("java.lang.Object") ? null : up;
    }

    /** A non-static member class, or a local or anonymous one: it carries its enclosing instance or captures. */
    private static boolean holdsItsMaker(TypeElement element) {
        NestingKind nesting = element.getNestingKind();
        return nesting == NestingKind.LOCAL || nesting == NestingKind.ANONYMOUS
                || nesting == NestingKind.MEMBER && !element.getModifiers().contains(Modifier.STATIC);
    }

    private static String simple(TypeElement element) {
        return element.getSimpleName().toString();
    }

    private static String join(String path, String step) {
        return path.isEmpty() ? step : path + " -> " + step;
    }

    private static String at(String path, String reason) {
        return path.isEmpty() ? reason : path + ": " + reason;
    }
}

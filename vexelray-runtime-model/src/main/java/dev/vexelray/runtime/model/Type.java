package dev.vexelray.runtime.model;

import java.util.List;
import java.util.Objects;

/**
 * A type, by canonical name, with its type arguments: {@code sibarum.atchung.Sender<app.Doc>}. A primitive is its
 * keyword ({@code int}); {@code void} is a recipe's return when it is run for its effect. A wildcard or a type variable
 * is {@link #UNKNOWN}, which has no name to resolve.
 *
 * <p>Two types are the same when their names and arguments are: the front end has erased nothing it means to keep.
 *
 * @param name canonical name, or a primitive's keyword
 * @param args type arguments, in order; empty for a raw or non-generic type
 */
public record Type(String name, List<Type> args) {

    /** What a wildcard, a type variable or anything else with no canonical name is. */
    public static final Type UNKNOWN = new Type("?", List.of());
    public static final Type VOID = new Type("void", List.of());

    private static final List<String> PRIMITIVES = List.of("boolean", "byte", "short", "char", "int", "long", "float",
            "double");

    public Type {
        Objects.requireNonNull(name, "name");
        args = List.copyOf(args);
    }

    public static Type of(String name, Type... args) {
        return new Type(name, List.of(args));
    }

    /** Whether this is {@code wrapper<T>} with one declared {@code T}: {@code All<Piece>}, {@code Optional<Centre>}. */
    public Type piece(String wrapper) {
        if (!name.equals(wrapper) || args.size() != 1) {
            return null;
        }
        Type piece = args.get(0);
        return piece.declared() ? piece : null;
    }

    /** Whether this is a class or interface type with a name, not a primitive, {@code void} or {@link #UNKNOWN}. */
    public boolean declared() {
        return !primitive() && !this.equals(VOID) && !this.equals(UNKNOWN);
    }

    public boolean primitive() {
        return args.isEmpty() && PRIMITIVES.contains(name);
    }

    /** The simple name, as a message says it: {@code Sender<Doc>}. */
    public String simple() {
        StringBuilder out = new StringBuilder(name.substring(name.lastIndexOf('.') + 1));
        if (!args.isEmpty()) {
            out.append('<');
            for (int i = 0; i < args.size(); i++) {
                out.append(i == 0 ? "" : ", ").append(args.get(i).simple());
            }
            out.append('>');
        }
        return out.toString();
    }

    @Override
    public String toString() {
        if (args.isEmpty()) {
            return name;
        }
        StringBuilder out = new StringBuilder(name).append('<');
        for (int i = 0; i < args.size(); i++) {
            out.append(i == 0 ? "" : ", ").append(args.get(i));
        }
        return out.append('>').toString();
    }
}

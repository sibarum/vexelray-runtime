package dev.vexelray.runtime.model;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * What the wiring builds, in order: each part with the phase it is built in, the modes it is built in, and where each
 * of its arguments comes from. Every decision a generated wiring embodies is here; writing it as Java is the
 * generator's, and is only spelling.
 *
 * @param steps in construction order: everything a step takes is built by an earlier step, or by the host
 */
public record Plan(List<Step> steps) {

    public Plan {
        steps = List.copyOf(steps);
    }

    /** The step that builds {@code part}, or {@code null}. */
    public Step step(Part part) {
        for (Step s : steps) {
            if (s.part().equals(part)) {
                return s;
            }
        }
        return null;
    }

    /** The steps of one phase, in order. */
    public List<Step> phase(String phase) {
        return steps.stream().filter(s -> s.phase().equals(phase)).toList();
    }

    /**
     * One part's construction.
     *
     * @param part  what is built
     * @param phase the latest phase of anything it takes (a view's floored at the profile's view phase)
     * @param modes the modes it is built in: its declared ones, narrowed to where everything it takes exists
     * @param args  one per parameter, in order
     */
    public record Step(Part part, String phase, Set<String> modes, List<Arg> args) {
        public Step {
            Objects.requireNonNull(part, "part");
            Objects.requireNonNull(phase, "phase");
            modes = Set.copyOf(modes);
            args = List.copyOf(args);
        }
    }

    /** Where one argument comes from. */
    public sealed interface Arg {

        /** A value the host hands out. */
        record FromHost(Environment.Root root) implements Arg { }

        /** A {@code @Setting}, typed by its parameter. */
        record FromSetting(Param.Setting setting, Type type) implements Arg { }

        /** A sender on a declared channel; {@code from} is the part sending, whose kind decides how it is built. */
        record Sends(Channel channel, Part from) implements Arg { }

        /** A daemon's sender of {@code channel}'s payload down each of {@code ends} (clean-slate plan Q23). */
        record PeerSends(Channel channel, List<String> ends) implements Arg {
            public PeerSends {
                ends = List.copyOf(ends);
            }
        }

        /** A part's own {@code Owned<T>} or {@code Live<T>} of {@code state}, made by its bindings (bindings plan B2). */
        record Binds(Type state, boolean owns) implements Arg { }

        /**
         * A component's own ledger of {@code state} (flows plan F6): a builder the wiring makes from the state's
         * {@code INITIAL}, the flows' steps on it declared, for the component to declare its own on and build.
         */
        record Ledger(Type state) implements Arg { }

        /** A component's own inbox on its lane, subscribed to what {@code @Hears} lists. */
        record OwnInbox(String lane, List<Channel> hears) implements Arg {
            public OwnInbox {
                hears = List.copyOf(hears);
            }
        }

        /** What an earlier step built: in each mode, the one writer that wins it. */
        record Built(Type type, List<Part> writers) implements Arg {
            public Built {
                writers = List.copyOf(writers);
            }
        }

        /** {@code All<T>}: every provider of {@code piece}, in the order of their names. */
        record Every(Type piece, List<Part> providers) implements Arg {
            public Every {
                providers = List.copyOf(providers);
            }
        }

        /** {@code Optional<T>}: the writers of {@code piece}, or none, in which case it is empty. */
        record Maybe(Type piece, List<Part> writers) implements Arg {
            public Maybe {
                writers = List.copyOf(writers);
            }
        }
    }
}

package dev.vexelray.runtime.spi;

import java.util.Objects;

/**
 * A value the host owns and hands out through an accessor, from the phase that accessor refuses before: one row of
 * today's {@code Framework.ROOTS}, with the portability flag added (clean-slate plan §2.5).
 *
 * @param type     the value's type, by canonical name
 * @param accessor the host method returning it, or empty for the host itself
 * @param phase    the first phase a part is handed it, which is what a part taking it is inferred into
 * @param onMain   whether it is the main thread's (T2.2, T3.1)
 * @param local    whether it is local to its runtime: a daemon may take it only by saying so (plan §2.5)
 */
public record Root(String type, String accessor, String phase, boolean onMain, boolean local) {

    public Root {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(accessor, "accessor");
        Objects.requireNonNull(phase, "phase");
        if (onMain && !local) {
            throw new IllegalArgumentException(type + ": a main-thread value is local to its runtime by nature");
        }
    }

    /** The expression the generated wiring reads it with, over the phase method's {@code host} parameter. */
    public String expression() {
        return accessor.isEmpty() ? "host" : "host." + accessor + "()";
    }
}

package dev.vexelray.runtime.model;

import java.util.function.Consumer;

/**
 * A check over the model that a profile adds (clean-slate plan §2.2, §2.10): it sees the resolved program, so it runs
 * for every front end, Java or Pontif. A rule that reads Java bodies is not one of these: it belongs to the annotation
 * processor's front end.
 *
 * <p>A profile can only add refusals; the runtime's own ({@link Model#check()}) run first and cannot be lifted.
 */
@FunctionalInterface
public interface Rule {

    /** Report what {@code model} breaks, if anything. */
    void check(Model model, Consumer<Problem> report);
}

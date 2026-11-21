package dev.vexelray.runtime.spi;

import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.element.Element;

/**
 * A rule a profile adds: today's {@code SpiBoundary}, {@code TechniqueCalls} and {@code StepCheck}'s draw rules, as the
 * GUI profile's (clean-slate plan §2.2).
 *
 * <p><b>The javac half of the split</b> (plan §2.10): a check here reads Java bodies, which only the annotation
 * processor's front end has. A rule about the program, which every front end should get, is a
 * {@link dev.vexelray.runtime.model.Rule} over the model, returned by {@link Profile#rules()}. Whether this half moves
 * into {@code -processor}, as the plan's §3.1 table has it, is settled when the processor reads bodies.
 */
@FunctionalInterface
public interface Check {

    /** Run over one round. */
    void check(Context context);

    /** What a check is handed. */
    interface Context {
        ProcessingEnvironment env();

        RoundEnvironment round();

        /** The active profile. */
        Profile profile();

        /** A compile error at {@code at}. */
        void error(Element at, String message);

        /** A note at {@code at}, shown at the build. */
        void note(Element at, String message);
    }
}

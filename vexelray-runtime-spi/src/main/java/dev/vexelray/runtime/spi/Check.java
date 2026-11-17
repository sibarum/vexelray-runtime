package dev.vexelray.runtime.spi;

import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.element.Element;

/**
 * A rule a profile adds: today's {@code SpiBoundary}, {@code TechniqueCalls} and {@code StepCheck}'s draw rules, as the
 * GUI profile's (clean-slate plan §2.2).
 *
 * <p><b>Provisional.</b> The plan has a check see the resolved model (bindings, channels, roots) and the {@code Trees}
 * reader, so the draw rules need no second tree walk. That model is built with the processor (R3); until then a check
 * gets the round and reports through {@link Context}, which is the part that will not change.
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

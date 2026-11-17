// Copied from vexelray-framework 3aded73:vexelray-framework-api/src/main/java/dev/vexelray/framework/api/OnMode.java
package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Build this component, or call this {@link Provides} method, only in the listed run modes, by name. The modes are the profile's ({@code Profile.modes()}): a mode it does not
 * declare is a compile error at this annotation, so a misspelt mode still fails the build (clean-slate plan §3.3,
 * option a: an annotation cannot take a value from an enum a profile defines).
 *
 * <p>Unlike {@link ConditionalOnType}, which is settled while compiling and compiled away, this is a runtime
 * branch: the mode comes from {@code args}, so the generated wiring contains an {@code if}. That is a branch
 * taken once at startup, not reflection, and it keeps the useful property — a value guarded to
 * a mode a headless machine is never launched in is never constructed there, so a headless machine never opens the backend
 * it does not have.
 *
 * <p>A component whose dependency is absent in the current mode is itself absent in that mode; the processor
 * will work that out and say so at the one place it can be read — the build — rather than leaving a null to be
 * discovered a phase later.
 *
 * <p><b>Checked and generated.</b> {@code vexelray-runtime-processor} asks the conflict question once per mode,
 * narrows each part to the modes everything it takes exists in — saying so, as a note at the build — and makes a
 * part that exists in no mode at all a compile error. The generated wiring carries the {@code if}. See
 * {@link dev.vexelray.runtime.api} for which half of this package is built.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface OnMode {

    /** The modes this exists in. Empty means every mode, which is what leaving the annotation off means too. */
    String[] value();
}

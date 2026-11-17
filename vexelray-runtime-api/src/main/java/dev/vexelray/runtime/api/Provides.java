// Copied from vexelray-framework 3aded73:vexelray-framework-api/src/main/java/dev/vexelray/framework/api/Provides.java
package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A factory method for one container-managed value, inside a {@link Configuration} class.
 *
 * <p>The method's return type is what it provides; its parameters are what it needs, resolved like any
 * component's. It is called once.
 *
 * <p><b>Returning {@code null} is a supported answer, which is why an absent backend is not an error.</b> The
 * stack this wires is full of optional ones: {@code Tactroller.open()} throws where there is no input backend
 * and {@code Clipboard.open()} where there is no clipboard, and the hand-written application edge answers both
 * by catching and returning {@code null}, on the stated grounds that "a window nobody can click is a degraded
 * window rather than a failed launch". A {@code null} here means <em>absent</em>: the value is never closed and
 * its frame hooks never run, every part that takes its type is still built and is handed the {@code null} — so a
 * dependent that does not tolerate absence fails in its own code — and the framework reports it once, rather than
 * each provider printing its own apology: one {@code WARN} line on {@code framework.wiring}, written where the
 * provider is called, naming it and each part then built with the null. A type the framework takes back
 * ({@code Appearance}, an input or clipboard backend, ...) is left as the framework's own.
 *
 * <p>A provider for a type the framework also supplies wins over it silently, provided the framework's is
 * marked {@link Default}. Two non-default providers for one type will be a compile error.
 *
 * <p><b>It returns an interface, when the type is this build's own.</b> Generated code can swap what it constructs
 * without touching a call site only if the call sites were written against something that can have a second
 * implementation. A type that arrives as a class file from another jar — {@code Tactroller}, {@code Clipboard},
 * {@code Settings}, all {@code final} — cannot be given one by the application, and those are exactly the types
 * {@link Configuration} exists for, so the rule is kept where it can be. A record, a primitive or an array is a
 * value, and a value is not the container's business.
 *
 * <p><b>A recipe run for its effect returns {@code void}</b>: arming a close gate, restoring last time's session,
 * binding a part to the device once there is one. It is called once, in the phase its parameters put it in, and
 * provides nothing, so nothing can take it and two of them never conflict. One that takes a main-thread value is
 * marked {@link MainThread}, as a provider would be. An effect that has to be undone when the application closes
 * returns an {@code AutoCloseable} instead, which the framework closes.
 *
 * <p>A provider never takes a {@link Component}: a value holding one could be injected anywhere, carrying the
 * component across lanes without a check seeing it (T3.7).
 *
 * <p><b>Package-private classes of the application's own are exempt</b> from the interface rule, for the same
 * reason: nothing outside the package can hold a call site against one, so swapping it is always the
 * application's own edit. A record is refused whatever its visibility — that objection is that it is a value.
 *
 * <p><b>Checked and generated.</b> {@code vexelray-runtime-processor} holds every rule above that a declaration
 * can decide, and the generated wiring calls each winning provider once, in the phase its parameters put it in. A
 * parameter nothing supplies — not a framework value, a {@link Setting}, or another provider's type — is a compile
 * error naming it. See {@link dev.vexelray.runtime.api} for which half of this package is built.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Provides {
}

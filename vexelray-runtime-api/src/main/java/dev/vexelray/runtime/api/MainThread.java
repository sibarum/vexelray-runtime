// Copied from vexelray-framework 3aded73:vexelray-framework-api/src/main/java/dev/vexelray/framework/api/MainThread.java
package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * This value may only be touched on the main thread.
 *
 * <p><b>Refused in an application since 0.2</b> (T7.1, ROADMAP fork 4): no application code runs on the main thread,
 * so no part of an application is the main thread's, and {@code vexelray-runtime-processor} reports this annotation
 * wherever it finds it. The framework's own main-thread values are marked in its table instead, and a part taking one
 * is refused (T2.2), a view excepted. What follows is the rule it carried in 0.1.
 *
 * <p>The constraint is not the framework's invention. {@code vexelray-gui/CLAUDE.md} states it as a fact about
 * the stack — <i>"Vulkan, the window and present stay on the main thread"</i> — and lists it under constraints
 * that are <i>not visible in the code</i>. That is the problem this annotation exists to fix: it was true,
 * load-bearing, and enforced by nothing but the reader's memory.
 *
 * <p>What the processor will check is one rule, in one direction: <b>a main-thread value may not be injected
 * into anything that is not itself main-thread.</b> A worker-safe component asking for a {@code GuiApp} becomes
 * a compile error naming both types, rather than a Vulkan call from a worker thread that happens to survive
 * testing on one driver. Nothing is checked at runtime, so the annotation costs the binary nothing.
 *
 * <p>The inverse is deliberately allowed: a main-thread component may depend on worker-safe values freely.
 * Handing the render thread an immutable model or a settings record is not a violation of anything, and
 * requiring an annotation for it would put {@code @MainThread} on most of an application.
 *
 * <p>Applied to a type, it describes every instance. Applied to a {@link Provides} method, it describes that
 * one value — which is how a type from another repo, with no annotation of its own, gets the same protection.
 *
 * <p><b>Checked.</b> The rule above is a compile error from {@code vexelray-runtime-processor}, into a
 * {@link Component}'s constructor and into a {@link Provides} method whose value is not main-thread. It is only
 * as good as where it is applied, and the type that most needs it lives in another repo and carries nothing:
 * {@code GuiApp}. So the processor's own table of what the framework hands out marks it main-thread instead, and a
 * worker asking for the {@code GuiApp} is the compile error the paragraph above promises. See
 * {@link dev.vexelray.runtime.api} for which half of this package is built.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface MainThread {
}

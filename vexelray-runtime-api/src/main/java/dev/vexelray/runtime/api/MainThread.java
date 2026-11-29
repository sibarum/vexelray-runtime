// Copied from vexelray-framework 3aded73:vexelray-framework-api/src/main/java/dev/vexelray/framework/api/MainThread.java
package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * This value may only be touched on the main thread.
 *
 * <p><b>Whether application code may carry it is the profile's</b> (clean-slate plan §2.3, ruled 2026-11-28). Every
 * runtime has a host that owns the main thread, and the profile says whether the host lends it:
 *
 * <ul>
 *   <li><b>A profile that keeps it</b> (the GUI's, whose main thread drives the window) refuses this annotation in
 *       application code (T7.1). Its own main-thread values are marked in its table instead, and a part taking one
 *       is refused (T2.2), a view excepted.</li>
 *   <li><b>A profile that lends it</b> (the headless one) lets <b>at most one</b> {@link Daemon} be
 *       {@code @MainThread}. The host runs that daemon's mailbox on the main thread instead of starting a thread for
 *       it: a library with main-thread affinity, or a process whose one job is a loop. That daemon is never portable
 *       (plan §2.5), and a {@link Provides} method that is {@code @MainThread} itself may take a main-thread
 *       value.</li>
 * </ul>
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
 * {@link Component}'s constructor, into a daemon that is not the {@code @MainThread} one, and into a {@link Provides}
 * method whose value is not main-thread; so are a second {@code @MainThread} daemon, and one under a profile that keeps
 * the main thread. It is only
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

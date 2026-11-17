package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A component with a thread of its own, outside the tick, that the runtime talks with both ways for as long as it
 * runs: <b>the runtime's basic unit</b> (ruled 2026-11-17; clean-slate plan §2.4).
 *
 * <p>The mechanics are vexelray-framework's {@code docs/components.md} section 14 (ruled 2026-11-12), which all stand:
 * one platform thread named {@code vexel-daemon-<name>}, started after every part is built and kept for the runtime's
 * life; a mailbox (atchung's {@code Pump}) drained one delivery at a time, parked when empty; {@link Subscribe}
 * methods with edge capacity 64 and an overflow that names the fix; cancelling by message, asked mid-delivery through
 * {@link Superseded}; an ordered shutdown with a bounded wait, then an interrupt; not watched by the watchdog; and what
 * it sends arrives from outside, as a source's does. What changed on 2026-11-17 is its standing: not a fourth kind of
 * framework component, but what a runtime is built from.
 *
 * <pre>{@code
 * @Daemon
 * public final class Store extends LogDaemon {          // a library's abstract daemon, hooks and all
 *     public Store(@Setting("store.dir") String dir, Sender<Stored> stored) { super(dir); this.stored = stored; }
 *
 *     @Subscribe
 *     void put(Put put, Superseded superseded) { ... }
 *
 *     @Stopping
 *     void flush() { super.flush(); ... }               // overrides LogDaemon's @Stopping, calls it explicitly
 * }
 * }</pre>
 *
 * <p><b>Fixed at compile time.</b> The processor sees every daemon a runtime has; nothing creates one while it runs,
 * and there are no keyed instances. Work that varies is messages in one daemon's mailbox, or more runtimes.
 *
 * <p><b>Lifecycle.</b> A daemon may declare hook methods ({@link Started}, {@link Stopping}, {@link Stopped}, and any
 * annotation its profile meta-annotates with {@link Hook}). A {@code started} or {@code stopping} hook runs on the
 * daemon's own thread, so it keeps the confinement rule its {@code @Subscribe} methods keep. Hook methods are found on
 * superclasses too, which is how a library ships an abstract daemon whose hooks do the common part (plan §2.9).
 *
 * <p><b>One class is one kind.</b> Not with {@link Source}, {@link Destination}, {@link Component}, {@link Job} or
 * {@link View} on the same class.
 *
 * <p><b>Runtime half built, processor half not yet.</b> {@code Daemons} in {@code vexelray-runtime-core} runs a
 * daemon and its hooks from a hand-written wiring. The processor's checks and generation are R4.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Daemon {

    /**
     * The daemon's name, in its thread's name ({@code vexel-daemon-<name>}) and its log rows. Empty, the default, is
     * the class's simple name in lower case. A name is a letter, then letters, digits, {@code .}, {@code _} or
     * {@code -}.
     */
    String name() default "";
}

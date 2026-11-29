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
 * <p><b>Pacing</b> (clean-slate plan Q20). After each batch a daemon parks until its next frame, so what arrives while
 * it works waits for that frame; a daemon that had a quiet frame hears a message at once. A storm is taken a batch a
 * frame, and two daemons answering each other forever answer once a frame each. The runtime has a shared pacing (a 30 Hz
 * frame headless); {@link #frame}, {@link #batch}, {@link #stall} and {@link #busy} change it for one daemon. The fast
 * daemons are the ones that say so:
 *
 * <pre>{@code
 * @Daemon(frame = "5ms", batch = 256)          // a replica under write load
 * @Daemon(frame = Daemon.BACK_TO_BACK)         // the next batch at once, as before Q20
 * }</pre>
 *
 * <p><b>Start order</b> (plan §2.9.1). Every {@code started} hook in a runtime has returned before any daemon's first
 * delivery, and the hooks run one at a time in construction order. {@link #after} moves this daemon's hooks after the
 * listed daemons' on the way up, and before them on the way down, where nothing built one from the other:
 *
 * <pre>{@code
 * @Daemon(after = Journal.class)               // binds its port once the journal has opened and replayed
 * final class Listener { @Started void bind() { ... } }
 * }</pre>
 *
 * <p>A {@code started} hook is waited for as long as {@link #stall}, so a daemon that replays a large log says so
 * there.
 *
 * <p><b>Checked.</b> Each duration's spelling; a batch of at least one or {@link #MAILBOXES}; every mailbox bounded
 * (a batch is at most what they hold); loops of topics between daemons, each said once, and refused when every
 * daemon on it runs back to back; and each class in {@link #after} a daemon of this runtime, with no loop of them.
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

    /** A {@link #frame} of none: the next batch is taken at once. */
    String BACK_TO_BACK = "0";

    /** A {@link #batch} that keeps the runtime's shared one. */
    int SHARED = 0;

    /** A {@link #batch} of no limit beyond what the daemon's mailboxes hold, which is finite. */
    int MAILBOXES = -1;

    /**
     * How long after a batch begins the daemon takes its next: a whole number and a unit ({@code "50ms"}, {@code "2s"};
     * units {@code ns}, {@code us}, {@code ms}, {@code s}, {@code m}), or {@link #BACK_TO_BACK}. Empty keeps the
     * runtime's.
     */
    String frame() default "";

    /**
     * The most deliveries one batch takes; what is left is the next frame's, first, still in arrival order.
     * {@link #MAILBOXES} for no limit beyond the mailboxes, {@link #SHARED} for the runtime's.
     */
    int batch() default SHARED;

    /** How long one batch may run before the watchdog reports the daemon, as {@link #frame} is written. */
    String stall() default "";

    /**
     * How long the daemon may find work waiting at every frame before the watchdog reports it: a paced loop is found,
     * not silently tolerated. Written as {@link #frame} is.
     */
    String busy() default "";

    /**
     * The daemons whose hooks run before this one's on every forward stage ({@code started}, a profile's
     * {@code args-parsed}), and after them on every reverse one ({@code stopping}, {@code stopped}). Each is a
     * {@code @Daemon} of the same runtime; across runtimes, the link's gate is the wait. Empty, the default: construction
     * order alone.
     */
    Class<?>[] after() default {};
}

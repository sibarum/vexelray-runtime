package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Makes an annotation a lifecycle hook: a method carrying it is called when the named stage is fired
 * (clean-slate plan §2.9).
 *
 * <p><b>The one mechanism behind every hook, for any kind of executable.</b> The runtime declares three stages every
 * runtime has, and uses this for {@link Started}, {@link Stopping} and {@link Stopped}. A profile declares its own
 * stages ({@code Profile.stages()}) and ships an annotation for each, meta-annotated here:
 *
 * <pre>{@code
 * @Hook("window-opened")                                  // the GUI profile's
 * @Target(ElementType.METHOD) @Retention(RetentionPolicy.CLASS)
 * public @interface WindowOpened {}
 *
 * @Hook("args-parsed")                                    // a CLI profile's
 * @Target(ElementType.METHOD) @Retention(RetentionPolicy.CLASS)
 * public @interface ArgsParsed {}
 * }</pre>
 *
 * <p>The processor recognises any annotation carrying {@code @Hook}, so a new stage needs no change to it. The host
 * fires a stage by name ({@code Lifecycle.fire}), and the generated wiring registers each hook method as a direct
 * method reference: no reflection, nothing for native-image to be told.
 *
 * <p><b>A hook method</b> takes its stage's payload or nothing (the built-in three hand none), returns {@code void},
 * declares no checked exception, and is one per stage per class. It is found on superclasses too; a subclass's hook for the same stage overrides the inherited one, as a
 * Java method would, and calls {@code super} if it wants both.
 *
 * <p><b>Checked and generated</b> (R3/R4). {@code vexelray-runtime-processor} reads hook methods, on superclasses
 * too, into the wiring model, which refuses a stage the profile does not declare at the hook; the generated wiring
 * registers each with {@code Lifecycle}, and {@code Daemons} runs a daemon's on its own thread.
 *
 * <p><b>Payloads, and stages that fire each time</b> (plan Q11 and §2.9.1, ruled and built 2026-11-28). A profile's
 * stage may carry a payload, declared once on the stage ({@code Profile.stages()}), and a hook takes it or nothing:
 * {@code @WindowOpened void opened(WindowKey key)}. A stage that happens many times, a window opened or a peer lost, is
 * an <i>each</i> stage: it fires after {@code started} any number of times, and a daemon's or a component's hook for it
 * is a mailbox, heard on its own thread or lane in arrival order with its mail. A source, destination or view does not
 * hook one. The order between daemons' hooks is {@code @Daemon(after = ...)}.
 */
@Target(ElementType.ANNOTATION_TYPE)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Hook {

    /**
     * The stage's name: lower case words joined by {@code -}, declared by the runtime ({@link #STARTED},
     * {@link #STOPPING}, {@link #STOPPED}) or by the profile.
     */
    String value();

    /** After every part is built and every daemon's thread is running, before any first delivery. Forward order. */
    String STARTED = "started";

    /** When the orderly close begins, before the bounded wait for daemons. Reverse construction order. */
    String STOPPING = "stopping";

    /** After the last tick and every daemon has ended, before parts are closed. Reverse construction order. */
    String STOPPED = "stopped";
}

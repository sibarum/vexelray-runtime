package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a headless runtime's entry class, and carries what every runtime needs and nothing a window does.
 *
 * <p><b>Ruled</b> (clean-slate plan Q10, 2026-11-28). Modelled member for member on {@code @VexelApp}'s
 * {@code name}, {@code formerNames} and {@code starters}, which the GUI entry keeps beside its window facts, so that
 * when vexelray-framework migrates, the processor reads the same three members off whichever entry the compilation
 * has. The identity members are not put on a {@link Configuration}, which says how parts are built, not which
 * runtime they make.
 *
 * <pre>{@code
 * @VexelRuntime(name = "shard", starters = StorageStarter.class)
 * public final class Shard {
 *     public static void main(String[] args) {
 *         Headless.run(new ShardWiring(), args);
 *     }
 * }
 * }</pre>
 *
 * <p>Selects the headless profile: the processor runs the profile whose entry the compilation uses (plan §2.1). A
 * spawned runtime's parent names the generated {@code <Name>Wiring} beside this class (plan §2.6).
 *
 * <p><b>Checked and generated</b> (R3). {@code vexelray-runtime-processor} reads the compilation holding this, its
 * starters and the parts they list into the wiring model, checks it, and writes {@code <Entry>Wiring} beside this
 * class. A hand-written wiring is still allowed, as the {@code Wiring} base says.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface VexelRuntime {

    /**
     * The runtime's own name: its home directory, its log names and, with the build bill, its id. Stable across
     * releases, as {@code @VexelApp}'s is.
     */
    String name();

    /** The names this runtime had before; its home directory under a former name moves to the new one. */
    String[] formerNames() default {};

    /**
     * The {@link Configuration} classes this runtime is built out of, beyond its own: listed, not discovered, for the
     * reasons {@code @VexelApp#starters()} gives.
     */
    Class<?>[] starters() default {};

    /**
     * This runtime runs only as one another spawns (clean-slate plan R5, Q7): what its parts read that nothing in it
     * owns, and the replies it gives that nothing in it hears, are its parent's to own and hear. In its own
     * compilation they are then notes, and its wiring's {@link Surface} carries them, so the compilation of every
     * runtime that spawns it holds that runtime to them, as errors at the {@link Spawn}. A runtime that also runs on its
     * own leaves this false and is held to them itself. <b>Draft spelling.</b>
     */
    boolean spawned() default false;
}

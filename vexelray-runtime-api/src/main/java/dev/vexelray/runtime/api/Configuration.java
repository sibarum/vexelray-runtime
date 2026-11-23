// Copied from vexelray-framework 3aded73:vexelray-framework-api/src/main/java/dev/vexelray/framework/api/Configuration.java
package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Holds {@link Provides} methods: the way a type the application does not own gets into the container.
 *
 * <p>{@code Tactroller}, {@code Clipboard} and {@code Settings} cannot carry a {@link Component} annotation —
 * they live in other repos and should not learn about this one. A configuration class is where the recipe for
 * one of them lives.
 *
 * <p><b>No proxying, and so no {@code proxyBeanMethods} to reason about.</b> Spring has to intercept calls
 * between {@code @Bean} methods because a second call would build a second instance; here the generated wiring
 * calls each method exactly once and passes the result on by reference, which is what a reader naively expects
 * and what a hand-written {@code main} already did. A {@code @Provides} method calling another one directly
 * will be a compile error rather than a silent second instance — ask for it as a parameter instead.
 *
 * <p>This is also the unit of auto-configuration. A starter is a configuration class, guarded by
 * {@link ConditionalOnType} where it touches something optional, that an application names in
 * {@link VexelRuntime#starters()}. <b>Named, not found</b> — see that method for why a framework that discovers its
 * starters has to walk the classpath to do it, and what the class literal buys instead.
 *
 * <p><b>Checked and generated.</b> {@code vexelray-runtime-processor} collects the {@link Provides} methods here
 * and on every starter, checks them, and the generated wiring constructs this class once — so it needs a
 * non-private constructor taking nothing, and a starter's is public — and calls each winning provider once. One
 * promise above is not kept: a {@code @Provides} calling another directly is a method body, and the processor
 * reads declarations. See {@link dev.vexelray.runtime.api} for which half of this package is built.
 *
 * <p><b>A configuration also lists the components and jobs of its module.</b> A processor sees the source of the
 * compilation it was handed, and nothing in a jar beside it — so when an application is split into modules, a
 * {@link Component} compiled in one of them is a class file to the module holding the {@link VexelRuntime}, and nothing
 * would construct it. The module says what it is made of here, and the application names the configuration as a
 * starter: listed, not discovered, for the reason {@link VexelRuntime#starters()} gives.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Configuration {

    /**
     * The {@link Component} classes this configuration brings, by class literal. Needed only for a component compiled
     * in another module than the {@link VexelRuntime}'s; one compiled beside it is found where it is declared, and
     * listing it as well changes nothing.
     */
    Class<?>[] components() default {};

    /** The {@link Job} classes this configuration brings, on the same terms as {@link #components()}. */
    Class<?>[] jobs() default {};

    /** The {@link Source} classes this configuration brings, on the same terms as {@link #components()}. */
    Class<?>[] sources() default {};

    /**
     * The {@link Destination} classes this configuration brings, on the same terms as {@link #components()}. A part that
     * is both a source and a destination is listed here, and found there too.
     */
    Class<?>[] destinations() default {};

    /**
     * The {@link Daemon} classes this configuration brings, by class literal: as {@link #components()}, needed only for
     * one compiled in another module than the {@link VexelRuntime}'s.
     */
    Class<?>[] daemons() default {};
}

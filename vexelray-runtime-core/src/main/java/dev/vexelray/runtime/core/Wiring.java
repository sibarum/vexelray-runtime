// Shape copied from vexelray-framework 3aded73:vexelray-framework-shell/src/main/java/dev/vexelray/framework/shell/Wiring.java
// Departs: two phases (config, run) for the headless profile instead of the GUI's six, taking a Host; the window's
// members (computeQueue, icon, closeHearers) stay with the GUI's Wiring; formerNames moved into RuntimeInfo.
package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Stability;

/**
 * What the annotation processor generates for a runtime, and the only thing its host knows about it: one method per
 * phase, called in order.
 *
 * <p><b>A sink, not a dispatch</b>, for the reason {@code Shell}'s wiring gives: a method per phase is a compile-time
 * conversation with every implementation when a phase is added, where a {@code build(phase, host)} would be a switch
 * with a default nobody wants.
 *
 * <p><b>The headless profile has two phases</b> (clean-slate plan §2.4): {@link #config} for settings-derived values,
 * and {@link #run} for everything else. A storage phase or a listening phase is a daemon starting in order, not a phase.
 * A profile with more phases has its own wiring base with a method each; the GUI's is vexelray-framework's
 * {@code Wiring}, with six, taking a {@code Shell}, which will extend {@link Host}.
 *
 * <p><b>Generated from the runtime's entry, and hand-writing one is supported.</b> The generated version is not
 * privileged: it extends this class with provider and constructor calls in phase order, the {@link Inboxes},
 * {@link Daemons} and {@link Lifecycle} registrations, and the disposer's, which is exactly what a hand-written one
 * does. Until the processor is built (R3), every runtime's wiring is hand-written.
 *
 * <p><b>A class rather than an interface</b>, so it cannot be a lambda by accident: {@link #info} is the only
 * abstract method, and {@code Wiring}'s own javadoc tells what went wrong when it was a functional interface.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public abstract class Wiring {

    /** The facts from the runtime's entry, as a constant. Nothing reads the annotation at run time. */
    public abstract RuntimeInfo info();

    /**
     * What this runtime was built from: the bill {@code vexelray-build-maven-plugin} wrote while it compiled, baked in
     * as a constant (clean-slate plan Q6). {@link BuildInfo#UNKNOWN}, the default, is a hand-written wiring, or a build
     * that did not run the plugin.
     */
    public BuildInfo build() {
        return BuildInfo.UNKNOWN;
    }

    /**
     * The message graph the runtime declares, as the bus-graph text (vexelray-inspector {@code docs/bus-graph.md});
     * {@code null}, the default, is a hand-written wiring, which declares none.
     */
    public String busGraph() {
        return null;
    }

    /** The constants of the channels {@link #busGraph} names; {@code null} for a hand-written wiring. */
    public java.util.List<sibarum.atchung.Topic<?>> topics() {
        return null;
    }

    /**
     * The runtime this binary runs when launched with {@code --runtime=<name>} (clean-slate plan Q13, ruled 2026-11-29):
     * this one by its own name, or a runtime it spawns, followed as far as those spawn in turn; {@code null} when it
     * cannot be that runtime. A generated wiring that spawns overrides it, so one binary holds every runtime it may
     * become, and a parent starts a child process from its own executable.
     */
    public Wiring runtime(String name) {
        return info().name().equals(name) ? this : null;
    }

    /**
     * Every {@code @Setting} key a command line for this runtime may give: its own, and those of the runtimes it
     * spawns, which it passes on to each child that declares them (clean-slate plan R5). A generated wiring that spawns
     * overrides it; by default, its own.
     */
    public java.util.Set<String> settingKeys() {
        return info().settingKeys();
    }

    /** The names {@link #runtime} answers to, this runtime's first: what a usage error lists. */
    public java.util.List<String> runtimes() {
        return java.util.List.of(info().name());
    }

    /**
     * The parts that hear {@link Answer}, by canonical name. An {@link Ask}'s answer reaches only the part it names, so
     * whoever shows the question can say, once, when a choice is offered by a part that will never hear the answer. A
     * generated wiring lists them; by default, none.
     */
    public java.util.List<String> answerHearers() {
        return java.util.List.of();
    }

    /** A fresh wiring of the same runtime, for a replay or a spawn to build its parts again from; null for none. */
    public Wiring again() {
        return null;
    }

    /** The {@code config} phase: settings-derived values. */
    public void config(Host host) {
    }

    /**
     * The {@code run} phase: every other part, every daemon and every hook. When it returns, the host starts what it
     * built ({@link Host#start}).
     */
    public void run(Host host) {
    }
}

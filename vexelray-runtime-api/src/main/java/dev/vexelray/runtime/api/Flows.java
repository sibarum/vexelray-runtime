package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A class of flows ({@code docs/plans/flows.md}): each of its static methods that returns a {@link Flow} declares one,
 * named {@code <Class>.<method>}, written in {@link Flow}'s calls alone.
 *
 * <pre>{@code
 * @Flows
 * public final class Greeting {
 *     static Flow shout() {
 *         return Flow.on(Line.class)
 *                 .then(Line.class, Flow.decide(Greeting::worth))         // the flow's own lane: Worth | Skip
 *                 .then(Worth.class, Flow.work(Shouter.class))            // the job lane: Shouted
 *                 .within(Duration.ofSeconds(5))
 *                 .then(Shouted.class, Flow.mutate(Written.class, Greeting::count))   // where Written is owned
 *                 .retrigger(Retrigger.QUEUE);
 *     }
 * }
 * }</pre>
 *
 * <p><b>Read, never run</b> (FQ1, ruled 2026-12-18). The processor reads each method's body as a small language:
 * {@code return}, then {@code Flow.on(...)} and the builder's calls, each step a {@code Flow.decide}, {@code mutate},
 * {@code check} or {@code work} naming a static method by reference or a {@code @Job} by its class. It checks the
 * flow on the wiring model and writes the coordinator, the steps' topics, and their mailboxes on each owner and job
 * into the generated wiring. The method itself is never called, and a body it cannot read is a compile error.
 *
 * <p>Every flow's coordinator is on the logic lane, sharing one inbox per {@code @Flows} class (FQ3). A coordinator on
 * a daemon is not offered yet.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Flows {
}

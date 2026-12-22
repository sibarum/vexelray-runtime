package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Says what a flow's step may give, where its signature cannot ({@code docs/plans/flows.md} §7.11): a ledger's step
 * ({@link Flow#step}), which returns its state and says its outcome through atchung's {@code Out}, or a step that
 * returns {@code Object}.
 *
 * <pre>{@code
 * @Gives({Confirmed.class, Declined.class, Cancelled.class})
 * public static State ask(State s, Unsaved u, Out out) { ... out.holdForPerson() ... }
 * }</pre>
 *
 * <p>Every flow that runs the step is then checked as one whose step returns a sealed type is: a link that takes what
 * nothing before it gives is a compile error, and so is an outcome no link takes in a flow that says what it
 * {@link Flow#ends} with. A sealed type listed stands for each type it permits, and an empty list for a step that ends
 * its run. Without this a ledger's step may give anything, and neither is caught.
 *
 * <p>List what the run goes on with, however it is given: a step that holds its run lists what a later step resumes it
 * with. atchung's failures ({@code TimedOut} and the like) need no listing. Where the processor can read the step's
 * body it holds it to the list: an {@code out.result} or a {@code return} there of a type not listed is a compile
 * error. It does not follow a helper the step calls, nor the step that resumes a held run.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Gives {

    /** The outcomes the step may give, each a type a link may take. */
    Class<?>[] value();
}

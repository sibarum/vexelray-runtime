package dev.vexelray.runtime.api;

/**
 * What a flow's trigger does to a run of that flow still in progress ({@code docs/plans/flows.md} §4).
 *
 * <p>Every flow states one. There is no default (FQ4, ruled 2026-12-18), because the wrong one is a bug that only shows
 * when a person is quick enough to trigger twice inside one run, and then hides itself on the way past.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public enum Retrigger {

    /** Drop the new trigger while a run is open: Save, Submit. */
    IGNORE,

    /**
     * Cancel the open run and start the new one: search as you type. The cancelled run's steps already committed stay
     * committed (FQ5); a late job reply to it is dropped by its run id.
     */
    RESTART,

    /** Start the new run when the open one ends, holding a bounded number of triggers meanwhile: a queue of commands. */
    QUEUE,

    /** Every trigger starts a run of its own, and runs do not affect each other: an action per row of a list. */
    MANY
}

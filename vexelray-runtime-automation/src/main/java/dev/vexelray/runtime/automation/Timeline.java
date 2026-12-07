// Copied from vexelray-gui 4e5555ae:vexelray-gui-automation/src/main/java/dev/vexelray/gui/automation/Timeline.java
// Departs: the package; what the GUI's verbs call from another package is public.
package dev.vexelray.runtime.automation;

/**
 * What {@code settle} asks besides the frame loop: whether a clock this module cannot see is still
 * moving things.
 *
 * <p><b>Why settle needs it.</b> A frame loop knows what has been published and not yet drawn; it does not know
 * that a fade is a third of the way through. With nothing owed, settle used to answer at once — and
 * {@code click} → {@code settle} → {@code shot} photographed a panel part-way through its transition and said
 * {@code ok}, three seconds before the transition finished (docs/reference/automation-cli.md §5, V3).
 *
 * <p><b>Why a seam and not the clock.</b> This module depends on {@code gui-core} alone, so a driver can be linked
 * into anything with a {@code Gui}; naming {@code KronoGui} here would put the timing framework on that path for
 * every host, including the ones with no clock. A host with one hands it over as
 * {@code krono::quiescentAtLastTick}.
 *
 * <p><b>Not only a clock: it is the host's whole declaration of "not quiet yet".</b> Whatever the host counts as
 * owed and wants a photograph to wait for belongs in {@link #quiet()} beside the clock, with its reasons in
 * {@link #whyBusy()}. {@code vexelray-framework}'s automation driver hands over the clock <i>and</i> what its shell
 * owes (a job not finished, a message for the logic lane not delivered), so a capture after a request waits for the
 * answer to land. This is the application-declared busy flag docs/plans/todo.md §0.2 asked for; it needed no second
 * seam. Work the host does not count here is invisible to settle, and the honest answer for an application that
 * never goes quiet is a {@code false} that stays false: settle then refuses by name, as it does a repeating cue,
 * rather than answer {@code ok} in the gap between two beats.
 *
 * <p><b>Called from the driver's thread</b>, which is neither the timeline nor the frame loop. So an
 * implementation must be safe from any thread, and an answer a frame old is fine — {@code KronoGui}'s
 * {@code quiescentAtLastTick} is exactly that, and says why the live question is not.
 */
@FunctionalInterface
public interface Timeline {

    /** No clock: settle is about the frame loop alone, which is what it was before this existed. */
    Timeline NONE = () -> true;

    /** Whether nothing is scheduled and nothing is animating. */
    boolean quiet();

    /**
     * Why it is not quiet, one line per reason — empty when it is, or when the clock cannot say.
     *
     * <p>What turns {@code settle}'s refusal from "something is running" into the thing that is. Without it a
     * never-quiet application is a mystery from the socket: the gallery timed out every settle for a whole run and
     * nobody could tell which chapter was asking for the clock. Same threading rule as {@link #quiet()}: safe from
     * any thread, and an answer a few frames old is fine.
     */
    default java.util.List<String> whyBusy() {
        return java.util.List.of();
    }

    /** A timeline that can say why it is busy: {@code Timeline.of(krono::quiescentAtLastTick, krono::whyBusyAtLastTick)}. */
    static Timeline of(java.util.function.BooleanSupplier quiet,
                       java.util.function.Supplier<java.util.List<String>> whyBusy) {
        java.util.Objects.requireNonNull(quiet, "quiet");
        java.util.Objects.requireNonNull(whyBusy, "whyBusy");
        return new Timeline() {
            @Override
            public boolean quiet() {
                return quiet.getAsBoolean();
            }

            @Override
            public java.util.List<String> whyBusy() {
                return whyBusy.get();
            }
        };
    }
}

package dev.vexelray.runtime.kron;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.flow.Flow;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import sibarum.atchung.Backpressure;
import sibarum.atchung.Topic;
import sibarum.kronometer.Shred;
import sibarum.kronometer.Time;
import sibarum.kronometer.anim.Motion;
import sibarum.kronometer.atchung.KronBridge;
import sibarum.probe.Cause;

/**
 * A flow's played step, on a timeline (flows plan F4): where {@code Flow.play(T.class, Type::m)} runs. The coordinator
 * asks, as for any step that answers. The timeline hears each ask at its next drain, builds the step's kronometer
 * {@link Motion} there, and plays it in a shred of its own. When {@link Motion#play()} returns, the motion has settled,
 * and the run goes on with the step's input, unchanged: a motion is something that takes time, not a value.
 *
 * <p>Nothing waits on the timeline for this: the coordinator holds the run, and the timeline only answers (chains
 * rule 2). The motion is built and played on the timeline, which in the GUI is ticked on the main thread, so a motion
 * may touch the view it was built from.
 *
 * <p>A run that no longer waits for its motion (a newer trigger restarted it, or its bound or the step's ran out) stops
 * it ({@link Flow#cut}): at the timeline's next drain the motion's shred is cancelled, and what it moved stays where it
 * was. A restarted run's own motion begins from there.
 *
 * <p>A motion that throws never settles, so its run waits for its bound ({@code within}) and ends there. The failure
 * is the timeline's to report, as any shred's.
 *
 * <p>What the generated wiring calls; an application never does.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Plays {

    /** How many cuts one drain may hold: every motion playing may be cut at once, however slowly they were asked. */
    private static final int CUTS = 4096;

    private Plays() {
    }

    /**
     * Each step of flow {@code flow} that {@code asked} carries, played on {@code timeline}: {@code motion} builds the
     * motion from the ask on the timeline, a shred plays it, and the run goes on with the ask's request when it
     * returns.
     *
     * @param capacity how many asks one drain may hold. More is a failure, loud, not an ask quietly dropped: each one
     *                 is a run waiting for its answer
     */
    public static void play(KronBridge timeline, String flow, Topic<Flow.Asked> asked,
            Function<? super Flow.Asked, ? extends Motion> motion, int capacity) {
        Objects.requireNonNull(timeline, "timeline");
        Objects.requireNonNull(flow, "flow");
        Objects.requireNonNull(asked, "asked");
        Objects.requireNonNull(motion, "motion");
        Playing playing = new Playing(timeline);
        // The asks first: one drain hears its topics in the order they were subscribed, so a motion asked and cut
        // between two drains is there to be cut.
        timeline.hear(asked, a -> {
            if (playing.cutBefore(a.run())) {
                return;
            }
            Motion m = Objects.requireNonNull(motion.apply(a), () -> "a played step of flow '" + flow
                    + "' gave no motion, and its run waits for one to settle");
            // The ask was delivered in the run's cause (flows-first P2), and a shred is a thread of its own that
            // begins in none: the motion's frames and its answer are the run's, so it plays in that cause.
            long cause = Cause.current();
            playing.shreds.put(a.run(), Time.spork(flow + "#" + a.run(), () -> Cause.within(cause, () -> {
                try {
                    m.play();
                } finally {
                    playing.shreds.remove(a.run());
                }
                Flow.answer(timeline.bus(), flow, a, a.request());
            })));
        }, capacity, Backpressure.FAIL);
        timeline.hear(Flow.cut(asked), c -> playing.cut(c.run()), CUTS, Backpressure.FAIL);
    }

    /** The motions of one step playing now, by the run each is for. Touched only on the timeline. */
    private static final class Playing {
        private final KronBridge timeline;
        final Map<Long, Shred> shreds = new HashMap<>();
        /**
         * Cuts heard for no motion playing, with the drain each was heard in. Most are for one that has just settled.
         * But an ask and its cut published while a drain is between their two mailboxes are heard cut first, and the
         * ask at the next drain, so a cut is kept that long.
         */
        private final Map<Long, Long> early = new HashMap<>();

        Playing(KronBridge timeline) {
            this.timeline = timeline;
        }

        void cut(long run) {
            Shred shred = shreds.remove(run);
            if (shred != null) {
                shred.cancel();
                return;
            }
            forget();
            early.put(run, timeline.drains());
        }

        boolean cutBefore(long run) {
            forget();
            return early.remove(run) != null;
        }

        private void forget() {
            early.values().removeIf(heard -> heard < timeline.drains() - 1);
        }
    }
}

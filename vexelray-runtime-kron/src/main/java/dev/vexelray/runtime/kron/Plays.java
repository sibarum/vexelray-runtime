package dev.vexelray.runtime.kron;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.flow.Flow;
import java.util.Objects;
import java.util.function.Function;
import sibarum.atchung.Backpressure;
import sibarum.atchung.Topic;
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
 * <p>A motion that throws never settles, so its run waits for its bound ({@code within}) and ends there. The failure
 * is the timeline's to report, as any shred's.
 *
 * <p>What the generated wiring calls; an application never does.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Plays {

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
        timeline.hear(asked, a -> {
            Motion m = Objects.requireNonNull(motion.apply(a), () -> "a played step of flow '" + flow
                    + "' gave no motion, and its run waits for one to settle");
            // The ask was delivered in the run's cause (flows-first P2), and a shred is a thread of its own that
            // begins in none: the motion's frames and its answer are the run's, so it plays in that cause.
            long cause = Cause.current();
            Time.spork(flow + "#" + a.run(), () -> Cause.within(cause, () -> {
                m.play();
                Flow.answer(timeline.bus(), flow, a, a.request());
            }));
        }, capacity, Backpressure.FAIL);
    }
}

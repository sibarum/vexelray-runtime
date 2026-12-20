package dev.vexelray.runtime.kron;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static sibarum.kronometer.Dur.ms;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;
import sibarum.atchung.Topic;
import sibarum.kronometer.Cell;
import sibarum.kronometer.Kron;
import sibarum.kronometer.Moment;
import sibarum.kronometer.Rate;
import sibarum.kronometer.Time;
import sibarum.kronometer.atchung.KronBridge;

/**
 * A bound state read on a timeline (bindings plan B3), under {@link Kron#virtual()}, with no sleeps: the owner's publish
 * reaches the cell at the next drain, and a view's animation eases towards it a frame at a time.
 */
final class TimedTest {

    /** A bound state, as {@code @Bindable} declares one: a state topic and an initial value. */
    record Lift(double value) {
        static final Topic<Lift> TOPIC = Topic.state("Lift", Lift.class);
        static final Lift INITIAL = new Lift(0);
    }

    @Test
    void aPublishedStateReachesTheTimelineAtTheNextDrainAndAViewEasesTowardsIt() {
        Atchung bus = Atchung.create();
        List<String> shown = new ArrayList<>();
        try (Kron kron = Kron.virtual(); KronBridge timeline = new KronBridge(kron, bus)) {
            Timed<Lift> lift = Timed.of(timeline, Lift.TOPIC, Lift.INITIAL);
            Rate frames = kron.fixed("frames", ms(10));
            timeline.drainOn(frames);
            // The view: each frame, half the way from what it shows to the bound value.
            Cell<Double> elevation = kron.cell("elevation", 0.0);
            kron.effect(frames, () -> {
                double to = lift.cell().get().value();
                elevation.set(elevation.get() + (to - elevation.get()) / 2);
                shown.add(Time.now() + "=" + elevation.get());
            });

            // What the owner's flush does: publish the new value on the state's topic, before the clock moves.
            bus.publish(Lift.TOPIC, new Lift(8));
            // And a later publish, scripted at its moment, as a virtual run requires.
            timeline.inject(Moment.ORIGIN.plus(ms(35)), Lift.TOPIC, new Lift(0));
            kron.runUntil(Moment.ORIGIN.plus(ms(60)));
        }
        assertEquals(List.of("@10ms=4.0", "@20ms=6.0", "@30ms=7.0", "@40ms=3.5", "@50ms=1.75", "@60ms=0.875"), shown);
    }

    @Test
    void itHoldsTheInitialValueUntilTheOwnerPublishes() {
        Atchung bus = Atchung.create();
        try (Kron kron = Kron.virtual(); KronBridge timeline = new KronBridge(kron, bus)) {
            Timed<Lift> lift = Timed.of(timeline, Lift.TOPIC, Lift.INITIAL);
            timeline.drainOn(kron.fixed("frames", ms(10)));
            kron.runUntil(Moment.ORIGIN.plus(ms(30)));
            assertEquals(Lift.INITIAL, lift.cell().get());
            assertTrue(lift.toString().contains("Lift"), lift.toString());
        }
    }

    @Test
    void anEdgeTopicIsNoBoundState() {
        Atchung bus = Atchung.create();
        try (Kron kron = Kron.virtual(); KronBridge timeline = new KronBridge(kron, bus)) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> Timed.of(timeline, Topic.edge("Tapped", String.class), ""));
            assertTrue(e.getMessage().contains("edge topic"), e.getMessage());
        }
    }
}

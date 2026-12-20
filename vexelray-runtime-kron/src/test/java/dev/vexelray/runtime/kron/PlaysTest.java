package dev.vexelray.runtime.kron;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static sibarum.kronometer.Dur.ms;

import dev.vexelray.runtime.api.Retrigger;
import dev.vexelray.runtime.flow.Flow;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;
import sibarum.atchung.HandClock;
import sibarum.atchung.Tick;
import sibarum.atchung.Topic;
import sibarum.kronometer.Kron;
import sibarum.kronometer.Moment;
import sibarum.kronometer.Time;
import sibarum.kronometer.anim.Ease;
import sibarum.kronometer.anim.Tween;
import sibarum.kronometer.atchung.KronBridge;
import sibarum.probe.Cause;

/**
 * A flow waits on a fade (flows plan F4's done-when), under {@link Kron#virtual()}, with no sleeps. The coordinator is
 * the real one, on a tick as a logic lane would run it. The fade is a kronometer {@code Tween} played on the timeline
 * by {@link Plays}, and the run goes on only once it has settled.
 */
final class PlaysTest {

    record Pressed(String text) {
        static final Topic<Pressed> TOPIC = Topic.edge(Pressed.class);
    }

    /** The coordinator's lane: a tick on a hand clock, run to quiet between steps of the timeline. */
    final Atchung bus = Atchung.create();
    final Tick tick = bus.tick(null).alarm(new HandClock(bus)).whenOverdue(Tick.Overdue.FAIL);
    final List<String> faded = new ArrayList<>();
    /** Each frame of each motion: what it fades, and the cause its frame was drawn in. */
    final List<String> frames = new ArrayList<>();
    final List<Object> ended = new ArrayList<>();

    void settle() {
        tick.run(System.nanoTime() + 60_000_000_000L);
    }

    void until(Kron kron, long millis) {
        kron.runUntil(Moment.ORIGIN.plus(ms(millis)));
        settle();
    }

    Flow fading(KronBridge timeline, Retrigger retrigger) {
        Topic<Flow.Asked> fade = Flow.asked("fading", "fade");
        // What the generated wiring writes for play(T.class, Type::fade): the motion built from the ask, on the timeline.
        Plays.play(timeline, "fading", fade, asked -> () -> Tween.run(ms(40), ms(10), Ease.LINEAR,
                alpha -> {
                    faded.add(Time.now() + " " + ((Pressed) asked.request()).text() + "=" + alpha);
                    frames.add(((Pressed) asked.request()).text() + " " + Cause.format(Cause.current()));
                }), 16);
        Flow flow = Flow.on("fading", Pressed.TOPIC)
                .then(Pressed.class, Flow.ask(fade))
                .then(Pressed.class, Flow.decide(p -> "faded " + p.text()))
                .retrigger(retrigger)
                .build(tick.inbox("flow"), bus);
        bus.subscribe(flow.ended(), e -> ended.add(e.outcome()));
        return flow;
    }

    @Test
    void aFlowWaitsOnAFadeAndGoesOnWithItsInputWhenItSettles() {
        try (Kron kron = Kron.virtual(); KronBridge timeline = new KronBridge(kron, bus)) {
            timeline.drainOn(kron.fixed("frames", ms(10)));
            Flow flow = fading(timeline, Retrigger.IGNORE);

            bus.publish(Pressed.TOPIC, new Pressed("save"));
            settle();                                       // the coordinator asks the timeline
            until(kron, 45);                                // heard at the 10ms drain, fading since
            assertEquals(1, flow.open(), "the run is held while the fade plays: " + faded);
            assertEquals(List.of(), ended);

            until(kron, 60);
            assertEquals(List.of("faded save"), ended, "it went on with what it played, once settled: " + faded);
            assertEquals(0, flow.open());
        }
        assertEquals(List.of("@20ms save=0.25", "@30ms save=0.5", "@40ms save=0.75", "@50ms save=1.0"), faded);
    }

    @Test
    void twoRunsPlayTheirMotionsSideBySideEachInAShredOfItsOwn() {
        try (Kron kron = Kron.virtual(); KronBridge timeline = new KronBridge(kron, bus)) {
            timeline.drainOn(kron.fixed("frames", ms(10)));
            Flow flow = fading(timeline, Retrigger.MANY);

            bus.publish(Pressed.TOPIC, new Pressed("a"));
            settle();
            until(kron, 25);
            bus.publish(Pressed.TOPIC, new Pressed("b"));    // heard at the 30ms drain, while a still fades
            settle();
            until(kron, 55);
            assertEquals(List.of("faded a"), ended, faded.toString());
            assertEquals(1, flow.open());

            until(kron, 80);
            assertEquals(List.of("faded a", "faded b"), ended, faded.toString());
        }
        assertTrue(faded.containsAll(List.of("@40ms a=0.75", "@40ms b=0.25", "@50ms a=1.0", "@70ms b=1.0")),
                faded.toString());
    }

    @Test
    void eachMotionPlaysInItsRunsCause() {
        try (Kron kron = Kron.virtual(); KronBridge timeline = new KronBridge(kron, bus)) {
            timeline.drainOn(kron.fixed("frames", ms(10)));
            fading(timeline, Retrigger.MANY);

            bus.publish(Pressed.TOPIC, new Pressed("a"));
            settle();
            until(kron, 25);
            bus.publish(Pressed.TOPIC, new Pressed("b"));
            settle();
            until(kron, 80);
        }
        // Flows-first P2: a shred begins in no cause, so without the run's its frames would be nobody's.
        List<String> a = frames.stream().filter(f -> f.startsWith("a ")).map(f -> f.substring(2)).distinct().toList();
        List<String> b = frames.stream().filter(f -> f.startsWith("b ")).map(f -> f.substring(2)).distinct().toList();
        assertEquals(1, a.size(), "every frame of a's fade in one cause: " + frames);
        assertEquals(1, b.size(), "and b's in one: " + frames);
        assertTrue(a.get(0).contains(".r") && b.get(0).contains(".r") && !a.equals(b),
                "each its own run's: " + frames);
    }
}

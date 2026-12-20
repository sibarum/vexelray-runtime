package dev.vexelray.runtime.kron;

import dev.vexelray.runtime.api.Stability;
import java.util.Objects;
import sibarum.atchung.Topic;
import sibarum.kronometer.Cell;
import sibarum.kronometer.atchung.KronBridge;

/**
 * A bound state, read on a timeline (bindings plan §5, B3): what a {@code @View} takes to animate a value some part
 * owns. Where a {@code Live<T>} is read on its part's thread, a {@code Timed<T>} is a kronometer {@link Cell}, fed by the
 * state's topic through the profile's {@link KronBridge}. The value enters the timeline at the drain of a definite
 * frame, with the baton held, and the timeline's own graph takes it from there:
 *
 * <pre>{@code
 * @View
 * final class CardView {
 *     CardView(Timed<Elevation> lift, Kron kron, Card card) {
 *         Signal<Double> shown = kron.computed(() -> 2 + 6 * lift.cell().get().value());
 *         kron.effect(frames, () -> card.elevation(dp(shown.get())));
 *     }
 * }
 * }</pre>
 *
 * <p>It is not a {@code Live<T>}. A cell belongs to the timeline, and reading it anywhere else would be a race, so
 * there is no {@code get()} here: read {@code cell()} on the timeline. Bindings say nothing about time, and
 * kronometer says nothing about which part owns what.
 *
 * <p>Only a profile whose host has a timeline hands one out, as its {@code KronBridge} root (the GUI's; BQ10). The
 * wiring builds it, so an application never calls {@link #of}.
 *
 * <p>Like a {@code Live<T>}, it holds the state's {@code INITIAL} until the owner next publishes: the bus keeps no
 * last value to hand a reader that subscribed late.
 *
 * @param <T> the bound state
 */
@Stability(Stability.Level.EXPERIMENTAL)
public interface Timed<T> {

    /** The state as the timeline sees it. Read it on the timeline: in a computed signal, an effect or a shred. */
    Cell<T> cell();

    /**
     * The state {@code topic} carries, as a cell on {@code timeline}'s clock, holding {@code initial} until the first
     * drain that delivers a publish. What the generated wiring calls.
     *
     * @throws IllegalArgumentException when {@code topic} is an edge topic: a binding is on state
     */
    static <T> Timed<T> of(KronBridge timeline, Topic<T> topic, T initial) {
        Objects.requireNonNull(timeline, "timeline");
        Objects.requireNonNull(topic, "topic");
        if (topic.kind() != Topic.Kind.STATE) {
            throw new IllegalArgumentException(topic.name() + " is an edge topic, and a binding is on state: an edge"
                    + " says what happened, which a view hears with @Subscribe");
        }
        Cell<T> cell = timeline.cell(topic, initial);
        return new Timed<>() {
            @Override
            public Cell<T> cell() {
                return cell;
            }

            @Override
            public String toString() {
                return "Timed<" + topic.name() + ">";
            }
        };
    }
}

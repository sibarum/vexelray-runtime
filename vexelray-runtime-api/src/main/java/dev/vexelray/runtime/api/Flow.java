package dev.vexelray.runtime.api;

import java.time.Duration;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * The words a {@link Flows} method writes a flow in ({@code docs/plans/flows.md} §1, F2). The processor reads them;
 * nothing here runs a flow, and every method only gives back a builder, so a call made by hand does nothing.
 *
 * <p>A flow is a trigger, then links in order. {@link #then} starts a link: when the outcome before it is of the type
 * it names, its step runs. {@link #or} adds an alternative to that link, tried in order, as a {@code catch} is. An
 * outcome no alternative takes ends the run with it. Each step names what it touches, and that places it:
 *
 * <ul>
 *   <li>{@link #decide}: a static method of what came before, touching nothing, run on the flow's coordinator;</li>
 *   <li>{@link #mutate}: a static method of a state and what came before, giving the state after, run where the state
 *       is owned ({@link Owned}); the next link takes the new state;</li>
 *   <li>{@link #check}: a static method of a state and what came before, giving an outcome, run where the state is
 *       owned, writing nothing;</li>
 *   <li>{@link #work}: a {@link Job}, run on its lane with what came before as its request; the next link takes its
 *       reply.</li>
 *   <li>{@link #tell}: a static method of a value the profile's view takes and what came before, run where the profile
 *       drives views, the run ending there;</li>
 *   <li>{@link #play}: a static method of the same, giving a kronometer {@code Motion}, played on the profile's
 *       timeline; the next link takes what came before, once the motion has settled.</li>
 * </ul>
 *
 * <p>Every flow says what a second trigger does to a run still open ({@link #retrigger} or {@link #queue}): there is
 * no default (FQ4).
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Flow {

    private static final Flow READ = new Flow();

    private Flow() {
    }

    /** A flow whose runs start on each {@code trigger}, an edge with its own topic. */
    public static Flow on(Class<?> trigger) {
        return READ;
    }

    /**
     * A flow whose runs start on the {@code trigger}s for one address only (flows plan F3): a press of one button among
     * every press. {@code address} is the full address the trigger carries, as the profile defines it (the GUI's
     * {@code "<tree>.<widget>"}), a string literal or a {@code static final String} constant; a trigger type the
     * profile gives no address is a compile error.
     */
    public static Flow on(Class<?> trigger, String address) {
        return READ;
    }

    /** A new link: when the outcome before is an {@code on}, run {@code step} with it. */
    public <X> Flow then(Class<X> on, Step<? super X> step) {
        return this;
    }

    /** An alternative in the last link: when the outcome is an {@code on} instead, run {@code step}. */
    public <X> Flow or(Class<X> on, Step<? super X> step) {
        return this;
    }

    /**
     * Bound the last link: how long its step may hold the run. Written {@code Duration.ofMillis(n)}, {@code ofSeconds}
     * or {@code ofMinutes}, with a whole number.
     */
    public Flow within(Duration bound) {
        return this;
    }

    /** Bound the whole run: when it runs out, the run is cut. */
    public Flow runWithin(Duration bound) {
        return this;
    }

    /** What a trigger does to a run still open. */
    public Flow retrigger(Retrigger policy) {
        return this;
    }

    /** {@link Retrigger#QUEUE}, holding at most {@code atMost} triggers. */
    public Flow queue(int atMost) {
        return this;
    }

    /** What a run may end with, besides atchung's failures: an outcome no link takes must be one of these. */
    public Flow ends(Class<?>... outcomes) {
        return this;
    }

    /** A step that only decides, on the flow's own coordinator: a static method, never a lambda. */
    public static <X> Step<X> decide(Function<? super X, ?> decide) {
        return Step.read();
    }

    /** A step that writes {@code state} where it is owned, giving the state after: a static method. */
    public static <S, X> Step<X> mutate(Class<S> state, BiFunction<S, ? super X, S> mutate) {
        return Step.read();
    }

    /** A step that reads {@code state} where it is owned and decides: a static method. */
    public static <S, X> Step<X> check(Class<S> state, BiFunction<S, ? super X, ?> check) {
        return Step.read();
    }

    /**
     * A step told on {@code on}, where the profile drives it (flows plan F3): a static method of an {@code on} and what
     * came before, giving nothing, run on the profile's told place (the GUI's: the widget tick). {@code on} is a
     * {@link View}, or a value one takes. Nothing waits for it, so it ends the run.
     */
    public static <T, X> Step<X> tell(Class<T> on, BiConsumer<T, ? super X> tell) {
        return Step.read();
    }

    /**
     * A step played on the profile's timeline (flows plan F4): a static method of an {@code on} and what came before,
     * giving the {@code sibarum.kronometer.anim.Motion} to play. It is built and played on the timeline (the GUI's is
     * ticked on its main thread, so it may touch the view). {@code on} is a {@link View}, or a value one takes, as for
     * {@link #tell}. The run waits for the motion to settle, and the next link takes what came before, unchanged.
     */
    public static <T, X> Step<X> play(Class<T> on, BiFunction<T, ? super X, ?> motion) {
        return Step.read();
    }

    /** The {@link Job} {@code job}, run on what came before; the next link takes its reply. */
    public static Step<Object> work(Class<?> job) {
        return Step.read();
    }

    /**
     * A step of a flow, taking an {@code X}: made by {@link #decide}, {@link #mutate}, {@link #check}, {@link #work}
     * {@link #tell} or {@link #play}.
     */
    public static final class Step<X> {

        private static final Step<Object> READ = new Step<>();

        private Step() {
        }

        @SuppressWarnings("unchecked")
        static <X> Step<X> read() {
            return (Step<X>) READ;
        }
    }
}

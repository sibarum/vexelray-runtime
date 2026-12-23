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
 *   <li>{@link #step}: a ledger's step, {@code (state, what came before, out) -> state}, run on the ledger's owner;
 *       the next link takes what it gives through {@code out};</li>
 *   <li>{@link #work}: a {@link Job}, run on its lane with what came before as its request; the next link takes its
 *       reply.</li>
 *   <li>{@link #tell}: a static method of a value the profile's view takes and what came before, run where the profile
 *       drives views; nothing waits for it, and a told link of its own passes on what it took;</li>
 *   <li>{@link #read}: the same, giving what the view knows that the run needs, run in the view's tick and answered at
 *       once; the next link takes what it gives;</li>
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
     * profile gives no address is a compile error. An address ending in {@code ".*"} names a family (flows-first P1):
     * {@code "tape.explore.*"} is every address under {@code "tape.explore."}, one button per row, each named at run
     * time; {@link #keyedByAddress} keys the runs by which one.
     */
    public static Flow on(Class<?> trigger, String address) {
        return READ;
    }

    /**
     * Another trigger that starts the same flow, named right after {@link #on}. The first link takes each trigger with a
     * step of its own, and the rest is written once:
     *
     * <pre>{@code
     * Flow.on(Tabs.Chosen.class, "main.documents").orOn(Intent.class)
     *     .then(Tabs.Chosen.class, Flow.read(View.class, EditorFlows::chosen))
     *     .or(Intent.class, Flow.read(View.class, EditorFlows::asks))
     *     .then(Close.class, ...)
     * }</pre>
     *
     * <p>They are one flow: the {@link #retrigger} policy compares its runs whichever trigger started each, so under
     * {@code RESTART} either cuts the other's. Triggers whose runs should not meet are two flows.
     */
    public Flow orOn(Class<?> trigger) {
        return this;
    }

    /** As {@link #orOn(Class)}, for one address or a family of them, as {@link #on(Class, String)} names them. */
    public Flow orOn(Class<?> trigger, String address) {
        return this;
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

    // ------------------------------------------------------------------------------- waits (flows-first P1)

    /**
     * A new link that waits for the first of {@code branches} to arrive, and goes on with it; the next link takes
     * what it arrived as. A dialog's confirm-or-cancel:
     *
     * <pre>{@code
     * .any(Flow.heard(Button.Pressed.class, "dialog.ok", Confirmed::new),
     *      Flow.heard(Button.Pressed.class, "dialog.cancel", Declined::new))
     * .within(Duration.ofMinutes(5))
     * .then(Confirmed.class, Flow.mutate(Doc.class, Docs::delete))
     * .or(Declined.class, ...)
     * }</pre>
     *
     * <p>Bounded as every wait is: by its {@link #within}, else the run's {@link #runWithin}, unless said to wait
     * {@link #forever}; a wait with none of these is a compile error. When the bound runs out, it goes on with
     * atchung's {@code TimedOut}.
     */
    public Flow any(Heard<?>... branches) {
        return this;
    }

    /**
     * A new link that waits for none of {@code branches} to arrive before its window closes, which {@link #within}
     * or {@link #before} says. It goes on with atchung's {@code Quiet}, or the message that closed it; one of
     * {@code branches} arriving first breaks it, and the run ends with atchung's {@code Broken} unless a link takes it.
     */
    public Flow none(Heard<?>... branches) {
        return this;
    }

    /**
     * A new link that hears a stream until an end (flows-first P3): each message {@code stream} hears runs {@code each},
     * and the link stays open until the first of {@link #until}'s arrives; the run goes on with that. A drag the
     * application follows is one run:
     *
     * <pre>{@code
     * Flow.on(Slider.Changed.class, "mixer.volume")
     *     .during(Flow.heardAtTrigger(Slider.Changed.class), Flow.tell(Meter.class, Meters::show))
     *     .until(Flow.heardAtTrigger(Slider.Committed.class))
     *     .within(Duration.ofMinutes(1))
     *     .then(Slider.Committed.class, Flow.mutate(Mix.class, Mixes::commit))
     * }</pre>
     *
     * <p>What the link is entered with is the stream's first item when the stream hears it, so the move that started
     * the run is told too. {@code each} is told on a view ({@link #tell}) or a mutation ({@link #mutate}): it answers
     * nothing the run waits on, so a move never waits on a round trip, and the state a mutation gives goes nowhere;
     * anything else is a compile error. A move that would start the flow while its run follows the same address is that
     * run's, not a new trigger. Bounded as every wait is, the whole of it.
     */
    public <X> Flow during(Heard<X> stream, Step<? super X> each) {
        return this;
    }

    /** What ends the {@link #during} just before it: the first to arrive closes it, and the run goes on with it. */
    public Flow until(Heard<?>... ends) {
        return this;
    }

    /** Close the last link's window, a {@link #none}, with the first {@code message} rather than a time. */
    public Flow before(Class<?> message) {
        return this;
    }

    /** A new link that waits for both branches, then goes on with {@code as}, a record's constructor, of them. */
    public <X, Y> Flow all(Heard<X> x, Heard<Y> y, BiFunction<? super X, ? super Y, ?> as) {
        return this;
    }

    /** A new link that waits for all three branches, then goes on with {@code as}, a record's constructor, of them. */
    public <X, Y, Z> Flow all(Heard<X> x, Heard<Y> y, Heard<Z> z, Join3<? super X, ? super Y, ? super Z> as) {
        return this;
    }

    /** Let the last link wait forever: no bound at all. Visible as a choice, which is the point. */
    public Flow forever() {
        return this;
    }

    /**
     * Apply the {@link #retrigger} policy to each address of the trigger's family apart (flows-first P1): for a flow
     * that starts on {@code "<tree>.<stem>.*"}, one button per row, {@code IGNORE} drops a second press of one row's
     * button while that row's run is open and leaves every other row free, {@code RESTART} cuts only that row's run,
     * and {@code queue(n)} holds {@code n} for each row. The key is the address the trigger carries, never one the
     * application writes into its messages. Keying a flow on one address, or a {@code MANY} one, is a compile error.
     */
    public Flow keyedByAddress() {
        return this;
    }

    /** A message a wait waits for: every {@code message} on its edge, arriving as itself. */
    public static <X> Heard<X> heard(Class<X> message) {
        return Heard.read();
    }

    /**
     * A {@code message} at one {@code address}, or under a family of them ({@code "<tree>.<stem>.*"}), as the profile
     * names addresses; a string literal or a {@code static final String}. It arrives as itself.
     */
    public static <X> Heard<X> heard(Class<X> message, String address) {
        return Heard.read();
    }

    /**
     * A {@code message} at the address the run's trigger carried (flows-first P3): in a flow that starts on a family,
     * {@code "<tree>.<stem>.*"}, the one row's widget its run began on, never written out. A flow that starts on no
     * address has no such address, and is a compile error.
     */
    public static <X> Heard<X> heardAtTrigger(Class<X> message) {
        return Heard.read();
    }

    /**
     * A {@code message} at {@code address}, arriving as {@code as} of it: a record's constructor reference, so two
     * branches of one type (two presses) arrive as two types the next link tells apart.
     */
    public static <X, Y> Heard<Y> heard(Class<X> message, String address, Function<? super X, ? extends Y> as) {
        return Heard.read();
    }

    /** Every {@code message} on its edge, arriving as {@code as} of it, a record's constructor reference. */
    public static <X, Y> Heard<Y> heard(Class<X> message, Function<? super X, ? extends Y> as) {
        return Heard.read();
    }

    /** What a wait waits for, arriving as an {@code X}: made by {@link #heard}. */
    public static final class Heard<X> {

        private static final Heard<Object> READ = new Heard<>();

        private Heard() {
        }

        @SuppressWarnings("unchecked")
        static <X> Heard<X> read() {
            return (Heard<X>) READ;
        }
    }

    /** A record's constructor of three arrivals, for {@link #all(Heard, Heard, Heard, Join3)}. */
    @FunctionalInterface
    public interface Join3<X, Y, Z> {
        Object join(X x, Y y, Z z);
    }

    /** A step that only decides, on the flow's own coordinator: a static method, never a lambda. */
    public static <X> Step<X> decide(Function<? super X, ?> decide) {
        return Step.read();
    }

    /** A step that writes {@code state} where it is owned, giving the state after: a static method. */
    public static <S, X> Step<X> mutate(Class<S> state, BiFunction<S, ? super X, S> mutate) {
        return Step.read();
    }

    /**
     * A step of the ledger of {@code state}, run where the ledger is (flows plan F6): a static method of the shape a
     * ledger's step has, {@code (state, what came before, out) -> state after}, with atchung's {@code Out} as
     * {@code out}. It runs on the ledger's owner, one step at a time with the owner's own, and the next link takes what
     * it gives through {@code out.result(...)}. It may hold the run ({@code out.hold()}, {@code out.holdForPerson()})
     * for a later step of the owner's to resume. The ledger is a component's that takes an atchung
     * {@code Ledger.Builder<S>}: the wiring declares the flows' steps on it before handing it over, and the component
     * declares its own and builds it.
     *
     * <p>The step's signature does not show what it gives. Say it on the step, with {@link Gives}, and the next link is
     * checked against it; without that, the next link may take anything.
     */
    public static <S, X, O> Step<X> step(Class<S> state, LedgerStep<S, X, O> step) {
        return Step.read();
    }

    /**
     * A ledger's step, for {@link #step}: {@code O} is atchung's {@code Out}, which this module does not name.
     */
    @FunctionalInterface
    public interface LedgerStep<S, X, O> {
        S run(S state, X in, O out);
    }

    /** A step that reads {@code state} where it is owned and decides: a static method. */
    public static <S, X> Step<X> check(Class<S> state, BiFunction<S, ? super X, ?> check) {
        return Step.read();
    }

    /**
     * A step told on {@code on}, where the profile drives it (flows plan F3): a static method of an {@code on} and what
     * came before, giving nothing, run on the profile's told place (the GUI's: the widget tick). {@code on} is a
     * {@link View}, or a value one takes. Nothing waits for it. As a link of its own, the next link, if there is
     * one, takes what came before, unchanged, so a run can show that it is working and then work; as an alternative
     * ({@code .or(Invalid.class, tell(...))}) or the last link, it ends the run.
     */
    public static <T, X> Step<X> tell(Class<T> on, BiConsumer<T, ? super X> tell) {
        return Step.read();
    }

    /**
     * A step read on {@code on}, where the profile drives it (flows-first FFQ5): a static method of an {@code on} and
     * what came before, giving what the view knows that the run needs (a buffer's text, which tab is at an index). It
     * runs in the view's tick, as a told step does, and answers at once, so the view never waits; the next link takes
     * what it gives, and a {@code null} ends the run. {@code on} is a {@link View}, or a value one takes. A read only
     * reads: what the view shows is changed by a told step.
     */
    public static <T, X> Step<X> read(Class<T> on, BiFunction<T, ? super X, ?> read) {
        return Step.read();
    }

    /**
     * A step played on the profile's timeline (flows plan F4): a static method of an {@code on} and what came before,
     * giving the {@code sibarum.kronometer.anim.Motion} to play. It is built and played on the timeline (the GUI's is
     * ticked on its main thread, so it may touch the view). {@code on} is a {@link View}, or a value one takes, as for
     * {@link #tell}. The run waits for the motion to settle, and the next link takes what came before, unchanged.
     * A run that is cut, by a newer trigger or its bound, or whose step runs out of time, stops its motion where it is, so
     * a motion that must end somewhere says so in its flow's {@code onCancel}, or in the motion that follows it.
     */
    public static <T, X> Step<X> play(Class<T> on, BiFunction<T, ? super X, ?> motion) {
        return Step.read();
    }

    /** The {@link Job} {@code job}, run on what came before; the next link takes its reply. */
    public static Step<Object> work(Class<?> job) {
        return Step.read();
    }

    /**
     * A step of a flow, taking an {@code X}: made by {@link #decide}, {@link #mutate}, {@link #check}, {@link #step},
     * {@link #work}, {@link #tell}, {@link #read} or {@link #play}.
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

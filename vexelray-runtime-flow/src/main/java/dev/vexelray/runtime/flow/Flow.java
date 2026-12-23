package dev.vexelray.runtime.flow;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

import dev.vexelray.runtime.api.Retrigger;
import dev.vexelray.runtime.api.Stability;
import sibarum.atchung.Atchung;
import sibarum.atchung.Branch;
import sibarum.atchung.Chain;
import sibarum.atchung.Inbox;
import sibarum.atchung.Ledger;
import sibarum.atchung.Out;
import sibarum.atchung.Step;
import sibarum.atchung.TimedOut;
import sibarum.atchung.Topic;
import sibarum.probe.Cause;
import sibarum.probe.Lane;
import sibarum.probe.Probe;

/**
 * An interaction written in one place: a trigger, then steps in order, each run where what it touches lives
 * ({@code docs/plans/flows.md}).
 *
 * <pre>{@code
 * Flow save = Flow.on("save", Pressed.TOPIC)
 *         .then(Pressed.class, Flow.decide(Saving::validate))        // the flow's own lane: Valid | Invalid
 *         .then(Valid.class,   Flow.mutate(docs, Docs.MARK_SAVING))  // where Doc is owned
 *         .or(Invalid.class,   Flow.decide(Saving::refuse))
 *         .then(Valid.class,   Flow.work(WriteFile::run))            // the job lane: Written | WriteFailed
 *         .within(Duration.ofSeconds(5))
 *         .then(Written.class, Flow.mutate(docs, Docs.MARK_SAVED))
 *         .retrigger(Retrigger.IGNORE)
 *         .build(coordinator, bus, jobLane);
 * }</pre>
 *
 * <h2>What this is, and what it is not yet</h2>
 *
 * <p>F0 of the plan: the coordinator a wiring builds a flow with, written by hand. A flow is an atchung {@link Chain}
 * (FQ2), and everything a chain promises holds: a step's outcome picks the next link by its type, a step is atomic on
 * its own ledger, every wait is bounded, failure is an outcome. What a flow adds:
 *
 * <ul>
 *   <li><b>Places.</b> {@link #decide} runs on the flow's own coordinator; {@link #mutate} runs on the ledger that owns
 *       the state; {@link #work} runs on the job lane, and the run goes on with what it returns. A step never names a
 *       thread.</li>
 *   <li><b>The plumbing.</b> A job's request and reply topics, its subscription, and the hold that waits for the reply
 *       are made here, private to the flow. F2 has the processor write them instead.</li>
 *   <li><b>Runs of one flow.</b> Every flow states its {@link Retrigger}, and a {@link Builder#runWithin bound on the whole
 *       run}. A run that is cut, by a newer trigger or its bound, ends with {@link Cancelled}; the steps it already
 *       committed stay committed (FQ5), and a flow may take the {@code Cancelled} in one {@link Builder#onCancel} link.</li>
 *   <li><b>Its end, said.</b> Every run ends by publishing {@link Ended} on {@link #ended()}, whatever it ended with.</li>
 * </ul>
 *
 * <p>Waits are atchung's, as links of their own ({@link Builder#any}, {@link Builder#all}, {@link Builder#none}): a
 * dialog's confirm-or-cancel is a flow that waits for the first of two presses, each told apart by its address with a
 * filtered branch. A flow may be {@link Builder#keyed keyed}, so its retrigger policy compares only the runs of one key:
 * a list's rows, one run per row (vexelray-framework's {@code docs/plans/flows-first.md}, P1).
 *
 * <h2>How a run is laid out</h2>
 *
 * <p>Each run is two chains on the coordinator's ledger. The <b>outer</b> one starts the run, waits for the first of
 * the <b>inner</b> one (the author's steps, as a child run) or a cancel, then ends it: it counts the run closed, starts
 * a queued trigger, and says how it ended. The trigger itself is heard by a ledger step outside any run, which applies
 * the retrigger policy, so the cancel it sends belongs to no run and every open run's wait hears it; the cancel names
 * the trigger's key, and only the run started for that key takes it. A run started in the same delivery opens its wait
 * two rounds later, and a wait hears only what arrives after it is entered, so a restart's cancel never reaches the
 * run it makes room for.
 *
 * <p><b>A run is a cause</b> (flows-first P2): the outer chain's runs are atchung causes of their own
 * ({@code Chain.Builder.runsAreCauses}), one source per flow, {@code "chain <name>"}. Every step works in its run's
 * cause, whatever delivered it (the trigger, a job's reply, a press a wait took), so the job it asks, the state it
 * commits and the bindings and views that state reaches all carry the run. The probe's {@code begins} row, written in
 * the trigger's cause, names the run's, and so does a {@code heard} row for each message from outside a wait takes. A
 * queued trigger's run begins in the cause the trigger was heard in.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Flow {

    /** How many triggers {@link Retrigger#QUEUE} holds by default while a run is open. */
    public static final int DEFAULT_QUEUE = 16;

    /** How many messages each of the coordinator's topics may hold. */
    private static final int CAPACITY = 64;

    /**
     * As {@link #CAPACITY}, for a keyed flow. Its coordinator queues a step for each run that moves in a round, and a
     * keyed flow has a run per key: typing into a hundred documents in one frame moves a hundred. So its depth is how
     * many keys the application has live (its open documents), which no flow can know, not how fast it drains. A
     * mailbox's capacity is a count, not storage, so this costs nothing until it is used; it still faults a runaway.
     */
    private static final int KEYED_CAPACITY = 4096;

    private final String name;
    /** Set once, by the builder, after the steps that act for this flow are declared on it. */
    private Ledger<Book> ledger;
    private final Topic<Ended> ended;
    private Chain<Book, Object, Object> outer;

    private Flow(String name, Topic<Ended> ended) {
        this.name = name;
        this.ended = ended;
    }

    /** Begin a flow named {@code name}, whose runs start on every message on {@code trigger}. */
    public static <E> Builder<E> on(String name, Topic<E> trigger) {
        return new Builder<>(Objects.requireNonNull(name, "name"), Objects.requireNonNull(trigger, "trigger"));
    }

    // ------------------------------------------------------------------------------------------- places

    /**
     * A step that only decides: {@code decide} takes the outcome before it and gives the next one, touching nothing.
     * It runs on the flow's own coordinator. A {@code null} ends the run, with a {@link sibarum.atchung.Stopped}.
     */
    public static <E> Place<E> decide(Function<? super E, ?> decide) {
        return new Decide<>(null, Objects.requireNonNull(decide, "decide"));
    }

    /**
     * As {@link #decide(Function)}, its step named {@code step} on the probe's rows, where a decision has no topic of its
     * own to be known by. That is how a generated wiring declares one: by its method.
     */
    public static <E> Place<E> decide(String step, Function<? super E, ?> decide) {
        return new Decide<>(Objects.requireNonNull(step, "step"), Objects.requireNonNull(decide, "decide"));
    }

    /**
     * A step on a state: {@code step}, declared on {@code ledger}, runs on that ledger's owner, as a {@link Chain}'s
     * steps do. Its outcome ({@link Out#result}) goes on.
     */
    public static <S, E> Place<E> mutate(Ledger<S> ledger, Step<S, ? super E> step) {
        return new Mutate<>(Objects.requireNonNull(ledger, "ledger"), Objects.requireNonNull(step, "step"));
    }

    /**
     * Slow work: {@code job} runs on the job lane with the outcome before it, and the run goes on with what it returns,
     * which must not be {@code null}. Bounded as any held run is: by the link's {@link Builder#within}, else the
     * tick's default, and a reply after that is dropped.
     */
    public static <E> Place<E> work(Function<? super E, ?> job) {
        return new Work<>(Objects.requireNonNull(job, "job"));
    }

    /**
     * A step that runs somewhere else and answers (flows plan F2): the run is held and an {@link Asked} carrying its id
     * is published on {@code asked}, and whoever hears that topic answers with {@link #answer}. That is how a generated
     * wiring places a step on a state's owner or on a job: it subscribes the owner or the job to {@code asked}, which
     * is {@link #asked(String, String) the step's own}. Bounded as any held run is, and a late answer is dropped.
     */
    public static <E> Place<E> ask(Topic<Asked> asked) {
        return new Ask<>(Objects.requireNonNull(asked, "asked"));
    }

    /**
     * A step told somewhere else, which nothing waits for (flows plan F3): an {@link Asked} is published on
     * {@code told}, and nothing waits for it. When it is a link of its own and a link follows, the run goes on with
     * what came before, unchanged (flows-first P5: show that a row is working, then work); a told alternative or last
     * link ends its run, with a {@link sibarum.atchung.Stopped}.
     * That is how a generated wiring places a step on a profile's told place, such as the GUI's view: the GUI never
     * waits on a flow (§3), and whatever the step changes, readers see through bindings.
     */
    public static <E> Place<E> tell(Topic<Asked> told) {
        return new Tell<>(Objects.requireNonNull(told, "told"));
    }

    /** The topic a flow's step named {@code step} is asked on: {@code flow.<flow>.<step>}, private to the flow. */
    public static Topic<Asked> asked(String flow, String step) {
        return Topic.of("flow." + flow + "." + step, Asked.class);
    }

    /**
     * Where the coordinator says that a run no longer waits for what it asked on {@code asked}: {@code <asked>.cut}. The
     * run was cut, by a newer trigger or its bound, or the step's own {@link Builder#within} ran out. An answer would
     * be dropped, so whoever is still at it may stop, as a played motion does. One that does not listen loses nothing.
     */
    public static Topic<Cut> cut(Topic<Asked> asked) {
        return Topic.of(asked.name() + ".cut", Cut.class);
    }

    /** The topic a flow's coordinator hears its answers on: {@code flow.<flow>.answered}. */
    public static Topic<Answered> answered(String flow) {
        return Topic.of("flow." + flow + ".answered", Answered.class);
    }

    /**
     * Where every run of {@code flow} says how it ended: {@code flow.<flow>.ended}, as {@link #ended()} is. For a test
     * that hears an interaction finish without holding the flow, which the generated wiring builds.
     */
    public static Topic<Ended> ended(String flow) {
        return Topic.of("flow." + flow + ".ended", Ended.class);
    }

    /**
     * Answer {@code asked}, a step of the flow named {@code flow}, with {@code reply}: its run goes on with
     * it. From any thread.
     *
     * @throws IllegalStateException if {@code reply} is null: the run waits for an answer, and a failure the step
     *                               expects belongs in it
     */
    public static void answer(Atchung bus, String flow, Asked asked, Object reply) {
        if (reply == null) {
            throw new IllegalStateException("a step of flow '" + flow + "' answered null, and its run waits for an"
                    + " answer: a failure the step expects belongs in it");
        }
        bus.publish(answered(flow), new Answered(asked.run(), reply));
    }

    /**
     * Answer {@code asked}, the step {@code step} of the flow named {@code flow}, with {@code reply}, or end its run when
     * there is none (flows-first FFQ5): a view read for a flow may find nothing to give (no tab at that index), and that
     * is an answer, never a failure on the view's thread. The run ends with a {@link sibarum.atchung.Stopped} at the
     * step, as a decision that gives nothing ends it. From any thread.
     */
    public static void answerOrStop(Atchung bus, String flow, String step, Asked asked, Object reply) {
        bus.publish(answered(flow), new Answered(asked.run(),
                reply != null ? reply : new sibarum.atchung.Stopped(flow, step)));
    }

    /**
     * Where a flow's step runs, by what it touches: {@link #decide}, {@link #mutate}, {@link #work}, {@link #ask} or
     * {@link #tell}.
     */
    public sealed interface Place<E> permits Decide, Mutate, Work, Ask, Tell {
    }

    record Ask<E>(Topic<Asked> topic) implements Place<E> {
    }

    record Tell<E>(Topic<Asked> topic) implements Place<E> {
    }

    record Decide<E>(String step, Function<? super E, ?> fn) implements Place<E> {
    }

    record Mutate<E>(Ledger<?> ledger, Step<?, ?> step) implements Place<E> {
    }

    record Work<E>(Function<? super E, ?> job) implements Place<E> {
    }

    // ------------------------------------------------------------------------------------------- what a run says

    /**
     * How a run that was cut ended: by a newer trigger under {@link Retrigger#RESTART}, or by its
     * {@link Builder#runWithin whole-run bound}.
     */
    public record Cancelled(String flow, Why why) {
        /** What cut the run. */
        public enum Why { RESTARTED, BOUND }
    }

    /**
     * A run of {@code flow} ended with {@code outcome}: the last step's, a failure no link took, a
     * {@link sibarum.atchung.Stopped} when a step gave no outcome, or {@link Cancelled}.
     */
    public record Ended(String flow, Object outcome) {
    }

    /** This flow's name. */
    public String name() {
        return name;
    }

    /** Where every run's {@link Ended} is published. */
    public Topic<Ended> ended() {
        return ended;
    }

    /** How many runs are open now, read from any thread: for tests and the inspector. */
    public int open() {
        return ledger.state().value().open;
    }

    /** How many runs are open now for {@code key}, in a {@link Builder#keyed keyed} flow: for tests and the inspector. */
    public int open(Object key) {
        return ledger.state().value().open(key);
    }

    /** How many runs are held for an answer now: for tests. */
    int held() {
        return ledger.state().value().held.size();
    }

    /** How many triggers the retrigger policy has dropped so far. */
    public int dropped() {
        return ledger.state().value().dropped;
    }

    @Override
    public String toString() {
        return "Flow[" + name + "]";
    }

    // ------------------------------------------------------------------------------------------- the coordinator

    /**
     * The key every trigger of a flow that is not {@link Builder#keyed keyed} has: one, so its policy compares every
     * run. A string, so it hashes by value and a replay matches the cancels that carry it.
     */
    static final Object ONE_KEY = "";

    /**
     * The coordinator's state, immutable: the runs open in all and for each key, the triggers queued, the runs held for
     * an answer, the key each open run was started for, and how many triggers were dropped.
     */
    /**
     * A trigger queued behind an open run, with the cause it was heard in, which its run begins under. Equal by the
     * trigger alone: a cause is this process's count, so a replay that compares states would see every one differ.
     */
    record Queued(Object trigger, long cause) {
        @Override
        public boolean equals(Object o) {
            return o instanceof Queued q && Objects.equals(trigger, q.trigger);
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(trigger);
        }
    }

    /**
     * A run held for an answer: the root run it belongs to, which is the one a cancel ends; what resumes it; and where
     * whoever was asked hears that it no longer waits, or {@code null} for a job of the flow's own.
     */
    record Held(long root, Chain.Resume resume, Topic<Cut> cut) {
    }

    record Book(int open,Map<Object, Integer> openBy, List<Queued> queued, Map<Long, Held> held,
                Map<Long, Object> keyOf, int dropped, Set<Long> streaming) {
        static final Book EMPTY = new Book(0, Map.of(), List.of(), Map.of(), Map.of(), 0, Set.of());

        int open(Object key) {
            return openBy.getOrDefault(key, 0);
        }

        Book opened(Object key) {
            Map<Object, Integer> o = new HashMap<>(openBy);
            o.merge(key, 1, Integer::sum);
            return new Book(open + 1, Map.copyOf(o), queued, held, keyOf, dropped, streaming);
        }

        /** The run {@code run}, started for {@code key}, has begun: keep its key, for when it ends. */
        Book began(long run, Object key) {
            Map<Long, Object> k = new HashMap<>(keyOf);
            k.put(run, key);
            return new Book(open, openBy, queued, held, Map.copyOf(k), dropped, streaming);
        }

        Book closed(long run, Object key) {
            Map<Object, Integer> o = new HashMap<>(openBy);
            if (o.merge(key, -1, Integer::sum) <= 0) {
                o.remove(key);
            }
            Map<Long, Object> k = new HashMap<>(keyOf);
            k.remove(run);
            Set<Long> s = new HashSet<>(streaming);
            s.remove(run);   // a run cut while it streamed (a restart, its bound) streams no more
            return new Book(open - 1, Map.copyOf(o), queued, held, Map.copyOf(k), dropped, Set.copyOf(s));
        }

        Book drop() {
            return new Book(open, openBy, queued, held, keyOf, dropped + 1, streaming);
        }

        Book enqueue(Object trigger) {
            List<Queued> q = new ArrayList<>(queued);
            q.add(new Queued(trigger, Cause.current()));   // the cause it was heard in, which its run begins under
            return new Book(open, openBy, List.copyOf(q), held, keyOf, dropped, streaming);
        }

        Book dequeue(int at) {
            List<Queued> q = new ArrayList<>(queued);
            q.remove(at);
            return new Book(open, openBy, List.copyOf(q), held, keyOf, dropped, streaming);
        }

        Book hold(long run, Held hold) {
            Map<Long, Held> h = new HashMap<>(held);
            h.put(run, hold);
            return new Book(open, openBy, queued, Map.copyOf(h), keyOf, dropped, streaming);
        }

        Book release(long run) {
            Map<Long, Held> h = new HashMap<>(held);
            h.remove(run);
            return new Book(open, openBy, queued, Map.copyOf(h), keyOf, dropped, streaming);
        }

        /**
         * Run {@code run} no longer waits for what it asked, if it still held for it: let the hold go, since no answer
         * may ever come to do so, and tell whoever was asked.
         */
        Book giveUp(long run, Out out) {
            Held h = held.get(run);
            if (h == null) {
                return this;
            }
            if (h.cut != null) {
                out.send(h.cut, new Cut(run));
            }
            return release(run);
        }

        /** As {@link #giveUp}, for whatever the run {@code root} started still held. */
        Book giveUpAllOf(long root, Out out) {
            Book b = this;
            for (Map.Entry<Long, Held> h : held.entrySet()) {
                if (h.getValue().root == root) {   // at most one: a run is at one step at a time
                    b = b.giveUp(h.getKey(), out);
                }
            }
            return b;
        }

        /** Run {@code run} (a root run's id) has entered a during ({@code in}), or left it. */
        Book streams(long run, boolean in) {
            Set<Long> s = new HashSet<>(streaming);
            if (in) {
                s.add(run);
            } else {
                s.remove(run);
            }
            return new Book(open, openBy, queued, held, keyOf, dropped, Set.copyOf(s));
        }

        /** Whether a run started for {@code key} is in a during now. */
        boolean streaming(Object key) {
            for (long run : streaming) {
                if (key.equals(keyOf.get(run))) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * A cancel for the open run of {@code key}, sent from outside any run. Every open run's wait listens for it, and
     * only the one started for {@code key} takes it (atchung's filtered branch), so a restart on one key leaves the
     * runs of every other running.
     */
    record Cancel(Object key) {
    }

    /**
     * A step's request, with the run that asked: what a job or an owner runs. Its hash leaves the run out: a run's
     * number is the bus's, so a replay numbers it otherwise, and the replay maps runs by the sends that carry them.
     */
    public record Asked(long run, Object request) {
        @Override
        public int hashCode() {
            return java.util.Objects.hashCode(request);
        }
    }

    /** Run {@code run} no longer waits for what it asked ({@link Flow#cut}). Hashed without the run, as {@link Asked} is. */
    public record Cut(long run) {
        @Override
        public int hashCode() {
            return 0;
        }
    }

    /** A step's answer, with the run it goes back to. Hashed without the run, as {@link Asked} is. */
    public record Answered(long run, Object reply) {
        @Override
        public int hashCode() {
            return java.util.Objects.hashCode(reply);
        }
    }

    /**
     * The trigger heard, outside any run: the retrigger policy decides whether a run starts, comparing only the runs
     * open for the trigger's key. A {@link Retrigger#QUEUE} holds at most {@code queueAtMost} for each key.
     */
    private Book admit(Book book, Object trigger, Object key, Function<Object, Object> keys, Out out, Retrigger policy,
                       int queueAtMost, Topic<Cancel> cancel) {
        if (book.open(key) > 0) {
            switch (policy) {
                case IGNORE -> {
                    return book.drop();
                }
                case QUEUE -> {
                    int waiting = 0;
                    for (Queued queued : book.queued) {
                        if (keys.apply(queued.trigger()).equals(key)) {
                            waiting++;
                        }
                    }
                    return waiting < queueAtMost ? book.enqueue(trigger) : book.drop();
                }
                case RESTART -> out.send(cancel, new Cancel(key));
                case MANY -> {
                }
            }
        }
        out.send(outer.topic(), outer.with(trigger));
        return book.opened(key);
    }

    /** A run ended: count it closed, start the next trigger queued for its key, and say how it ended. */
    private Book finish(Book book, Object outcome, Function<Object, Object> keys, Out out, boolean onCancel) {
        long run = out.run();
        Object key = book.keyOf.getOrDefault(run, ONE_KEY);
        // A cut run may still hold for an answer that will now never be taken, or never come.
        Book b = book.closed(run, key).giveUpAllOf(run, out);
        for (int i = 0; i < b.queued.size(); i++) {
            Queued next = b.queued.get(i);
            if (keys.apply(next.trigger()).equals(key)) {
                // Begun in the cause the trigger was heard in, not this run's: the next run is the click's, and its
                // begins row says so.
                long previous = Cause.enter(next.cause());
                try {
                    out.send(outer.topic(), outer.with(next.trigger()));
                } finally {
                    Cause.exit(previous);
                }
                b = b.dequeue(i).opened(key);
                break;
            }
        }
        Object end = outcome;
        if (outcome instanceof Cancel) {
            end = new Cancelled(name, Cancelled.Why.RESTARTED);
        } else if (outcome instanceof TimedOut t && t.chain().equals(name)) {
            end = new Cancelled(name, Cancelled.Why.BOUND);
        }
        if (Probe.ON) {
            // What the run ended with, which no other row says; by the run's id, since a cancelled run finishes in the
            // cause of what cut it (flows-first P4).
            Probe.mark(Lane.BUS, "flow " + name, "ended " + (end instanceof Cancelled c
                    ? Cancelled.class.getCanonicalName() + "." + c.why() : end.getClass().getTypeName().replace('$', '.')),
                    run);
        }
        out.send(ended, new Ended(name, end));
        if (onCancel && end instanceof Cancelled) {
            out.result(end);
        }
        return b;
    }

    // ------------------------------------------------------------------------------------------- Builder

    /**
     * One link: a step with its place, taking the outcomes of type {@code on}, as a {@code then} or an {@code or}; or a
     * wait, which {@code waits} adds to the run's chain, taking whatever came before.
     */
    /**
     * One link as written: a step (its place), a wait (what it waits for), or a during (its stream, the place each item
     * runs at, and its ends), with its bound.
     */
    private record Spec(boolean alternative, Class<?> on, Place<?> place, Duration within, boolean endless,
                        Consumer<Chain.Builder<Book, Object>> waits, Branch<?> stream, Branch<?>[] ends) {
        static Spec step(boolean alternative, Class<?> on, Place<?> place) {
            return new Spec(alternative, on, place, null, false, null, null, null);
        }

        static Spec waiting(Consumer<Chain.Builder<Book, Object>> waits) {
            return new Spec(false, null, null, null, false, waits, null, null);
        }

        static Spec during(Branch<?> stream, Place<?> each) {
            return new Spec(false, null, each, null, false, null, stream, null);
        }

        Spec bounded(Duration d) {
            return new Spec(alternative, on, place, d, endless, waits, stream, ends);
        }

        Spec forever() {
            return new Spec(alternative, on, place, within, true, waits, stream, ends);
        }

        Spec until(Branch<?>[] e) {
            return new Spec(alternative, on, place, within, endless, waits, stream, e);
        }

        Spec then(Consumer<Chain.Builder<Book, Object>> more) {
            Consumer<Chain.Builder<Book, Object>> first = waits;
            return new Spec(alternative, on, place, within, endless, c -> {
                first.accept(c);
                more.accept(c);
            }, stream, ends);
        }
    }

    /** A flow being written: its links in order, its retrigger policy and its bounds. */
    public static final class Builder<E> {
        private final String name;
        /** What starts a run: each topic, with the messages on it that do. */
        private final Map<Topic<?>, Predicate<Object>> triggers = new java.util.LinkedHashMap<>();
        private final Topic<E> trigger;
        private final List<Spec> links = new ArrayList<>();
        private Retrigger retrigger;
        private int queueAtMost = DEFAULT_QUEUE;
        private Duration runWithin;
        private Place<? super Cancelled> onCancel;
        private Function<? super E, ?> key;

        private Builder(String name, Topic<E> trigger) {
            this.name = name;
            this.trigger = trigger;
            triggers.put(trigger, t -> true);
        }

        /** Then, when the outcome before is an {@code on}, run {@code place}'s step with it: a new link. */
        public <X> Builder<E> then(Class<X> on, Place<? super X> place) {
            links.add(Spec.step(false, Objects.requireNonNull(on, "on"), Objects.requireNonNull(place, "place")));
            return this;
        }

        /** Or, when it is an {@code on} instead, run {@code place}'s step: an alternative in the last link. */
        public <X> Builder<E> or(Class<X> on, Place<? super X> place) {
            if (links.isEmpty() || last().waits != null || last().stream != null) {
                throw new IllegalStateException("flow '" + name + "': or(...) adds to a link made by then(...)");
            }
            links.add(Spec.step(true, Objects.requireNonNull(on, "on"), Objects.requireNonNull(place, "place")));
            return this;
        }

        // ------------------------------------------------------------------------------- waits (flows-first P1)

        /**
         * Wait for the first of {@code branches} to arrive, and go on with it: atchung's ANY. A branch is a message
         * ({@link Branch#of(Topic)}), one among many ({@link Branch#of(Topic, java.util.function.BiPredicate)}: a
         * dialog's OK by its address), or a chain. Bounded as every wait is: by its {@link #within}, else the run's
         * {@link #runWithin}, else the tick's default, unless it is said to wait {@link #forever}.
         */
        public Builder<E> any(Branch<?>... branches) {
            Branch<?>[] b = branches.clone();
            links.add(Spec.waiting(c -> c.any(b)));
            return this;
        }

        /**
         * Wait for none of {@code branches} to arrive before the window closes, which {@link #within} or
         * {@link #before} must say: atchung's NONE. It goes on with {@link sibarum.atchung.Quiet}, or the message that
         * closed it; one that arrives first breaks it, and the run ends with {@link sibarum.atchung.Broken} unless a
         * link takes it.
         */
        public Builder<E> none(Branch<?>... branches) {
            Branch<?>[] b = branches.clone();
            links.add(Spec.waiting(c -> c.none(b)));
            return this;
        }

        /**
         * A new link that hears a stream until an end (flows-first P3): atchung's DURING. Each message {@code stream}
         * takes runs {@code each}, in the run, and the link stays open until one of {@link #until}'s ends arrives; the
         * run goes on with that. What the link is entered with is the stream's first item when the stream takes it, so
         * a flow that starts on a drag's first move runs {@code each} on it too. {@code each} is told on a view
         * ({@link #tell}) or a mutation ({@link #mutate}): it answers nothing the run waits for, so a move never waits
         * on a round trip, and what a mutation gives is dropped. Bounded as every wait is, the whole of it.
         */
        public <X> Builder<E> during(Branch<X> stream, Place<? super X> each) {
            Objects.requireNonNull(stream, "stream");
            if (!(each instanceof Tell<?>) && !(each instanceof Mutate<?>)) {
                throw new IllegalArgumentException("flow '" + name + "': during(...) runs a told step or a mutation"
                        + " for each item, and " + each + " is neither: a step that answers would hold a run that is"
                        + " already waiting for its end, and a decision's outcome would go nowhere");
            }
            links.add(Spec.during(stream, each));
            return this;
        }

        /** The ends of the {@link #during} just before it: the first to arrive closes it, and the run goes on with it. */
        public Builder<E> until(Branch<?>... ends) {
            if (links.isEmpty() || last().stream == null || last().ends != null) {
                throw new IllegalStateException("flow '" + name + "': until(...) ends the during(...) just before it,"
                        + " once");
            }
            if (ends.length == 0) {
                throw new IllegalArgumentException("flow '" + name + "': until(...) names what ends the stream");
            }
            links.set(links.size() - 1, last().until(ends.clone()));
            return this;
        }

        /** Close the last link's window, a {@link #none}, with a message on {@code topic} rather than a time. */
        public Builder<E> before(Topic<?> topic) {
            Objects.requireNonNull(topic, "topic");
            if (links.isEmpty() || last().waits == null) {
                throw new IllegalStateException("flow '" + name + "': before(...) closes a none(...)");
            }
            links.set(links.size() - 1, last().then(c -> c.before(topic)));
            return this;
        }

        /** Wait for both branches, then go on with {@code as} of their arrivals, a record's constructor: atchung's ALL. */
        public <X, Y> Builder<E> all(Branch<X> x, Branch<Y> y, Chain.Join2<? super X, ? super Y, ?> as) {
            Objects.requireNonNull(as, "as");
            links.add(Spec.waiting(c -> c.all(x, y).as(as)));
            return this;
        }

        /** Wait for all three branches, then go on with {@code as} of their arrivals: atchung's ALL. */
        public <X, Y, Z> Builder<E> all(Branch<X> x, Branch<Y> y, Branch<Z> z,
                                        Chain.Join3<? super X, ? super Y, ? super Z, ?> as) {
            Objects.requireNonNull(as, "as");
            links.add(Spec.waiting(c -> c.all(x, y, z).as(as)));
            return this;
        }

        /**
         * Bound the last link: how long its wait may wait, or how long its step may hold the run, which a {@link #work}
         * step does.
         */
        public Builder<E> within(Duration bound) {
            if (links.isEmpty()) {
                throw new IllegalStateException("flow '" + name + "': within(...) bounds a link made by then(...)");
            }
            links.set(links.size() - 1, last().bounded(Objects.requireNonNull(bound, "bound")));
            return this;
        }

        /** Let the last link wait forever: no default bounds it. Visible as a choice, which is the point. */
        public Builder<E> forever() {
            if (links.isEmpty()) {
                throw new IllegalStateException("flow '" + name + "': forever() is said of a link");
            }
            links.set(links.size() - 1, last().forever());
            return this;
        }

        private Spec last() {
            return links.get(links.size() - 1);
        }

        // ------------------------------------------------------------------------------- triggers and runs

        /**
         * Start runs only on the triggers {@code only} passes (flows plan F3): what an address trigger is, a press of
         * one widget among every press. A trigger it refuses is not a trigger at all, so it meets no retrigger policy.
         */
        @SuppressWarnings("unchecked")   // the trigger's topic carries only E
        public Builder<E> where(Predicate<? super E> only) {
            if (triggers.size() > 1) {
                throw new IllegalStateException("flow '" + name + "': where(...) is said of the first trigger, before"
                        + " orOn(...), which takes its own");
            }
            triggers.put(trigger, (Predicate<Object>) Objects.requireNonNull(only, "only"));
            return this;
        }

        /** Start runs on every message on {@code also} too: {@link #orOn(Topic, Predicate)} with none refused. */
        public <F> Builder<Object> orOn(Topic<F> also) {
            return orOn(also, t -> true);
        }

        /**
         * Start runs on the messages on {@code also} that {@code only} passes too (flows plan §7.11). They are triggers
         * of this one flow: its first link takes each by its type, and the retrigger policy compares its runs whichever
         * started them. A message that two of its triggers pass starts one run. Said before {@link #keyed}, which then
         * keys them all.
         */
        @SuppressWarnings("unchecked")   // each topic carries only its own type, and a trigger may now be any of them
        public <F> Builder<Object> orOn(Topic<F> also, Predicate<? super F> only) {
            Objects.requireNonNull(only, "only");
            if (key != null) {
                throw new IllegalStateException("flow '" + name + "': orOn(...) is said before keyed(...), whose key is"
                        + " read from every trigger");
            }
            triggers.merge(Objects.requireNonNull(also, "also"), (Predicate<Object>) only, Predicate::or);
            return (Builder<Object>) this;
        }

        /**
         * Apply the retrigger policy to the runs of one {@code key} at a time (flows-first P1): a second trigger meets
         * only a run started for the same key, so {@code IGNORE} on a list's rows drops a second press of one row while
         * its run is open and leaves every other row free, {@code RESTART} cuts only that row's run, and {@code QUEUE}
         * holds up to its bound for each key. {@code key} is read from the trigger, never written into it by the
         * application (chains ruling 9): the generated wiring keys by the trigger's address. It must give a value that
         * is never null and hashes by value, so a replay matches the cancels that carry it.
         */
        public Builder<E> keyed(Function<? super E, ?> key) {
            this.key = Objects.requireNonNull(key, "key");
            return this;
        }

        /** Bound the whole run: when it runs out, the run is cut and ends with {@link Cancelled.Why#BOUND}. */
        public Builder<E> runWithin(Duration bound) {
            this.runWithin = Objects.requireNonNull(bound, "bound");
            return this;
        }

        /** What a trigger does to a run still open. Every flow says (FQ4); {@link #build} refuses one that does not. */
        public Builder<E> retrigger(Retrigger policy) {
            this.retrigger = Objects.requireNonNull(policy, "policy");
            return this;
        }

        /** {@link Retrigger#QUEUE}, holding at most {@code atMost} triggers (for each key, when keyed); more are dropped. */
        public Builder<E> queue(int atMost) {
            if (atMost < 1) {
                throw new IllegalArgumentException("flow '" + name + "': a queue holds at least one trigger");
            }
            this.retrigger = Retrigger.QUEUE;
            this.queueAtMost = atMost;
            return this;
        }

        /** Run {@code place} with the {@link Cancelled} a cut run ends with: the one link a cancel goes to (FQ5). */
        public Builder<E> onCancel(Place<? super Cancelled> place) {
            this.onCancel = Objects.requireNonNull(place, "place");
            return this;
        }

        /**
         * Build the flow: its coordinator's ledger on {@code coordinator}'s inbox (the logic lane's, or a daemon's),
         * its jobs on {@code jobs}, and its trigger heard from now on. Before the tick runs, as any ledger is built.
         *
         * @throws IllegalStateException    if the flow states no retrigger policy, or has no step, or is keyed and
         *                                  {@link Retrigger#MANY}
         * @throws IllegalArgumentException as {@link Chain.Builder} refuses a link
         */
        public Flow build(Inbox coordinator, Atchung bus, Executor jobs) {
            Objects.requireNonNull(jobs, "jobs");
            return build(coordinator, bus, jobs, true);
        }

        /**
         * Build a flow whose steps are decisions, ledger steps, {@link #ask}s and waits only, as a generated wiring
         * writes it: it runs nothing on a job lane of its own.
         *
         * @throws IllegalStateException if a step is a {@link #work}, or as {@link #build(Inbox, Atchung, Executor)}
         */
        public Flow build(Inbox coordinator, Atchung bus) {
            return build(coordinator, bus, null, false);
        }

        private Flow build(Inbox coordinator, Atchung bus, Executor jobs, boolean working) {
            Objects.requireNonNull(coordinator, "coordinator");
            Objects.requireNonNull(bus, "bus");
            if (!working && (links.stream().anyMatch(s -> s.place instanceof Work<?>) || onCancel instanceof Work<?>)) {
                throw new IllegalStateException("flow '" + name + "' has a work step and no job lane to run it on:"
                        + " build it with one, or ask its job instead");
            }
            if (retrigger == null) {
                throw new IllegalStateException("flow '" + name + "' says nothing of what a second trigger does to a "
                        + "run still open: say retrigger(IGNORE, RESTART, QUEUE or MANY); there is no default (FQ4)");
            }
            if (key != null && retrigger == Retrigger.MANY) {
                throw new IllegalStateException("flow '" + name + "' is keyed and MANY: a key says which runs the "
                        + "policy compares, and MANY compares none; say IGNORE, RESTART or QUEUE for each key");
            }
            if (links.isEmpty()) {
                throw new IllegalStateException("flow '" + name + "' has no step: a flow is its steps");
            }
            for (Spec s : links) {
                if (s.stream != null && s.ends == null) {
                    throw new IllegalStateException("flow '" + name + "': during(...) has no until(...), so nothing"
                            + " ends the stream but its bound: say what does");
                }
            }
            String prefix = "flow." + name;
            Topic<Cancel> cancel = Topic.of(prefix + ".cancel", Cancel.class);
            Topic<Answered> answered = answered(name);
            Topic<Ended> ended = ended(name);

            Ledger.Builder<Book> lb = Ledger.of(Book.EMPTY);
            Flow flow = new Flow(name, ended);   // its ledger is set below, once built
            Retrigger policy = retrigger;
            int atMost = queueAtMost;
            Function<Object, Object> keys = keys(name, key);
            boolean takesCancel = onCancel != null;

            // A trigger on a stream a run of its key is in the during of is that run's item, not a new trigger: a
            // drag's moves after its first are the drag's, and no retrigger policy sees them (flows-first P3).
            Map<Topic<?>, Step<Book, Object>> admits = new java.util.LinkedHashMap<>();
            triggers.forEach((topic, passes) -> {
                boolean ownStream = links.stream().anyMatch(s -> s.stream != null && topic.equals(s.stream.topic()));
                admits.put(topic, lb.step(admits.isEmpty() ? "admit" : "admit#" + (admits.size() + 1),
                        (b, t, out) -> !passes.test(t) || ownStream && b.streaming(keys.apply(t))
                                ? b : flow.admit(b, t, keys.apply(t), keys, out, policy, atMost, cancel)));
            });
            Step<Book, Object> begin = lb.step("begin", (b, t, out) -> {
                out.result(t);
                return b.began(out.run(), keys.apply(t));
            });
            Step<Book, Object> steps = lb.step("steps", Builder::pass);
            // Around each during: the run is marked streaming as it enters and unmarked as it leaves, so the trigger step
            // leaves a trigger on the stream to the run (a cut run is unmarked as it closes).
            Step<Book, Object> streams = lb.step("streams", (b, o, out) -> {
                out.result(o);
                return b.streams(out.root(), true);
            });
            Step<Book, Object> streamed = lb.step("streamed", (b, o, out) -> {
                out.result(o);
                return b.streams(out.root(), false);
            });
            Step<Book, Object> finished = lb.step("finished",
                    (b, o, out) -> flow.finish(b, o, keys, out, takesCancel));
            Step<Book, Answered> resumed = lb.step("answered", (b, a, out) -> {
                // The run the answer carried back, as the bus numbers it (a replay maps it), and the one it names only
                // when it came back outside any run.
                long run = out.delivered() != 0 ? out.delivered() : a.run;
                Held held = b.held.get(run);
                if (held == null) {
                    return b;   // its run was not held here: already cut, or timed out, and released
                }
                out.resume(held.resume, a.reply);   // refused and traced if its bound ran out first
                return b.release(run);
            });
            admits.forEach(lb::on);
            lb.on(answered, resumed);

            // Each place's step, declared on the coordinator before its ledger is built, as a ledger requires. A wait
            // has none: its chain's wait is the link.
            List<Step<?, ?>> placed = new ArrayList<>();
            int n = 0;
            List<Spec> all = new ArrayList<>(links);
            if (takesCancel) {
                all.add(Spec.step(false, Cancelled.class, onCancel));
            }
            for (Spec spec : all) {
                n++;
                placed.add(spec.waits != null ? null : switch (spec.place) {
                    case Decide<?> d -> lb.step("decide#" + n + (d.step == null ? "" : "." + d.step), decider(d));
                    case Work<?> w -> lb.step("work#" + n, asker(work(prefix + ".work#" + n, w, bus, jobs, answered),
                            null));
                    case Mutate<?> m -> m.step;
                    case Ask<?> a -> lb.step("ask#" + n, asker(a.topic, cut(a.topic)));
                    case Tell<?> t -> lb.step("tell#" + n, teller(t.topic, followed(links, n - 1)));
                });
            }

            Ledger<Book> ledger = lb.build(coordinator, prefix, key != null ? KEYED_CAPACITY : CAPACITY);
            flow.ledger = ledger;

            Chain.Builder<Book, Object> inner = Chain.start(name + " steps", ledger, steps);
            for (int i = 0; i < links.size(); i++) {
                Spec spec = links.get(i);
                if (spec.waits != null) {
                    spec.waits.accept(inner);
                } else if (spec.stream != null) {
                    inner.then(Object.class, ledger, streams);
                    during(inner, spec.stream, ledgerOf(spec.place, ledger), placed.get(i)).until(spec.ends);
                } else {
                    link(inner, spec.alternative, spec.on, ledgerOf(spec.place, ledger), placed.get(i));
                }
                if (spec.within != null) {
                    inner.within(spec.within);
                }
                if (spec.endless) {
                    inner.forever();
                }
                if (spec.stream != null) {
                    inner.then(Object.class, ledger, streamed);   // after its bound is said, which is the during's
                }
            }
            if (runWithin != null) {
                inner.boundedBy(runWithin);   // a wait that states no bound of its own is held to the run's
            }
            Chain<Book, Object, Object> run = inner.build();

            // The outer run's wait is entered with the trigger (begin gives it on), so a cancel is taken by the run
            // whose trigger has the cancel's key, and by no other.
            Chain.Builder<Book, Object> outer = Chain.start(name, ledger, begin)
                    .any(run.asBranch(), Branch.of(cancel, (trigger, c) -> keys.apply(trigger).equals(c.key())));
            if (runWithin != null) {
                outer.within(runWithin);
            } else {
                outer.forever();   // each of the inner run's own waits is bounded, so it ends
            }
            outer.then(Object.class, ledger, finished);
            outer.runsAreCauses();   // a run is a cause (flows-first P2): every step, and what it makes others do, carries it
            if (takesCancel) {
                link(outer, false, Cancelled.class, ledgerOf(onCancel, ledger), placed.get(placed.size() - 1));
            }
            flow.outer = outer.build();
            return flow;
        }

        /** Each trigger's key: {@code key} of it, refused when null, or {@link #ONE_KEY} when the flow is not keyed. */
        @SuppressWarnings("unchecked")
        private static Function<Object, Object> keys(String name, Function<?, ?> key) {
            if (key == null) {
                return t -> ONE_KEY;
            }
            Function<Object, Object> k = (Function<Object, Object>) key;
            return t -> {
                Object v = k.apply(t);
                if (v == null) {
                    throw new IllegalStateException("flow '" + name + "' keyed a trigger with null: " + t);
                }
                return v;
            };
        }

        private static Book pass(Book b, Object args, Out out) {
            out.result(args);
            return b;
        }

        @SuppressWarnings("unchecked")
        private static Step.Body<Book, Object> decider(Decide<?> d) {
            Function<Object, ?> fn = (Function<Object, ?>) d.fn;
            return (b, in, out) -> {
                Object next = fn.apply(in);
                if (next != null) {
                    out.result(next);
                }
                return b.giveUp(out.run(), out);
            };
        }

        /**
         * The step that tells: send the request with the run's id, and wait for nothing. When it is a link of its
         * own and a link follows, the run goes on with what came before, unchanged, as it does past a played step
         * (flows-first P5: show that a row is working, then work); otherwise it gives nothing, and the run ends here.
         */
        private static Step.Body<Book, Object> teller(Topic<Asked> told, boolean followed) {
            return (b, request, out) -> {
                out.send(told, new Asked(out.run(), request));
                if (followed) {
                    out.result(request);
                }
                return b.giveUp(out.run(), out);
            };
        }

        /**
         * Whether the told step {@code at} among {@code links}, the flow's own, passes on what it took: it is its
         * link's only step (neither an alternative nor followed by one), and a link follows. A told alternative,
         * such as {@code .or(Invalid.class, tell(...))}, is a branch that reports and ends its run; onCancel's step
         * is not among the links, so it ends its run too.
         */
        private static boolean followed(List<Spec> links, int at) {
            return at + 1 < links.size() && !links.get(at).alternative && !links.get(at + 1).alternative;
        }

        /**
         * The step that asks a job: hold the run, send the request with the run's id, keep the hold to resume. A run
         * that reaches a step of the coordinator's while it still holds has timed out of the step before, which gives
         * that up ({@link Book#giveUp}), here and in the steps that decide and tell.
         */
        private static Step.Body<Book, Object> asker(Topic<Asked> asked, Topic<Cut> cut) {
            return (b, request, out) -> {
                long run = out.run();
                Book now = b.giveUp(run, out);
                Held held = new Held(out.root(), out.hold(), cut);
                out.send(asked, new Asked(run, request));
                return now.hold(run, held);
            };
        }

        /** A job on the job lane: each request answered on {@code answered}, with the run that asked. */
        @SuppressWarnings("unchecked")
        private static Topic<Asked> work(String topic, Work<?> w, Atchung bus, Executor jobs, Topic<Answered> answered) {
            Function<Object, ?> job = (Function<Object, ?>) w.job;
            Topic<Asked> asked = Topic.of(topic, Asked.class);
            bus.subscribeAsync(asked, a -> {
                Object reply = job.apply(a.request);
                if (reply == null) {
                    throw new IllegalStateException("a flow's job answered null on " + topic + ", and the run waits for "
                            + "a reply: a failure the job expects belongs in its reply");
                }
                bus.publish(answered, new Answered(a.run, reply));
            }, jobs);
            return asked;
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static Chain.Builder<Book, Object> during(Chain.Builder<Book, Object> chain, Branch<?> stream,
                                                          Ledger ledger, Step each) {
            return chain.during((Branch) stream, ledger, each);
        }

        private static Ledger<?> ledgerOf(Place<?> place, Ledger<Book> coordinator) {
            return place instanceof Mutate<?> m ? m.ledger : coordinator;
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static void link(Chain.Builder<Book, Object> chain, boolean alternative, Class on, Ledger ledger,
                                 Step step) {
            if (alternative) {
                chain.or(on, ledger, step);
            } else {
                chain.then(on, ledger, step);
            }
        }
    }

}

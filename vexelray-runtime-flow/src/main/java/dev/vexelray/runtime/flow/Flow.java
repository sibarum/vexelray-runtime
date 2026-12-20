package dev.vexelray.runtime.flow;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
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
 * <p>Not yet: the processor reading a flow (F1, F2), the GUI's places (F3), the timeline (F4), runs keyed by their
 * trigger under {@link Retrigger#MANY}, and waits other than a job's (a flow's chain has them, but this builder does
 * not offer them yet).
 *
 * <h2>How a run is laid out</h2>
 *
 * <p>Each run is two chains on the coordinator's ledger. The <b>outer</b> one starts the run, waits for the first of
 * the <b>inner</b> one (the author's steps, as a child run) or a cancel, then ends it: it counts the run closed, starts
 * a queued trigger, and says how it ended. The trigger itself is heard by a ledger step outside any run, which applies
 * the retrigger policy, so the cancel it sends belongs to no run and every open run's wait hears it. A run started in
 * the same delivery opens its wait two rounds later, and a wait hears only what arrives after it is entered, so a
 * restart's cancel never reaches the run it makes room for.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Flow {

    /** How many triggers {@link Retrigger#QUEUE} holds by default while a run is open. */
    public static final int DEFAULT_QUEUE = 16;

    /** How many messages each of the coordinator's topics may hold. */
    private static final int CAPACITY = 64;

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
        return new Decide<>(Objects.requireNonNull(decide, "decide"));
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
     * {@code told} and the run goes no further, so a told step ends its run, with a {@link sibarum.atchung.Stopped}.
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

    /** The topic a flow's coordinator hears its answers on: {@code flow.<flow>.answered}. */
    public static Topic<Answered> answered(String flow) {
        return Topic.of("flow." + flow + ".answered", Answered.class);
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
     * Where a flow's step runs, by what it touches: {@link #decide}, {@link #mutate}, {@link #work}, {@link #ask} or
     * {@link #tell}.
     */
    public sealed interface Place<E> permits Decide, Mutate, Work, Ask, Tell {
    }

    record Ask<E>(Topic<Asked> topic) implements Place<E> {
    }

    record Tell<E>(Topic<Asked> topic) implements Place<E> {
    }

    record Decide<E>(Function<? super E, ?> fn) implements Place<E> {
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

    /** How many triggers the retrigger policy has dropped so far. */
    public int dropped() {
        return ledger.state().value().dropped;
    }

    @Override
    public String toString() {
        return "Flow[" + name + "]";
    }

    // ------------------------------------------------------------------------------------------- the coordinator

    /** The coordinator's state: the runs open, the triggers queued, the runs held for a job's reply. Immutable. */
    record Book(int open, List<Object> queued, Map<Long, Chain.Resume> held, int dropped) {
        static final Book EMPTY = new Book(0, List.of(), Map.of(), 0);

        Book opened() {
            return new Book(open + 1, queued, held, dropped);
        }

        Book closed() {
            return new Book(open - 1, queued, held, dropped);
        }

        Book drop() {
            return new Book(open, queued, held, dropped + 1);
        }

        Book enqueue(Object trigger) {
            List<Object> q = new ArrayList<>(queued);
            q.add(trigger);
            return new Book(open, List.copyOf(q), held, dropped);
        }

        Book dequeue() {
            return new Book(open, List.copyOf(queued.subList(1, queued.size())), held, dropped);
        }

        Book hold(long run, Chain.Resume resume) {
            Map<Long, Chain.Resume> h = new HashMap<>(held);
            h.put(run, resume);
            return new Book(open, queued, Map.copyOf(h), dropped);
        }

        Book release(long run) {
            Map<Long, Chain.Resume> h = new HashMap<>(held);
            h.remove(run);
            return new Book(open, queued, Map.copyOf(h), dropped);
        }
    }

    /** A cancel, sent from outside any run, so every open run's wait hears it. */
    record Cancel() {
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

    /** A step's answer, with the run it goes back to. Hashed without the run, as {@link Asked} is. */
    public record Answered(long run, Object reply) {
        @Override
        public int hashCode() {
            return java.util.Objects.hashCode(reply);
        }
    }

    /** The trigger heard, outside any run: the retrigger policy decides whether a run starts. */
    private Book admit(Book book, Object trigger, Out out, Retrigger policy, int queueAtMost, Topic<Cancel> cancel) {
        if (book.open > 0) {
            switch (policy) {
                case IGNORE -> {
                    return book.drop();
                }
                case QUEUE -> {
                    return book.queued.size() < queueAtMost ? book.enqueue(trigger) : book.drop();
                }
                case RESTART -> out.send(cancel, new Cancel());
                case MANY -> {
                }
            }
        }
        out.send(outer.topic(), outer.with(trigger));
        return book.opened();
    }

    /** A run ended: count it closed, start a queued trigger, and say how it ended. */
    private Book finish(Book book, Object outcome, Out out, boolean onCancel) {
        Book b = book.closed();
        if (!b.queued.isEmpty()) {
            out.send(outer.topic(), outer.with(b.queued.get(0)));
            b = b.dequeue().opened();
        }
        Object end = outcome;
        if (outcome instanceof Cancel) {
            end = new Cancelled(name, Cancelled.Why.RESTARTED);
        } else if (outcome instanceof TimedOut t && t.chain().equals(name)) {
            end = new Cancelled(name, Cancelled.Why.BOUND);
        }
        out.send(ended, new Ended(name, end));
        if (onCancel && end instanceof Cancelled) {
            out.result(end);
        }
        return b;
    }

    // ------------------------------------------------------------------------------------------- Builder

    /** One link: a step with its place, taking the outcomes of type {@code on}, as a {@code then} or an {@code or}. */
    private record Spec(boolean alternative, Class<?> on, Place<?> place, Duration within) {
        Spec bounded(Duration d) {
            return new Spec(alternative, on, place, d);
        }
    }

    /** A flow being written: its links in order, its retrigger policy and its bounds. */
    public static final class Builder<E> {
        private final String name;
        private final Topic<E> trigger;
        private final List<Spec> links = new ArrayList<>();
        private Retrigger retrigger;
        private int queueAtMost = DEFAULT_QUEUE;
        private Duration runWithin;
        private Place<? super Cancelled> onCancel;
        private Predicate<? super E> only = e -> true;

        private Builder(String name, Topic<E> trigger) {
            this.name = name;
            this.trigger = trigger;
        }

        /** Then, when the outcome before is an {@code on}, run {@code place}'s step with it: a new link. */
        public <X> Builder<E> then(Class<X> on, Place<? super X> place) {
            links.add(new Spec(false, Objects.requireNonNull(on, "on"), Objects.requireNonNull(place, "place"), null));
            return this;
        }

        /** Or, when it is an {@code on} instead, run {@code place}'s step: an alternative in the last link. */
        public <X> Builder<E> or(Class<X> on, Place<? super X> place) {
            if (links.isEmpty()) {
                throw new IllegalStateException("flow '" + name + "': or(...) adds to a link made by then(...)");
            }
            links.add(new Spec(true, Objects.requireNonNull(on, "on"), Objects.requireNonNull(place, "place"), null));
            return this;
        }

        /** Bound the last link: how long its step may hold the run, which a {@link #work} step does. */
        public Builder<E> within(Duration bound) {
            if (links.isEmpty()) {
                throw new IllegalStateException("flow '" + name + "': within(...) bounds a link made by then(...)");
            }
            links.set(links.size() - 1, links.get(links.size() - 1).bounded(Objects.requireNonNull(bound, "bound")));
            return this;
        }

        /**
         * Start runs only on the triggers {@code only} passes (flows plan F3): what an address trigger is, a press of
         * one widget among every press. A trigger it refuses is not a trigger at all, so it meets no retrigger policy.
         */
        public Builder<E> where(Predicate<? super E> only) {
            this.only = Objects.requireNonNull(only, "only");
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

        /** {@link Retrigger#QUEUE}, holding at most {@code atMost} triggers; more are dropped. */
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
         * @throws IllegalStateException    if the flow states no retrigger policy, or has no step
         * @throws IllegalArgumentException as {@link Chain.Builder} refuses a link
         */
        public Flow build(Inbox coordinator, Atchung bus, Executor jobs) {
            Objects.requireNonNull(jobs, "jobs");
            return build(coordinator, bus, jobs, true);
        }

        /**
         * Build a flow whose steps are decisions, ledger steps and {@link #ask}s only, as a generated wiring writes
         * it: it runs nothing on a job lane of its own.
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
            if (links.isEmpty()) {
                throw new IllegalStateException("flow '" + name + "' has no step: a flow is its steps");
            }
            String prefix = "flow." + name;
            Topic<Cancel> cancel = Topic.of(prefix + ".cancel", Cancel.class);
            Topic<Answered> answered = answered(name);
            Topic<Ended> ended = Topic.of(prefix + ".ended", Ended.class);

            Ledger.Builder<Book> lb = Ledger.of(Book.EMPTY);
            Flow flow = new Flow(name, ended);   // its ledger is set below, once built
            Retrigger policy = retrigger;
            int atMost = queueAtMost;
            @SuppressWarnings("unchecked")
            Predicate<Object> passes = (Predicate<Object>) only;   // the trigger topic carries only E
            boolean takesCancel = onCancel != null;

            Step<Book, Object> admit = lb.step("admit", (b, t, out) -> passes.test(t)
                    ? flow.admit(b, t, out, policy, atMost, cancel) : b);
            Step<Book, Object> begin = lb.step("begin", Builder::pass);
            Step<Book, Object> steps = lb.step("steps", Builder::pass);
            Step<Book, Object> finished = lb.step("finished", (b, o, out) -> flow.finish(b, o, out, takesCancel));
            Step<Book, Answered> resumed = lb.step("answered", (b, a, out) -> {
                // The run the answer carried back, as the bus numbers it (a replay maps it), and the one it names only
                // when it came back outside any run.
                long run = out.delivered() != 0 ? out.delivered() : a.run;
                Chain.Resume held = b.held.get(run);
                if (held == null) {
                    return b;   // its run was not held here: already timed out and released
                }
                out.resume(held, a.reply);   // refused and traced if its bound ran out first
                return b.release(run);
            });
            lb.on(trigger, admit);
            lb.on(answered, resumed);

            // Each place's step, declared on the coordinator before its ledger is built, as a ledger requires.
            List<Step<?, ?>> placed = new ArrayList<>();
            int n = 0;
            List<Spec> all = new ArrayList<>(links);
            if (takesCancel) {
                all.add(new Spec(false, Cancelled.class, onCancel, null));
            }
            for (Spec spec : all) {
                n++;
                placed.add(switch (spec.place) {
                    case Decide<?> d -> lb.step("decide#" + n, decider(d));
                    case Work<?> w -> lb.step("work#" + n, asker(work(prefix + ".work#" + n, w, bus, jobs, answered)));
                    case Mutate<?> m -> m.step;
                    case Ask<?> a -> lb.step("ask#" + n, asker(a.topic));
                    case Tell<?> t -> lb.step("tell#" + n, teller(t.topic));
                });
            }

            Ledger<Book> ledger = lb.build(coordinator, prefix, CAPACITY);
            flow.ledger = ledger;

            Chain.Builder<Book, Object> inner = Chain.start(name + " steps", ledger, steps);
            for (int i = 0; i < links.size(); i++) {
                Spec spec = links.get(i);
                link(inner, spec.alternative, spec.on, ledgerOf(spec.place, ledger), placed.get(i));
                if (spec.within != null) {
                    inner.within(spec.within);
                }
            }
            Chain<Book, Object, Object> run = inner.build();

            Chain.Builder<Book, Object> outer = Chain.start(name, ledger, begin)
                    .any(run.asBranch(), Branch.of(cancel));
            if (runWithin != null) {
                outer.within(runWithin);
            } else {
                outer.forever();   // each of the inner run's own waits is bounded, so it ends
            }
            outer.then(Object.class, ledger, finished);
            if (takesCancel) {
                link(outer, false, Cancelled.class, ledgerOf(onCancel, ledger), placed.get(placed.size() - 1));
            }
            flow.outer = outer.build();
            return flow;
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
                return b;
            };
        }

        /** The step that tells: send the request with the run's id, and give nothing, so the run ends here. */
        private static Step.Body<Book, Object> teller(Topic<Asked> told) {
            return (b, request, out) -> {
                out.send(told, new Asked(out.run(), request));
                return b;
            };
        }

        /** The step that asks a job: hold the run, send the request with the run's id, keep the hold to resume. */
        private static Step.Body<Book, Object> asker(Topic<Asked> asked) {
            return (b, request, out) -> {
                long run = out.run();
                Chain.Resume held = out.hold();
                out.send(asked, new Asked(run, request));
                return b.hold(run, held);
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

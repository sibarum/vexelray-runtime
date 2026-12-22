package dev.vexelray.runtime.model;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * A flow (flows plan §5): what happens, in order, from one trigger, as the front end read it from a {@code @Flows}
 * class's builder (FQ1). The checks hold it to the plan's rules ({@link Model#check()}); the coordinator that runs it
 * is {@code vexelray-runtime-flow}'s, and writing the topics, senders and mailboxes that join its steps is the
 * generator's (F2).
 *
 * <p>A flow is a line of {@link Link}s, as a chain is (FQ2): the first takes the trigger, and each after it takes what
 * the one before gave, its alternatives matched by type in the order declared, as a {@code catch} is. An outcome no
 * alternative takes ends the run with it.
 *
 * @param name      the flow's name: its steps' topics are named after it
 * @param declaring the {@code @Flows} class it is declared in
 * @param trigger   the payload whose edge starts a run
 * @param ends      what a run may end with ({@code Flow<R>}'s {@code R}): an outcome no link takes must be one of
 *                  these, or {@code java.lang.Object} takes any
 * @param retrigger what a second trigger does to an open run, or {@code null} when the flow does not say (FQ4)
 * @param queue     for {@link Retrigger#QUEUE}, how many triggers it holds; 0 otherwise
 * @param links     its links in order, the first taking the trigger
 * @param bound     the bound on the whole run ({@code runWithin}), or {@code null} for none
 * @param onCancel  the one step a cancelled run takes (FQ5), or {@code null}
 * @param daemon    its coordinator is a daemon ({@code @Flows(daemon = true)}, FQ3), not on the logic lane
 * @param where     the flow's declaration
 * @param address   the one address its trigger must name for a run to start (flows plan F3), or {@code null} for
 *                  every trigger
 * @param also      what else starts a run (flows plan §7.11), in the order declared: {@code trigger} and {@code address}
 *                  are the first of its {@link #starts()}, and whatever asks what starts a flow asks those
 */
public record Flow(String name, Type declaring, Type trigger, List<Type> ends, Retrigger retrigger, int queue,
                   List<Link> links, Duration bound, Step onCancel, boolean daemon, Where where,
                   Address address, List<Start> also) {

    /**
     * One thing that starts a run: a trigger, perhaps at one address or a family of them.
     *
     * @param trigger the payload whose edge starts a run
     * @param address the address it must name, or {@code null} for every one
     */
    public record Start(Type trigger, Address address) {
        public Start {
            Objects.requireNonNull(trigger, "trigger");
        }
    }

    /** A flow one trigger starts. */
    public Flow(String name, Type declaring, Type trigger, List<Type> ends, Retrigger retrigger, int queue,
                List<Link> links, Duration bound, Step onCancel, boolean daemon, Where where, Address address) {
        this(name, declaring, trigger, ends, retrigger, queue, links, bound, onCancel, daemon, where, address,
                List.of());
    }

    /** A flow every trigger starts. */
    public Flow(String name, Type declaring, Type trigger, List<Type> ends, Retrigger retrigger, int queue,
                List<Link> links, Duration bound, Step onCancel, boolean daemon, Where where) {
        this(name, declaring, trigger, ends, retrigger, queue, links, bound, onCancel, daemon, where, null);
    }

    /**
     * An address trigger's address (flows plan F3): a run starts only on a trigger whose {@code accessor()} equals
     * {@code value}, the full address, as the profile names addresses ({@link Environment#addressed()}).
     *
     * @param value    the address, as written: a string literal or a constant's value
     * @param accessor the trigger's method that gives its address
     */
    public record Address(String value, String accessor, boolean keyed) {
        /** What ends an address that names a family: {@code "tape.explore.*"}. */
        public static final String FAMILY = ".*";

        public Address {
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(accessor, "accessor");
        }

        /** An address its runs start on, not keyed. */
        public Address(String value, String accessor) {
            this(value, accessor, false);
        }

        /**
         * Whether it names a family of addresses rather than one (flows-first P1): {@code "<tree>.<stem>.*"} is every
         * address under {@code "<tree>.<stem>."}, such as one button per row, each named at run time.
         */
        public boolean family() {
            return value.endsWith(FAMILY);
        }

        /** For a {@link #family()}, what each of its addresses starts with: {@code "tape.explore."}. */
        public String stem() {
            return value.substring(0, value.length() - 1);
        }

        /**
         * The value of an address a branch names as its run's trigger's ({@code Flow.heardAtTrigger}, flows-first P3):
         * the message must carry the address the trigger that started its run carried, whatever that was. No address
         * the profile names is written so.
         */
        public static final String TRIGGER = "<trigger>";

        /** An address that is the trigger's, read from the message with {@code accessor}. */
        public static Address ofTrigger(String accessor) {
            return new Address(TRIGGER, accessor);
        }

        /** Whether it is the trigger's address ({@link #ofTrigger}) rather than one written. */
        public boolean trigger() {
            return value.equals(TRIGGER);
        }

        /** This address, its flow's retrigger policy applied to the runs of each address apart. */
        public Address keyedByIt() {
            return new Address(value, accessor, true);
        }
    }

    /**
     * What a wait waits for (flows-first P1): a message, by its payload's edge, perhaps at one address or a family of
     * them, perhaps arriving as a record the flow names, so two presses are told apart by the links after the wait.
     *
     * @param message the payload whose edge it hears
     * @param address the address it must carry, or {@code null} for any
     * @param as      what it arrives as, a record whose constructor takes the message, or {@code null} for itself
     * @param asCall  that constructor, as {@code app.Confirmed::new}; empty when {@code as} is {@code null}
     */
    public record Branch(Type message, Address address, Type as, String asCall) {
        public Branch {
            Objects.requireNonNull(message, "message");
            Objects.requireNonNull(asCall, "asCall");
            if ((as == null) != asCall.isEmpty()) {
                throw new IllegalArgumentException("a branch that arrives as a record names its constructor");
            }
        }

        /** Any message on {@code message}'s edge, arriving as itself. */
        public static Branch of(Type message) {
            return new Branch(message, null, null, "");
        }

        /** What it arrives at its wait as. */
        public Type arrives() {
            return as == null ? message : as;
        }
    }

    /**
     * What a wait waits for, and how it goes on.
     *
     * @param branches what it waits for, in order
     * @param join     for {@link Wait#ALL}, the record's constructor its arrivals are joined by, as
     *                 {@code app.Both::new}; empty otherwise
     * @param before   for {@link Wait#NONE}, the payload whose message closes the window instead of a time, or
     *                 {@code null}
     * @param each     for {@link Wait#DURING}, the step run for each item of the stream, its first branch; the rest are
     *                 its ends (flows-first P3). {@code null} otherwise
     */
    public record Waiting(List<Branch> branches, String join, Type before, Step each) {
        public Waiting {
            branches = List.copyOf(branches);
            Objects.requireNonNull(join, "join");
        }

        public Waiting(List<Branch> branches, String join, Type before) {
            this(branches, join, before, null);
        }
    }

    /** {@code java.lang.Object}: as a link's type, it takes any outcome; as a flow's end, any outcome may end it. */
    public static final Type ANY = Type.of("java.lang.Object");

    /** atchung's failures, which a bound or a stopped child gives as an outcome (chains plan rule 6). */
    public static final List<String> FAILURES = List.of("sibarum.atchung.TimedOut", "sibarum.atchung.Missing",
            "sibarum.atchung.Broken", "sibarum.atchung.Stopped");

    /** The flow module's record a cancelled run's {@link #onCancel()} step takes. */
    public static final Type CANCELLED = Type.of("dev.vexelray.runtime.flow.Flow.Cancelled");

    /** {@code dev.vexelray.runtime.api.Retrigger}, which the model names and does not link. */
    public enum Retrigger { IGNORE, RESTART, QUEUE, MANY }

    public Flow {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(declaring, "declaring");
        Objects.requireNonNull(trigger, "trigger");
        ends = List.copyOf(ends);
        links = List.copyOf(links);
        Objects.requireNonNull(where, "where");
        also = List.copyOf(also);
    }

    /** Everything that starts a run, in the order declared: one, unless the flow names more. */
    public List<Start> starts() {
        List<Start> all = new java.util.ArrayList<>();
        all.add(new Start(trigger, address));
        all.addAll(also);
        return List.copyOf(all);
    }

    /** Whether a {@code payload} starts a run, at some address or any. */
    public boolean startsOn(Type payload) {
        return starts().stream().anyMatch(s -> s.trigger().equals(payload));
    }

    /** The topic a step's request is published on: the flow's name and the step's, so a trace reads in them. */
    public String topic(Step step) {
        return name + "." + step.name();
    }

    /**
     * Every step the flow runs, in order: each link's alternatives, the step a {@link Wait#DURING} runs for each item of
     * its stream after its wait (flows-first P3), and the step a cancelled run takes. What is placed, named and written
     * is these; a walk over the links alone misses a during's.
     */
    public List<Step> steps() {
        List<Step> all = new java.util.ArrayList<>();
        for (Link l : links) {
            for (Step s : l.alternatives()) {
                all.add(s);
                if (s.waiting() != null && s.waiting().each() != null) {
                    all.add(s.waiting().each());
                }
            }
        }
        if (onCancel != null) {
            all.add(onCancel);
        }
        return all;
    }

    /**
     * One link: the alternatives that may run at this point of the run, at most one of which does.
     *
     * @param alternatives in the order declared; the first link's take the trigger
     */
    public record Link(List<Step> alternatives) {
        public Link {
            alternatives = List.copyOf(alternatives);
            if (alternatives.isEmpty()) {
                throw new IllegalArgumentException("a link has at least one step");
            }
        }

        public static Link of(Step... alternatives) {
            return new Link(List.of(alternatives));
        }
    }

    /**
     * Where a step runs (flows plan §2), which follows from what it touches.
     */
    public enum Place {
        /** Only decides: in the flow's own run, on its coordinator. */
        PURE,
        /** Reads or mutates a state: where that state is owned. */
        OWNER,
        /**
         * A ledger's step (flows plan F6): on the ledger of its state, where the component that takes the ledger's
         * builder builds it, one step at a time with the component's own. What it gives is said through its
         * {@code Out}, which no front end reads, so it may give anything.
         */
        LEDGER,
        /** Slow work: on its job's lane. */
        JOB,
        /** A place the profile contributes ({@link Environment#places()}): the GUI's view or timeline. */
        PROFILE,
        /** A wait, as atchung's: ANY, ALL or NONE over its branches. */
        WAIT
    }

    /** Which wait (chains plan, ruled 2026-11-02). */
    public enum Wait {
        ANY, ALL, NONE,
        /** A stream until an end (flows-first P3): a step for each item of the first branch, until one of the rest. */
        DURING
    }

    /**
     * One step of a flow.
     *
     * @param name    the step's name, as the front end read it (its method's): its topics are named after it, so two
     *                in one flow may not share it
     * @param place   where it runs
     * @param takes   what it takes: the link's type, or the trigger for a step of the first link
     * @param on      for {@link Place#OWNER}, the state it reads or mutates; for {@link Place#LEDGER}, the state of the
     *                ledger it is a step of; for {@link Place#JOB}, the job's class;
     *                for {@link Place#PROFILE}, what it is told on, if anything; {@code null} otherwise
     * @param profile for {@link Place#PROFILE}, the place's name; empty otherwise
     * @param gives   the outcomes it may give, each a type the next link may take; empty for a step that gives none
     * @param waits   for {@link Place#WAIT}, which; {@code null} otherwise
     * @param bound   the bound on this link ({@code within}), or {@code null}
     * @param endless it is said to wait forever ({@code forever()})
     * @param where   the step's call in the builder
     * @param call    the static method it runs, as {@code app.Greeting::worth}, for a decision or a step on an owner;
     *                empty for a job (its {@code run}), or where a front end does not write the wiring
     * @param writes  for {@link Place#OWNER}, whether it writes the state ({@code mutate}, giving the state after) or
     *                only reads it ({@code check})
     * @param waiting for {@link Place#WAIT}, what it waits for, when the front end read it (flows-first P1); a wait
     *                without one is checked and never written
     */
    public record Step(String name, Place place, Type takes, Type on, String profile, List<Type> gives, Wait waits,
                       Duration bound, boolean endless, Where where, String call, boolean writes, Waiting waiting) {

        public Step {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(place, "place");
            Objects.requireNonNull(takes, "takes");
            Objects.requireNonNull(profile, "profile");
            gives = List.copyOf(gives);
            Objects.requireNonNull(where, "where");
            Objects.requireNonNull(call, "call");
            if ((place == Place.OWNER || place == Place.LEDGER || place == Place.JOB) && on == null) {
                throw new IllegalArgumentException(name + ": a step on an owner, a ledger or a job names it");
            }
            if ((place == Place.PURE || place == Place.WAIT) && on != null) {
                throw new IllegalArgumentException(name + ": a decision or a wait runs on nothing");
            }
            if ((place == Place.PROFILE) == profile.isEmpty()) {
                throw new IllegalArgumentException(name + ": a step on a profile place, and only one, names it");
            }
            if ((place == Place.WAIT) != (waits != null)) {
                throw new IllegalArgumentException(name + ": a wait, and only a wait, says which");
            }
            if (writes && place != Place.OWNER) {
                throw new IllegalArgumentException(name + ": only a step on an owner writes");
            }
            if (waiting != null && place != Place.WAIT) {
                throw new IllegalArgumentException(name + ": only a wait waits for branches");
            }
        }

        /** Calling nothing named, writing nothing. */
        public Step(String name, Place place, Type takes, Type on, String profile, List<Type> gives, Wait waits,
                    Duration bound, boolean endless, Where where) {
            this(name, place, takes, on, profile, gives, waits, bound, endless, where, "", false, null);
        }

        /** A pure decision. */
        public static Step decide(String name, Type takes, Type... gives) {
            return new Step(name, Place.PURE, takes, null, "", List.of(gives), null, null, false, Where.named(name));
        }

        /** A step that writes the state {@code state}, where it is owned. */
        public static Step mutate(String name, Type state, Type takes, Type... gives) {
            return new Step(name, Place.OWNER, takes, state, "", List.of(gives), null, null, false,
                    Where.named(name), "", true, null);
        }

        /** A step that reads the state {@code state}, where it is owned, and decides. */
        public static Step check(String name, Type state, Type takes, Type... gives) {
            return new Step(name, Place.OWNER, takes, state, "", List.of(gives), null, null, false,
                    Where.named(name));
        }

        /**
         * A step of the ledger of {@code state} (flows plan F6), run where the ledger is: it may give anything, said
         * through its {@code Out}.
         */
        public static Step ledger(String name, Type state, Type takes) {
            return new Step(name, Place.LEDGER, takes, state, "", List.of(ANY), null, null, false, Where.named(name));
        }

        /** The job {@code job}, run on what the step takes. */
        public static Step work(String name, Type job, Type takes, Type... gives) {
            return new Step(name, Place.JOB, takes, job, "", List.of(gives), null, null, false, Where.named(name));
        }

        /**
         * A step told on {@code on} where the profile drives views ({@link Environment#VIEW}, flows plan F3): it gives
         * nothing, so nothing waits on it.
         */
        public static Step tell(String name, Type on, Type takes) {
            return new Step(name, Place.PROFILE, takes, on, Environment.VIEW, List.of(), null, null, false,
                    Where.named(name));
        }

        /**
         * A step that reads {@code on} where the profile drives views ({@link Environment#READ}, flows-first FFQ5): it
         * runs in the view's tick and answers at once with what it gives, so the run goes on with that.
         */
        public static Step read(String name, Type on, Type takes, Type... gives) {
            return new Step(name, Place.PROFILE, takes, on, Environment.READ, List.of(gives), null, null, false,
                    Where.named(name));
        }

        /**
         * A step played on {@code on} on the profile's timeline ({@link Environment#TIMELINE_PLACE}, flows plan F4):
         * it gives what it takes, once its motion has settled.
         */
        public static Step play(String name, Type on, Type takes) {
            return new Step(name, Place.PROFILE, takes, on, Environment.TIMELINE_PLACE, List.of(takes), null, null,
                    false, Where.named(name));
        }

        /** A step on the profile's place {@code profile}. */
        public static Step at(String profile, String name, Type takes, Type... gives) {
            return new Step(name, Place.PROFILE, takes, null, profile, List.of(gives), null, null, false,
                    Where.named(name));
        }

        /** A wait, giving what its branches arrive with. */
        public static Step waiting(Wait wait, String name, Type takes, Type... gives) {
            return new Step(name, Place.WAIT, takes, null, "", List.of(gives), wait, null, false, Where.named(name));
        }

        /**
         * A wait over {@code waiting}'s branches (flows-first P1), taking any outcome before it, giving what each branch
         * arrives as, or for an ALL, the record its join makes.
         *
         * @param joined for an ALL, the record its arrivals are joined into; ignored otherwise
         */
        public static Step waiting(Wait wait, String name, Waiting waiting, Type joined) {
            List<Type> gives = new java.util.ArrayList<>();
            if (wait == Wait.ALL) {
                gives.add(joined);
            } else if (wait == Wait.NONE) {
                gives.add(waiting.before() != null ? waiting.before() : Type.of("sibarum.atchung.Quiet"));
            } else {
                // A during goes on only with an end: its stream, branch 0, is its step's, not the next link's.
                List<Branch> on = wait == Wait.DURING && !waiting.branches().isEmpty()
                        ? waiting.branches().subList(1, waiting.branches().size()) : waiting.branches();
                for (Branch b : on) {
                    if (!gives.contains(b.arrives())) {
                        gives.add(b.arrives());
                    }
                }
            }
            return new Step(name, Place.WAIT, ANY, null, "", gives, wait, null, false, Where.named(name), "", false,
                    waiting);
        }

        /** This step, its link bounded. */
        public Step within(Duration bound) {
            return new Step(name, place, takes, on, profile, gives, waits, bound, endless, where, call, writes, waiting);
        }

        /**
         * This wait, its window closed by a message on {@code before}'s edge rather than a time ({@code before(...)}):
         * for a NONE, it then gives that message rather than {@code Quiet}.
         */
        public Step closedBy(Type before) {
            if (waiting == null) {
                throw new IllegalStateException(name + ": only a wait that names its branches is closed by a message");
            }
            List<Type> g = waits == Wait.NONE ? List.of(before) : gives;
            return new Step(name, place, takes, on, profile, g, waits, bound, endless, where, call, writes,
                    new Waiting(waiting.branches(), waiting.join(), before));
        }

        /** This step, said to wait forever. */
        public Step forever() {
            return new Step(name, place, takes, on, profile, gives, waits, bound, true, where, call, writes, waiting);
        }

        /** This step, giving {@code gives}: what a front end reads of a step whose place alone does not say. */
        public Step giving(List<Type> gives) {
            return new Step(name, place, takes, on, profile, gives, waits, bound, endless, where, call, writes, waiting);
        }

        /** This step, running {@code call}. */
        public Step calling(String call) {
            return new Step(name, place, takes, on, profile, gives, waits, bound, endless, where, call, writes, waiting);
        }

        /** This step, said to come from {@code where}. */
        public Step at(Where where) {
            return new Step(name, place, takes, on, profile, gives, waits, bound, endless, where, call, writes, waiting);
        }

        /** Whether its link has a bound of its own, or is said to need none. */
        public boolean bounded() {
            return bound != null || endless;
        }
    }

    /** Builds a flow a link at a time: what a front end, or a test, writes. */
    public static Builder on(String name, Type declaring, Type trigger) {
        return new Builder(name, declaring, trigger);
    }

    /** Builds a flow in the order the builder's calls were read. */
    public static final class Builder {
        private final String name;
        private final Type declaring;
        private final Type trigger;
        private final java.util.ArrayList<Link> links = new java.util.ArrayList<>();
        private List<Type> ends = List.of(ANY);
        private Retrigger retrigger;
        private int queue;
        private Duration bound;
        private Step onCancel;
        private boolean daemon;
        private Where where;
        private Address address;
        private final java.util.ArrayList<Start> also = new java.util.ArrayList<>();

        private Builder(String name, Type declaring, Type trigger) {
            this.name = name;
            this.declaring = declaring;
            this.trigger = trigger;
            this.where = Where.named(declaring.simple() + "." + name);
        }

        /** A link of these alternatives. */
        public Builder then(Step... alternatives) {
            links.add(Link.of(alternatives));
            return this;
        }

        /** What a run may end with. */
        public Builder ends(Type... ends) {
            this.ends = List.of(ends);
            return this;
        }

        public Builder retrigger(Retrigger retrigger) {
            this.retrigger = retrigger;
            return this;
        }

        /** {@link Retrigger#QUEUE}, holding at most {@code atMost}. */
        public Builder queue(int atMost) {
            this.retrigger = Retrigger.QUEUE;
            this.queue = atMost;
            return this;
        }

        public Builder runWithin(Duration bound) {
            this.bound = bound;
            return this;
        }

        public Builder onCancel(Step step) {
            this.onCancel = step;
            return this;
        }

        /** Start runs only on the trigger that names {@code value}, read by its {@code accessor}. */
        public Builder address(String value, String accessor) {
            this.address = new Address(value, accessor);
            return this;
        }

        /** Start runs on {@code trigger} too, at {@code address}, or on every one when it is {@code null}. */
        public Builder orOn(Type trigger, Address address) {
            also.add(new Start(trigger, address));
            return this;
        }

        /** Apply the retrigger policy to each of the triggers' addresses apart (flows-first P1). */
        public Builder keyedByAddress() {
            if (address == null || also.stream().anyMatch(s -> s.address() == null)) {
                throw new IllegalStateException(name + ": a flow is keyed by the address its trigger starts on, and"
                        + " names none");
            }
            this.address = address.keyedByIt();
            also.replaceAll(s -> new Start(s.trigger(), s.address().keyedByIt()));
            return this;
        }

        public Builder daemon() {
            this.daemon = true;
            return this;
        }

        public Builder at(Where where) {
            this.where = where;
            return this;
        }

        public Flow build() {
            return new Flow(name, declaring, trigger, ends, retrigger, queue, links, bound, onCancel, daemon, where,
                    address, also);
        }
    }
}

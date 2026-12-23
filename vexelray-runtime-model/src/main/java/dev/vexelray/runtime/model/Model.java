package dev.vexelray.runtime.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One runtime's program as plain data (clean-slate plan §2.10): the environment it runs in, its parts, its channels,
 * and what the front end knows about its value types.
 *
 * <p><b>A whole-program view, and it says so.</b> {@link #complete()} is whether every part the runtime has is here:
 * true when the compilation holds the runtime's entry, which names its starters, so a type nothing provides is an
 * error. A library compiled with no entry is allowed to need things another module's recipe supplies, so the checks
 * that need the whole program (a part nothing provides, a read with no writer, a reply nobody hears) are asked only of
 * a complete model, and only a complete model gets a {@link Plan}.
 *
 * <p>The order of {@link #parts()} is the order the front end met them in, and is the tie-break wherever the program
 * does not decide an order itself.
 *
 * @param environment what the kind of executable contributes
 * @param parts       every live part
 * @param channels    every declared channel
 * @param values      what is known about value types; a type with none is shareable, not main-thread, not portable
 * @param complete    whether this is the whole runtime
 * @param spawns      the runtimes it spawns ({@code @Spawn}, clean-slate plan R5), each with its surface
 * @param spawned     it runs only as one another spawns ({@code @VexelRuntime(spawned = true)}): what it reads and
 *                    nothing in it owns, and the replies nothing in it hears, are its parent's, checked there
 * @param build       what it was built from, as the front end read it (clean-slate plan Q6), or {@code null} when the
 *                    build did not say: the generated wiring then leaves {@code Wiring.build()} unknown
 * @param ends        its accept and connect ends ({@code @Accept}, {@code @Connect}, clean-slate plan Q23)
 * @param flows       its flows (flows plan §5), each read from a {@code @Flows} class
 */
public record Model(Environment environment, List<Part> parts, List<Channel> channels, List<Value> values,
                    boolean complete, List<Spawn> spawns, boolean spawned, Build build, List<End> ends,
                    List<Flow> flows) {

    /** With no flow. */
    public Model(Environment environment, List<Part> parts, List<Channel> channels, List<Value> values,
                 boolean complete, List<Spawn> spawns, boolean spawned, Build build, List<End> ends) {
        this(environment, parts, channels, values, complete, spawns, spawned, build, ends, List.of());
    }

    public Model {
        Objects.requireNonNull(environment, "environment");
        parts = List.copyOf(parts);
        channels = List.copyOf(channels);
        values = List.copyOf(values);
        spawns = List.copyOf(spawns);
        ends = List.copyOf(ends);
        flows = List.copyOf(flows);
    }

    /** With no accept or connect end. */
    public Model(Environment environment, List<Part> parts, List<Channel> channels, List<Value> values,
                 boolean complete, List<Spawn> spawns, boolean spawned, Build build) {
        this(environment, parts, channels, values, complete, spawns, spawned, build, List.of());
    }

    /**
     * An accept or connect end (clean-slate plan Q23, ruled A): a link to peers built apart, so what it carries is
     * matched when they connect, not here. Each side is checked here only against its own runtime.
     *
     * @param accept   an accept end, which listens; else a connect end
     * @param name     the end's name
     * @param to       for a connect end, the accept end it expects, or empty for any
     * @param over     the default address's transport, as {@code -link}'s {@code Link.Transport} names it
     * @param required for a connect end, whether its runtime needs it to start
     * @param many     for a connect end, whether it is one link to each of several addresses, chosen at launch, each a
     *                 peer as an accept end's is (Q24)
     * @param open     for an accept end, whether it listens from the start; else a daemon opens it (Q25)
     * @param outbox   how many edges each link queues
     * @param up       what is carried to the accept end: for an accept end, what its daemons hear with a {@code Peer};
     *                 for a connect end, its {@code up}
     * @param down     what is carried from the accept end: for an accept end, what its daemons' {@code PeerSender}s
     *                 send; for a connect end, its {@code down}
     * @param codecs   each payload carried by the expression naming its intrabuf codec; one with none is not an
     *                 intrabuf record
     * @param where    the annotation
     */
    public record End(boolean accept, String name, String to, String over, boolean required, boolean many, boolean open,
                      int outbox, List<Type> up, List<Type> down, Map<Type, String> codecs, Where where) {

        public End {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(to, "to");
            Objects.requireNonNull(over, "over");
            up = List.copyOf(up);
            down = List.copyOf(down);
            codecs = Map.copyOf(codecs);
            Objects.requireNonNull(where, "where");
        }

        /** {@code @Accept} or {@code @Connect}, as an error names it. */
        public String kind() {
            return accept ? "@Accept " + name : "@Connect " + name;
        }

        /**
         * Whether its messages name a peer: an accept end's, and a connect end's declared many. A daemon hears them with
         * the {@code Peer} and sends them with a {@code PeerSender}.
         */
        public boolean peered() {
            return accept || many;
        }

        /** Whether this end carries {@code payload} into its runtime: up into an accept end, down into a connect end. */
        public boolean bringsIn(Type payload) {
            return (accept ? up : down).contains(payload);
        }

        /** Whether this end carries {@code payload} out of its runtime. */
        public boolean takesOut(Type payload) {
            return (accept ? down : up).contains(payload);
        }
    }

    /** The ends whose messages name a peer, and that bring {@code payload} in. */
    public List<End> peersBringing(Type payload) {
        return ends.stream().filter(e -> e.peered() && e.bringsIn(payload)).toList();
    }

    /** The ends whose messages name a peer, and that take {@code payload} out. */
    public List<End> peersTaking(Type payload) {
        return ends.stream().filter(e -> e.peered() && e.takesOut(payload)).toList();
    }

    /** Built from what it did not say. */
    public Model(Environment environment, List<Part> parts, List<Channel> channels, List<Value> values,
                 boolean complete, List<Spawn> spawns, boolean spawned) {
        this(environment, parts, channels, values, complete, spawns, spawned, null);
    }

    /** A runtime that is not only spawned. */
    public Model(Environment environment, List<Part> parts, List<Channel> channels, List<Value> values,
                 boolean complete, List<Spawn> spawns) {
        this(environment, parts, channels, values, complete, spawns, false);
    }

    /** A runtime that spawns nothing. */
    public Model(Environment environment, List<Part> parts, List<Channel> channels, List<Value> values,
                 boolean complete) {
        this(environment, parts, channels, values, complete, List.of());
    }

    /**
     * A runtime this one spawns ({@code @Spawn}): the child's entry, its generated wiring, and what its parts send and
     * hear, read from the wiring's {@code @Surface}.
     *
     * @param name     the link's name: {@code @Spawn(name)}, or the child's runtime name
     * @param entry    the child's entry class
     * @param wiring   the child's generated wiring, by canonical name
     * @param required whether the parent needs it (Q14)
     * @param over     the transport, as {@code -link}'s {@code Link.Transport} names it
     * @param surface  what the child's parts send and hear
     * @param codecs   each payload of the child's surface by the expression naming its intrabuf codec; one with none is
     *                 not an intrabuf record
     * @param where    the {@code @Spawn}
     * @param in       where it runs, as {@code -link}'s {@code Link.In} names it: {@code SAME_PROCESS} or
     *                 {@code CHILD_PROCESS}
     * @param restarts how many times a child process that fails is started again
     * @param count    how many to run, as declared (clean-slate plan Q22): 1 is one child; any other count makes it
     *                 counted, its instances named {@code <name>-<i>} and their number set at launch by a setting
     */
    public record Spawn(String name, Type entry, String wiring, boolean required, String over, Surface surface,
                        Map<Type, String> codecs, Where where, String in, int restarts, int count) {

        public static final String SAME_PROCESS = "SAME_PROCESS";
        public static final String CHILD_PROCESS = "CHILD_PROCESS";

        /** In the parent's JVM, not restarted. */
        public Spawn(String name, Type entry, String wiring, boolean required, String over, Surface surface,
                     Map<Type, String> codecs, Where where) {
            this(name, entry, wiring, required, over, surface, codecs, where, SAME_PROCESS, 0, 1);
        }

        /** Declared single. */
        public Spawn(String name, Type entry, String wiring, boolean required, String over, Surface surface,
                     Map<Type, String> codecs, Where where, String in, int restarts) {
            this(name, entry, wiring, required, over, surface, codecs, where, in, restarts, 1);
        }

        public Spawn {
            Objects.requireNonNull(in, "in");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(entry, "entry");
            Objects.requireNonNull(wiring, "wiring");
            Objects.requireNonNull(over, "over");
            Objects.requireNonNull(surface, "surface");
            codecs = Map.copyOf(codecs);
            Objects.requireNonNull(where, "where");
        }

        /** Required, over the in-VM transport, named by the child's runtime name. */
        public static Spawn of(Type entry, String wiring, Surface surface, Map<Type, String> codecs) {
            return new Spawn(surface.runtime(), entry, wiring, true, "LOCAL", surface, codecs,
                    Where.named("@Spawn(" + entry.simple() + ")"));
        }

        /** This spawn, run as a child process over {@code over}, restarted up to {@code restarts} times. */
        public Spawn asProcess(String over, int restarts) {
            return new Spawn(name, entry, wiring, required, over, surface, codecs, where, CHILD_PROCESS, restarts, count);
        }

        public boolean childProcess() {
            return in.equals(CHILD_PROCESS);
        }

        /** This spawn, declared {@code count} times. */
        public Spawn counted(int count) {
            return new Spawn(name, entry, wiring, required, over, surface, codecs, where, in, restarts, count);
        }

        /** Whether it may run more than once: declared with a count other than 1 (Q22). */
        public boolean isCounted() {
            return count != 1;
        }
    }

    public static Builder in(Environment environment) {
        return new Builder(environment);
    }

    /** Run the runtime's checks, and plan the construction if the model is complete and nothing failed. */
    public Outcome check() {
        return check(List.of());
    }

    /**
     * Run the runtime's checks, then {@code rules} (a profile's own), and plan the construction if the model is complete
     * and nothing failed. A profile's rules run whatever the runtime's found: a rule can only add refusals.
     */
    public Outcome check(List<Rule> rules) {
        List<Problem> problems = new ArrayList<>();
        new Resolution(this, problems::add).run();
        new Network(this, problems::add).run();
        new Flows(this, problems::add).run();
        for (Rule r : rules) {
            r.check(this, problems::add);
        }
        Plan plan = null;
        if (complete && problems.stream().noneMatch(Problem::error)) {
            plan = new Planner(this, problems::add).run();
        }
        return new Outcome(problems, problems.stream().anyMatch(Problem::error) ? null : plan);
    }

    // --- lookups the checks share ------------------------------------------------------------------------------

    /** What is known about {@code type}, or {@code null}. */
    public Value value(Type type) {
        for (Value v : values) {
            if (v.type().equals(type)) {
                return v;
            }
        }
        return null;
    }

    /** Every channel declared for {@code payload}: one, when the program is right. */
    public List<Channel> channelsOf(Type payload) {
        List<Channel> out = new ArrayList<>();
        for (Channel c : channels) {
            if (c.payload().equals(payload)) {
                out.add(c);
            }
        }
        return out;
    }

    /** The one channel of {@code payload}, or {@code null} when there is none or several. */
    public Channel channel(Type payload) {
        List<Channel> found = channelsOf(payload);
        return found.size() == 1 ? found.get(0) : null;
    }

    /** The part built as {@code type}: a component, job or daemon whose class it is, or {@code null}. */
    public Part partOfClass(Type type) {
        for (Part p : parts) {
            if (!(p instanceof Part.Provider) && p.type().equals(type)) {
                return p;
            }
        }
        return null;
    }

    public <P extends Part> List<P> parts(Class<P> kind) {
        List<P> out = new ArrayList<>();
        for (Part p : parts) {
            if (kind.isInstance(p)) {
                out.add(kind.cast(p));
            }
        }
        return out;
    }

    /**
     * What the checks found, and the construction plan when there is one.
     *
     * @param problems every error and note, in the order found
     * @param plan     the plan, or {@code null} when the model is incomplete or anything failed
     */
    public record Outcome(List<Problem> problems, Plan plan) {

        public Outcome {
            problems = List.copyOf(problems);
        }

        public boolean failed() {
            return problems.stream().anyMatch(Problem::error);
        }

        public List<Problem> errors() {
            return problems.stream().filter(Problem::error).toList();
        }

        public List<Problem> notes() {
            return problems.stream().filter(p -> !p.error()).toList();
        }
    }

    /** Builds a model a part at a time, in the order met: what a front end, or a test, writes. */
    public static final class Builder {
        private final Environment environment;
        private final List<Part> parts = new ArrayList<>();
        private final List<Channel> channels = new ArrayList<>();
        private final List<Value> values = new ArrayList<>();
        private final List<Spawn> spawns = new ArrayList<>();
        private final List<End> ends = new ArrayList<>();
        private final List<Flow> flows = new ArrayList<>();
        private boolean complete = true;
        private boolean spawned;
        private Build build;

        private Builder(Environment environment) {
            this.environment = Objects.requireNonNull(environment, "environment");
        }

        public Builder part(Part part) {
            parts.add(Objects.requireNonNull(part, "part"));
            return this;
        }

        public Builder channel(Channel channel) {
            channels.add(Objects.requireNonNull(channel, "channel"));
            return this;
        }

        public Builder value(Value value) {
            values.add(Objects.requireNonNull(value, "value"));
            return this;
        }

        /** A runtime this one spawns. */
        public Builder spawn(Spawn spawn) {
            spawns.add(Objects.requireNonNull(spawn, "spawn"));
            return this;
        }

        /** An accept or connect end. */
        public Builder end(End end) {
            ends.add(Objects.requireNonNull(end, "end"));
            return this;
        }

        /** A flow. */
        public Builder flow(Flow flow) {
            flows.add(Objects.requireNonNull(flow, "flow"));
            return this;
        }

        /** A runtime that runs only as one another spawns. */
        public Builder spawned() {
            spawned = true;
            return this;
        }

        /** What it was built from. */
        public Builder build(Build build) {
            this.build = build;
            return this;
        }

        /** A library compiled with no entry: allowed to need what another module supplies. */
        public Builder library() {
            complete = false;
            return this;
        }

        public Model build() {
            return new Model(environment, parts, channels, values, complete, spawns, spawned, build, ends, flows);
        }
    }
}

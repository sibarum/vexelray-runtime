package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Live;
import dev.vexelray.runtime.api.Owned;
import dev.vexelray.runtime.api.Stability;
import sibarum.atchung.Sender;
import sibarum.atchung.Subscriber;
import sibarum.atchung.Topic;
import sibarum.probe.Cause;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * One part's bindings: the states it reads ({@link Live}), owns ({@link Owned}) and derives ({@code @Derive}), and the
 * hooks on them ({@code @Changed}), flushed at the end of each of the part's batches (bindings plan §2, B0).
 *
 * <p>What the generated wiring calls, as it calls {@link Inboxes} or {@link Daemons}: {@link #daemon} or
 * {@link #component} once for the part, then {@link #live}, {@link #owned} and {@link #derive} for what the part takes
 * and declares, in an order where each derivation's inputs come before it, then {@link #onChanged} per hook. A
 * hand-written wiring makes the same calls. An application does not.
 *
 * <h2>A batch's end</h2>
 *
 * <p>The part's owner calls {@link #flush} when a batch ends: a daemon after each drain of its mailbox, the logic lane
 * after each tick that ran to quiescence. A flush, on the part's own thread:
 * <ol>
 *   <li>takes each input's newest delivered value, so handlers in the batch read the value as it stood when the batch
 *       began, and the derivations read what the batch delivered;</li>
 *   <li>notes each owned value written since the last flush;</li>
 *   <li>runs each derivation with a changed input, in registration order, which is the order of its inputs;</li>
 *   <li>publishes each owned and derived value that differs ({@code equals}) from what it last published;</li>
 *   <li>runs the {@code @Changed} hooks of every value that changed, in registration order.</li>
 * </ol>
 * A hook that writes an owned value asks the owner for another batch ({@code again}), whose flush publishes it. That is
 * how a feedback loop runs: one batch at a time, paced as the owner paces its batches.
 *
 * <p>There is no clock here (bindings plan §3): a binding is as prompt as its part's batches, and no more.
 *
 * <h2>What a change is</h2>
 *
 * <p>A value has changed when it is not {@code equals} to the one before, which is what a record means by equal
 * (bindings plan BQ6). A state declared {@code @Bindable(identity = true)} is compared by identity ({@code ==})
 * instead: cheap for a large value, and right for one rebuilt only when it changes. The wiring passes
 * {@link Change#IDENTITY} for such a state to every {@link #live}, {@link #owned} and {@link #derive} of it, so its
 * writer and its readers compare alike.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Bindings {

    /** How a value is compared with the one before it, to say whether it changed (bindings plan BQ6). */
    public enum Change {
        /** {@code equals}: the default. */
        EQUALS,
        /** {@code ==}: for a state declared {@code @Bindable(identity = true)}. */
        IDENTITY;

        boolean same(Object a, Object b) {
            return this == IDENTITY ? a == b : Objects.equals(a, b);
        }
    }

    /** How a part hears a topic and sends on one: its mailboxes and senders, on whatever lane it lives. */
    public interface Wires {
        <T> void hear(String mailbox, Topic<T> topic, Subscriber<T> subscriber);

        <T> Sender<T> sender(Topic<T> topic);
    }

    private final String part;
    private final BindingGraph graph;
    private final Wires wires;
    private final Runnable again;
    private final List<Node<?>> nodes = new ArrayList<>();
    private final List<Node<?>> changed = new ArrayList<>();
    /** Told of each value this part publishes, for parts flushed in the same pass (the logic lane's). */
    private Local local;
    private boolean flushing;
    private boolean writtenWhileFlushing;
    /** Counts writes, so a derivation knows which of its changed inputs was written last, and takes its cause. */
    private long writes;

    /**
     * The bindings of the part named {@code part}: {@code wires} for its mailboxes and senders, {@code again} to ask its
     * owner for another batch. Use {@link #daemon} or {@link #component}, which supply both.
     */
    public Bindings(String part, BindingGraph graph, Wires wires, Runnable again) {
        this.part = Objects.requireNonNull(part, "part");
        this.graph = Objects.requireNonNull(graph, "graph");
        this.wires = Objects.requireNonNull(wires, "wires");
        this.again = Objects.requireNonNull(again, "again");
    }

    /** The bindings of a daemon, flushed after each of its batches. One per daemon. */
    public static Bindings daemon(Host host, Daemons.Daemon daemon) {
        return host.daemons().bindings(daemon, host.bindingGraph());
    }

    /** The bindings of a component on the logic lane, flushed after each tick. One per component. */
    public static Bindings component(Host host, String component, String lane) {
        return host.bindings(component, lane);
    }

    /** The part's name. */
    public String part() {
        return part;
    }

    /** What a part flushed in one pass with others hands them as it publishes. */
    interface Local {
        <T> void published(Topic<T> topic, T value);
    }

    /** Hand each value this part publishes to {@code local} too. The logic lane's, for its components. */
    void local(Local local) {
        this.local = local;
    }

    /**
     * Take {@code value} for {@code topic} as if its mailbox had delivered it: what another part flushed earlier in the
     * same pass published. The bus still delivers it later, equal, and changes nothing.
     */
    <T> void offer(Topic<T> topic, T value) {
        for (Node<?> n : nodes) {
            if (n instanceof Input<?> in && in.topic.name().equals(topic.name())) {
                @SuppressWarnings("unchecked")
                Input<T> typed = (Input<T>) in;
                typed.on(value);
            }
        }
    }

    /** The names of the topics this part reads. */
    java.util.Set<String> reads() {
        java.util.Set<String> s = new java.util.HashSet<>();
        for (Node<?> n : nodes) {
            if (n instanceof Input<?>) {
                s.add(n.topic.name());
            }
        }
        return s;
    }

    /** The names of the topics this part owns or derives. */
    java.util.Set<String> writes() {
        java.util.Set<String> s = new java.util.HashSet<>();
        for (Node<?> n : nodes) {
            if (!(n instanceof Input<?>)) {
                s.add(n.topic.name());
            }
        }
        return s;
    }

    /**
     * {@code parts} in an order where a part comes after every part whose state it reads, as far as their reads allow;
     * a cycle through owned writes (a feedback loop, which is allowed) keeps the order the parts were made in.
     */
    static List<Bindings> inOrder(List<Bindings> parts) {
        List<Bindings> left = new ArrayList<>(parts);
        List<Bindings> order = new ArrayList<>(parts.size());
        while (!left.isEmpty()) {
            Bindings next = null;
            for (Bindings p : left) {
                java.util.Set<String> reads = p.reads();
                boolean waits = false;
                for (Bindings q : left) {
                    if (q != p && !java.util.Collections.disjoint(q.writes(), reads)) {
                        waits = true;
                        break;
                    }
                }
                if (!waits) {
                    next = p;
                    break;
                }
            }
            if (next == null) {
                next = left.get(0);
            }
            left.remove(next);
            order.add(next);
        }
        return order;
    }

    // ---- what the wiring declares ---------------------------------------------------------------------------------

    /**
     * A {@link Live} of {@code topic}, holding {@code initial} until a value is delivered: a mailbox on the part,
     * {@code <part>#live:<topic>}.
     */
    public <T> Live<T> live(Topic<T> topic, T initial) {
        return live(topic, initial, Change.EQUALS);
    }

    /** A {@link Live} of {@code topic}, its changes told by {@code change}. */
    public <T> Live<T> live(Topic<T> topic, T initial, Change change) {
        Input<T> in = new Input<>(state(topic), initial, change);
        wires.hear(part + "#live:" + topic.name(), topic, in);
        graph.reads(topic, part);
        nodes.add(in);
        return in;
    }

    /**
     * The {@link Owned} of {@code topic}, holding {@code initial}, published on {@code topic}.
     *
     * @throws IllegalStateException when another part owns {@code topic}
     */
    public <T> Owned<T> owned(Topic<T> topic, T initial) {
        return owned(topic, initial, Change.EQUALS);
    }

    /** The {@link Owned} of {@code topic}, its changes told by {@code change}. */
    public <T> Owned<T> owned(Topic<T> topic, T initial, Change change) {
        graph.own(state(topic), part);
        Own<T> own = new Own<>(topic, initial, change, wires.sender(topic));
        nodes.add(own);
        return own;
    }

    /**
     * A derivation: {@code body} over {@code inputs}, published on {@code topic}. {@code initial} is the topic's type's
     * {@code INITIAL}, what readers hold until it publishes; {@code body} runs once now, so the value is defined from
     * the start, and is published at the first flush if it differs from {@code initial}.
     *
     * @throws IllegalArgumentException when an input is not one of this part's
     * @throws IllegalStateException    when another part owns {@code topic}
     */
    public <T> Live<T> derive(Topic<T> topic, T initial, Supplier<T> body, Live<?>... inputs) {
        return derive(topic, initial, Change.EQUALS, body, inputs);
    }

    /** A derivation whose changes are told by {@code change}. */
    public <T> Live<T> derive(Topic<T> topic, T initial, Change change, Supplier<T> body, Live<?>... inputs) {
        Objects.requireNonNull(body, "body");
        List<Node<?>> in = new ArrayList<>(inputs.length);
        List<Topic<?>> from = new ArrayList<>(inputs.length);
        for (Live<?> l : inputs) {
            if (!(l instanceof Node<?> n) || !nodes.contains(n)) {
                throw new IllegalArgumentException(part + "'s derivation of " + topic.name() + " takes an input that is"
                        + " not one of " + part + "'s own: a derivation reads what its part reads");
            }
            in.add(n);
            from.add(n.topic);
        }
        graph.own(state(topic), part + " (derived)");
        graph.derives(topic, from);
        Derived<T> d = new Derived<>(topic, initial, change, body, in, wires.sender(topic));
        nodes.add(d);
        return d;
    }

    /** A {@code @Changed} hook with the new value only. */
    public <T> void onChanged(Live<T> value, Consumer<? super T> hook) {
        Objects.requireNonNull(hook, "hook");
        onChanged(value, (before, now) -> hook.accept(now));
    }

    /** A {@code @Changed} hook with the value before and after. */
    public <T> void onChanged(Live<T> value, BiConsumer<? super T, ? super T> hook) {
        Objects.requireNonNull(hook, "hook");
        if (!(value instanceof Node<T> n) || !nodes.contains(n)) {
            throw new IllegalArgumentException(part + "'s @Changed hook is on a value that is not one of its own");
        }
        n.hooks.add(hook);
    }

    // ---- the batch's end ------------------------------------------------------------------------------------------

    /**
     * End the part's batch: inputs taken, derivations run, changes published, hooks run. On the part's own thread.
     * Reentrant calls (a hook that ends up here) return at once. Whatever a derivation or a hook throws propagates, and
     * the owner treats it as it treats a delivery that throws.
     */
    public void flush() {
        if (flushing) {
            return;
        }
        flushing = true;
        writtenWhileFlushing = false;
        try {
            changed.clear();
            for (Node<?> n : nodes) {
                if (n.settle()) {
                    changed.add(n);
                }
            }
            for (Node<?> n : nodes) {
                long previous = Cause.enter(n.cause == Cause.NONE ? Cause.current() : n.cause);
                try {
                    n.publish();
                } finally {
                    Cause.exit(previous);
                }
            }
            for (Node<?> n : changed) {
                long previous = Cause.enter(n.cause == Cause.NONE ? Cause.current() : n.cause);
                try {
                    n.fire();
                } finally {
                    Cause.exit(previous);
                }
            }
        } finally {
            changed.clear();
            flushing = false;
        }
        if (writtenWhileFlushing) {
            again.run();
        }
    }

    private void written() {
        if (flushing) {
            writtenWhileFlushing = true;
        }
    }

    private static <T> Topic<T> state(Topic<T> topic) {
        Objects.requireNonNull(topic, "topic");
        if (topic.kind() != Topic.Kind.STATE) {
            throw new IllegalArgumentException(topic.name() + " is an edge topic, and a binding is on state: an edge"
                    + " says what happened, which a part hears with @Subscribe");
        }
        return topic;
    }

    // ---- the values -----------------------------------------------------------------------------------------------

    /** A value in a part's bindings: what it holds, and what it held when the last flush ended. */
    private abstract static sealed class Node<T> implements Live<T> permits Input, Own, Derived {
        final Topic<T> topic;
        final Change change;
        final List<BiConsumer<? super T, ? super T>> hooks = new ArrayList<>();
        T value;
        /** The value when the last flush ended, for change detection and a hook's {@code before}. */
        T seen;
        T before;
        /**
         * The cause of the write that last changed it: a delivery's, an owner's {@code set}, or, for a derivation, its
         * input written last. Its publish and its hooks are done in it, so what a mutation's bindings set off carries
         * the mutation's cause, a flow run's included (flows-first P2), rather than the flush's.
         */
        long cause = Cause.NONE;
        /** When, by the bindings' count of writes, so a derivation can tell which input was written last. */
        long at;

        void wrote(long cause, long at) {
            this.cause = cause;
            this.at = at;
        }

        Node(Topic<T> topic, T initial, Change change) {
            this.topic = topic;
            this.change = Objects.requireNonNull(change, "change");
            this.value = Objects.requireNonNull(initial, () -> topic.name() + "'s initial value");
            this.seen = value;
        }

        @Override
        public T get() {
            return value;
        }

        /** Bring the value up to date for this flush; whether it changed since the last. */
        abstract boolean settle();

        /** Publish the value if this node publishes and it differs from what it last published. */
        void publish() {
        }

        final boolean changedSinceSeen() {
            if (change.same(value, seen)) {
                return false;
            }
            before = seen;
            seen = value;
            return true;
        }

        final void fire() {
            T b = before;
            T now = value;
            before = null;
            for (BiConsumer<? super T, ? super T> h : hooks) {
                h.accept(b, now);
            }
        }

        boolean changedThisFlush(List<Node<?>> changed) {
            return changed.contains(this);
        }

        @Override
        public String toString() {
            return getClass().getSimpleName().toLowerCase() + " " + topic.name() + " = " + value;
        }
    }

    /** A {@link Live}: fed by its mailbox, taken at the flush. */
    private final class Input<T> extends Node<T> implements Subscriber<T> {
        private T delivered;
        private long deliveredCause;
        private long deliveredAt;

        Input(Topic<T> topic, T initial, Change change) {
            super(topic, initial, change);
        }

        @Override
        public void on(T event) {
            delivered = Objects.requireNonNull(event, "event");
            deliveredCause = Cause.current();   // the delivery's: the cause of the commit that published it
            deliveredAt = ++writes;
        }

        @Override
        boolean settle() {
            if (delivered != null) {
                value = delivered;
                delivered = null;
                wrote(deliveredCause, deliveredAt);
            }
            return changedSinceSeen();
        }
    }

    /** An {@link Owned}: written at once, published at the flush. */
    private final class Own<T> extends Node<T> implements Owned<T> {
        private final Sender<T> out;
        private T published;

        Own(Topic<T> topic, T initial, Change change, Sender<T> out) {
            super(topic, initial, change);
            this.out = out;
            this.published = initial;
        }

        @Override
        public void set(T value) {
            this.value = Objects.requireNonNull(value, () -> part + " wrote null to " + topic.name()
                    + ": a bound value is never null");
            wrote(Cause.current(), ++writes);
            written();
        }

        @Override
        boolean settle() {
            return changedSinceSeen();
        }

        @Override
        void publish() {
            if (!change.same(value, published)) {
                published = value;
                send(out, topic, value);
            }
        }
    }

    private <T> void send(Sender<T> out, Topic<T> topic, T value) {
        out.send(value);
        if (local != null) {
            local.published(topic, value);
        }
    }

    /** A derivation: recomputed when an input changed this flush. */
    private final class Derived<T> extends Node<T> {
        private final Supplier<T> body;
        private final List<Node<?>> inputs;
        private final Sender<T> out;
        private T published;

        Derived(Topic<T> topic, T initial, Change change, Supplier<T> body, List<Node<?>> inputs, Sender<T> out) {
            super(topic, compute(topic, body), change);
            this.body = body;
            this.inputs = List.copyOf(inputs);
            this.out = out;
            this.published = Objects.requireNonNull(initial, () -> topic.name() + "'s initial value");
        }

        private static <T> T compute(Topic<T> topic, Supplier<T> body) {
            return Objects.requireNonNull(body.get(), () -> "the derivation of " + topic.name() + " returned null");
        }

        @Override
        boolean settle() {
            Node<?> last = null;
            for (Node<?> in : inputs) {
                if (in.changedThisFlush(changed) && (last == null || in.at > last.at)) {
                    last = in;
                }
            }
            if (last != null) {
                value = compute(topic, body);
                // Its cause is the one of the input written last: one number, as every row carries, so a value two
                // causes changed in one batch is entered under the later one.
                wrote(last.cause, last.at);
            }
            return changedSinceSeen();
        }

        @Override
        void publish() {
            if (!change.same(value, published)) {
                published = value;
                send(out, topic, value);
            }
        }
    }
}

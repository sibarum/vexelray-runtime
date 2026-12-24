package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.api.Superseded;
import sibarum.atchung.Atchung;
import sibarum.atchung.Backpressure;
import sibarum.atchung.Pump;
import sibarum.atchung.Sender;
import sibarum.atchung.Subscriber;
import sibarum.atchung.Subscription;
import sibarum.atchung.Topic;
import sibarum.probe.Cause;
import sibarum.probe.Log;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * The runtime's daemons: a thread each, a mailbox each, and their part in the lifecycle ({@code @Daemon};
 * {@code components.md} section 14; clean-slate plan §2.4).
 *
 * <p>What the generated wiring calls, as it calls {@link Inboxes} for a component: {@link #daemon} once per
 * {@code @Daemon}, in construction order, then {@link #mailbox} per {@code @Subscribe}, {@link #sender} per
 * {@code Sender} it takes and {@link #hook} per hook method. A hand-written wiring makes the same calls. An application
 * does not.
 *
 * <h2>The life of a daemon</h2>
 *
 * <ol>
 *   <li><b>Declared</b> ({@link #daemon}): a name and a mailbox, atchung's {@link Pump}. What is published to it from
 *       now on waits there.</li>
 *   <li><b>Running</b> ({@link #start}): its thread, {@code vexel-daemon-<name>}, with the daemon flag. It runs what
 *       is handed to it (its hooks), and does not yet deliver.</li>
 *   <li><b>Open</b> ({@link #open}), once the host has fired {@code started}: it drains its mailbox, one delivery at a
 *       time, parked while it is empty. So a {@code started} hook runs before the first delivery, on the same thread.</li>
 *   <li><b>Superseded</b> ({@link #stopping}): every delivery in progress sees {@link Superseded#now()} answer true, and
 *       nothing further is delivered. The thread stays, so the host's {@code stopping} hooks still run on it.</li>
 *   <li><b>Ended</b> ({@link #close}): its thread finishes what it was handed and ends, waited for at most the stop
 *       bound, then interrupted. Anything handed to it after that runs on the caller's thread, since nobody else
 *       touches the daemon any more: that is how a {@code stopped} hook runs.</li>
 * </ol>
 *
 * <p><b>A {@code @MainThread} daemon</b> ({@link #daemon(String, boolean)}) has no thread of its own: the host runs its
 * loop on the main thread ({@link #runOnMain}) and returns when it ends. At most one per runtime (plan §2.3).
 *
 * <h2>Order and supersession</h2>
 *
 * <p><b>In arrival order, across topics</b> (section 14, question 3): a daemon's mailbox is atchung's ordered pump
 * ({@code Atchung.orderedPump()}), so a {@code SetPalette} sent before a {@code Render} is heard first whatever order the
 * two mailboxes were subscribed in, as a component's are (T5.6).
 *
 * <p><b>Superseded by message</b> (section 14, question 1). A delivery's {@link Superseded#now()} answers true when
 * <ul>
 *   <li>a newer message waits on its own topic for the same key, and that topic is a state topic: a state mailbox is
 *       folded by key, so the newer write also replaces any older one still queued;</li>
 *   <li>the stop its subscription names waits: for the delivery's key when the stop topic is keyed, any stop when it
 *       is not ({@link #mailbox(Daemon, String, Topic, Delivery, int, Topic)});</li>
 *   <li>or the close has begun.</li>
 * </ul>
 * An edge never supersedes its own topic's delivery: each edge is work of its own, and waits behind the one running.
 * Each ask is a lock or two on the pump and no allocation (atchung's {@code Pump.hasQueued}).
 *
 * <h2>Pacing</h2>
 *
 * <p>Each daemon has a {@link Pacing} (clean-slate plan Q20): the runtime's shared default ({@link #pacing()}), or its
 * own. A daemon has two parks:
 * <ol>
 *   <li><b>After every batch, a timed park</b> until its next frame, whether the batch emptied the mailbox or hit the
 *       batch limit. What arrives meanwhile waits for that frame.</li>
 *   <li><b>At that frame</b>, if anything is queued it takes the next batch and parks on the timer again; if nothing is,
 *       it <b>parks on its mailbox</b>, and a message wakes it at once.</li>
 * </ol>
 * So a lone message is heard at once, a storm a batch a frame, and two daemons answering each other forever answer once
 * a frame each instead of spinning both threads. A batch is at most {@link Pacing#batch} deliveries; what is left is the
 * next frame's, first. A daemon whose frame is {@link Pacing#BACK_TO_BACK} takes its next batch at once. One whose frame
 * is shorter than a millisecond waits for it awake: a park that short takes 1 to 2 ms.
 *
 * <p>The watchdog asks {@link #stalled()}: a daemon whose batch has run longer than its {@link Pacing#stall}, or that
 * has found work waiting at every frame for longer than its {@link Pacing#busy}, is reported.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Daemons implements AutoCloseable {

    private static final Log LOG = Log.of("runtime.daemons");

    /** How many edges a daemon's mailbox holds by default, as a component's does (section 14, question 3). */
    public static final int CAPACITY = 64;

    /** How long {@link #close} waits for every daemon to end before interrupting what is left. */
    public static final Duration STOP_BOUND = Duration.ofSeconds(5);

    /** The longest a daemon parks between looks at what it was handed. A wake ends the park at once. */
    private static final long PARK_NANOS = TimeUnit.MILLISECONDS.toNanos(250);

    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9._-]*");

    /** A {@code @Subscribe} method on a daemon: the message, and the question it may ask between its steps. */
    @FunctionalInterface
    public interface Delivery<T> {
        void deliver(T message, Superseded superseded);
    }

    private final Atchung bus;
    private final Duration stopBound;
    private final List<Daemon> daemons = new ArrayList<>();
    private Daemon onMain;
    private boolean started;
    private Pacing pacing = Pacing.HEADLESS;

    public Daemons(Atchung bus) {
        this(bus, STOP_BOUND);
    }

    public Daemons(Atchung bus, Duration stopBound) {
        this.bus = Objects.requireNonNull(bus, "bus");
        this.stopBound = Objects.requireNonNull(stopBound, "stopBound");
    }

    /** The runtime's shared pacing: what a daemon declared without its own is paced by. */
    public synchronized Pacing pacing() {
        return pacing;
    }

    /**
     * Set the shared pacing, before any daemon is declared: a host sets it from its settings.
     *
     * @throws IllegalStateException once a daemon is declared
     */
    public synchronized Daemons pacing(Pacing shared) {
        if (!daemons.isEmpty()) {
            throw new IllegalStateException("the shared pacing is set before the daemons are declared, which took it");
        }
        this.pacing = Objects.requireNonNull(shared, "shared");
        return this;
    }

    /** Declare a daemon with a thread of its own. */
    public Daemon daemon(String name) {
        return daemon(name, false);
    }

    /** Declare a daemon, paced by the shared pacing. */
    public Daemon daemon(String name, boolean mainThread) {
        return daemon(name, mainThread, pacing());
    }

    /**
     * Declare a daemon; {@code mainThread} for the one a headless runtime runs on its main thread instead of a thread of
     * its own, {@code pacing} its own (the generated call passes {@code pacing()} with what its {@code @Daemon}
     * changes).
     *
     * @throws IllegalArgumentException for a name that is not one, or taken
     * @throws IllegalStateException    after {@link #start}, or for a second main-thread daemon
     */
    public synchronized Daemon daemon(String name, boolean mainThread, Pacing pacing) {
        Objects.requireNonNull(pacing, "pacing");
        if (started) {
            throw new IllegalStateException("daemon " + name + " declared after the daemons started: daemons are"
                    + " fixed when the wiring is built");
        }
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("a daemon's name is a letter, then letters, digits, '.', '_' or '-': '"
                    + name + "'");
        }
        for (Daemon d : daemons) {
            if (d.name.equals(name)) {
                throw new IllegalArgumentException("two daemons named " + name);
            }
        }
        if (mainThread && onMain != null) {
            throw new IllegalStateException("daemons " + onMain.name + " and " + name + " both want the main thread,"
                    + " and a runtime has one");
        }
        Daemon d = new Daemon(name, bus.orderedPump(), mainThread, pacing);
        daemons.add(d);
        if (mainThread) {
            onMain = d;
        }
        return d;
    }

    /**
     * A mailbox on {@code daemon}: {@code topic} delivered to {@code delivery} on its thread, at most {@code capacity}
     * edges queued. {@code mailbox} is its name in the bus graph, {@code class#method}.
     *
     * <p>A state topic's mailbox is folded by key, and its delivery is superseded by a newer message for the same key.
     *
     * <p>A delivery that throws is a fault, as a component's is: the process-wide policy halts. Except once the daemon
     * is superseded for the close, when it is said once and dropped.
     */
    public <T> void mailbox(Daemon daemon, String mailbox, Topic<T> topic, Delivery<T> delivery, int capacity) {
        mailbox(daemon, mailbox, topic, delivery, capacity, null);
    }

    /**
     * As {@link #mailbox(Daemon, String, Topic, Delivery, int)}, with the stop its {@code @Subscribe(stop = ...)} names:
     * a delivery is also superseded while a {@code stop} waits, for the delivery's key when {@code stop} is keyed.
     * The daemon hears the stop itself, as a mailbox of its own, shared by every mailbox naming the same stop; a stop
     * that arrives with nothing running supersedes nothing, and is dropped.
     *
     * @throws IllegalArgumentException when {@code stop} is keyed and {@code topic} is not, so there is no key to match
     */
    public <T, S> void mailbox(Daemon daemon, String mailbox, Topic<T> topic, Delivery<T> delivery, int capacity,
                               Topic<S> stop) {
        mailbox(daemon, mailbox, topic, delivery, capacity, stop, null);
    }

    /**
     * As {@link #mailbox(Daemon, String, Topic, Delivery, int, Topic)}, taking only messages whose key is in
     * {@code keys}, or every message when it is null: what {@code @Subscribe(key = ...)} on a daemon generates. A
     * message with another key is never queued, so it never wakes the daemon, and a daemon that has had a quiet frame
     * is not held to its next one by a message it would have ignored.
     *
     * @throws IllegalArgumentException when {@code keys} is given and {@code topic} has no key to filter by
     */
    public <T, S> void mailbox(Daemon daemon, String mailbox, Topic<T> topic, Delivery<T> delivery, int capacity,
                               Topic<S> stop, Set<?> keys) {
        Objects.requireNonNull(delivery, "delivery");
        if (stop != null && stop.keyed() && !topic.keyed()) {
            throw new IllegalArgumentException("daemon " + daemon.name + "'s " + mailbox + " is stopped by "
                    + stop.name() + ", which is keyed, but " + topic.name() + " has no key to stop it by");
        }
        String received = topic.name() + " to daemon " + daemon.name;
        boolean state = topic.kind() == Topic.Kind.STATE;
        Subscription stops = stop == null ? null : daemon.stop(stop);
        boolean stopKeyed = stop != null && stop.keyed();
        Subscription[] own = new Subscription[1];
        Subscriber<T> deliver = message -> {
            daemon.delivering();
            Object key = state || stopKeyed ? topic.keyFor(message) : null;
            Superseded superseded = () -> daemon.now()
                    || (state && daemon.pump.hasQueued(own[0], key))
                    || (stops != null && (stopKeyed ? daemon.pump.hasQueued(stops, key)
                    : daemon.pump.hasQueued(stops)));
            try {
                delivery.deliver(message, superseded);
            } catch (RuntimeException | Error e) {
                if (daemon.superseding) {
                    Diagnostics.dropped("daemon " + daemon.name, "a delivery while stopping", e.toString());
                    return;
                }
                Atchung.fatal().fault(new IllegalStateException("daemon " + daemon.name + " failed on "
                        + topic.name() + ", and nothing declared the failure: " + e, e));
                throw e;
            }
        };
        own[0] = state
                ? daemon.pump.subscribe(mailbox, topic, deliver, capacity, Backpressure.FAIL, topic::keyFor, keys)
                : daemon.pump.subscribe(mailbox, topic, deliver, capacity, Backpressure.FAIL, null, keys);
        LOG.debug("{} subscribed", received);
    }

    /**
     * A sender on {@code topic} for {@code daemon}: what it sends on its own arrives from outside, as a source's does, each
     * such send a cause of its own naming the daemon (section 14); what it sends while handling a message, or as its
     * bindings publish what a message changed, carries that message's cause (flows-first P2), so a run reaches through it.
     */
    public <T> Sender<T> sender(Daemon daemon, Topic<T> topic) {
        return Sender.daemon(bus, topic, daemon.cause);
    }

    /**
     * Register {@code hook} for {@code stage} on {@code lifecycle}, run on {@code daemon}'s own thread: the generated
     * call for a hook method on a daemon that takes no payload. After the daemon has ended, the hook runs on the thread
     * that fires the stage.
     *
     * <p>A {@code started} hook is waited for as long as the daemon's stall, not the lifecycle's own bound, so a daemon
     * replaying a large log says so with {@code @Daemon(stall)} (plan §2.9.1, B6). A hook for a stage that fires each
     * time is a mailbox, as {@link #hook(Lifecycle, Daemon, String, Class, Consumer)} says, its payload unread.
     */
    public void hook(Lifecycle lifecycle, Daemon daemon, String stage, Runnable hook) {
        Objects.requireNonNull(hook, "hook");
        Lifecycle.Stage s = lifecycle.stage(stage);
        if (s.fires() == Lifecycle.Fires.EACH) {
            each(lifecycle, daemon, s, s.payload(), p -> hook.run());
            return;
        }
        lifecycle.on(stage, "daemon " + daemon.name, daemon, bound(daemon, stage), hook);
    }

    /**
     * Register {@code hook} for {@code stage}, handed its payload, on {@code daemon}'s own thread: the generated call for
     * a hook method on a daemon that takes the stage's payload (plan §2.9.1, A2).
     *
     * <p>For a stage that fires once, it is registered with {@code lifecycle} as {@link #hook(Lifecycle, Daemon,
     * String, Runnable)} registers. For one that fires each time, it is a mailbox on the stage's topic: heard on the
     * daemon's thread in arrival order with the rest of its mail, paced as its mail is, not waited for, and a hook that
     * throws is a fault, as a delivery that throws is (A4, clusters plan §5.3).
     */
    public <P> void hook(Lifecycle lifecycle, Daemon daemon, String stage, Class<P> payload, Consumer<P> hook) {
        Objects.requireNonNull(hook, "hook");
        Lifecycle.Stage s = lifecycle.stage(stage);
        if (s.fires() == Lifecycle.Fires.EACH) {
            each(lifecycle, daemon, s, payload, hook);
            return;
        }
        lifecycle.on(stage, "daemon " + daemon.name, daemon, bound(daemon, stage), payload, hook);
    }

    private <P> void each(Lifecycle lifecycle, Daemon daemon, Lifecycle.Stage s, Class<P> payload, Consumer<P> hook) {
        Topic<P> topic = lifecycle.topic(s.name(), payload);
        mailbox(daemon, "stage:" + s.name(), topic, (message, superseded) -> hook.accept(message), CAPACITY);
    }

    /** How long a daemon's hook for {@code stage} is waited for: its stall for {@code started}, else the own bound. */
    private static Duration bound(Daemon daemon, String stage) {
        Duration stall = daemon.pacing.stall();
        return Lifecycle.STARTED.name().equals(stage) && stall.isPositive() ? stall : null;
    }

    /**
     * {@code daemon}'s hooks after those of the daemons named {@code before}, on every forward stage, and before them on
     * every reverse one: the generated call for {@code @Daemon(after = ...)} (plan §2.9.1, B1–B3). By name, since the
     * daemons it names may be built in another phase.
     */
    public void after(Lifecycle lifecycle, Daemon daemon, String... before) {
        List<String> parts = new ArrayList<>(before.length);
        for (String b : before) {
            parts.add("daemon " + b);
        }
        lifecycle.after("daemon " + daemon.name, parts);
    }

    /**
     * {@code daemon}'s bindings (bindings plan, B0), made the first time they are asked for: its {@code Live} inputs are
     * mailboxes on it, what it owns and derives is sent as it sends, and they are flushed on its thread after each batch
     * it takes, once more when it opens (so what was written while it was built is published), and once more as the
     * close begins, before its {@code stopping} hooks. Before {@link #start} only.
     */
    public synchronized Bindings bindings(Daemon daemon, BindingGraph graph) {
        if (daemon.bindings != null) {
            return daemon.bindings;
        }
        if (started) {
            throw new IllegalStateException("daemon " + daemon.name + "'s bindings asked for after the daemons started:"
                    + " bindings are fixed when the wiring is built");
        }
        Bindings.Wires wires = new Bindings.Wires() {
            @Override
            public <T> void hear(String mailbox, Topic<T> topic, Subscriber<T> subscriber) {
                mailbox(daemon, mailbox, topic, (m, s) -> subscriber.on(m), CAPACITY);
            }

            @Override
            public <T> Sender<T> sender(Topic<T> topic) {
                return Daemons.this.sender(daemon, topic);
            }
        };
        daemon.bindings = new Bindings(daemon.name, graph, wires, daemon::again);
        return daemon.bindings;
    }

    /** Every daemon, in the order declared. */
    public synchronized List<Daemon> all() {
        return List.copyOf(daemons);
    }

    /**
     * Have every open daemon deliver what is queued for it now, on its own thread, and wait at most {@code bound} for
     * all of them: what a link calls once its children have closed, so the parent's daemons have heard the children's
     * last messages before the close supersedes them (clean-slate plan §5.1, Q14). A daemon not yet open, or already
     * superseded or ended, is left alone; one that does not settle within the bound is logged, and the close goes on.
     */
    public void settle(java.time.Duration bound) {
        List<java.util.concurrent.CompletableFuture<Void>> waits = new ArrayList<>();
        for (Daemon d : all()) {
            if (!d.open || d.superseding || d.ended()) {
                continue;
            }
            java.util.concurrent.CompletableFuture<Void> done = new java.util.concurrent.CompletableFuture<>();
            waits.add(done);
            d.execute(() -> {
                try {
                    d.settleNow();
                } finally {
                    done.complete(null);
                }
            });
        }
        try {
            java.util.concurrent.CompletableFuture.allOf(waits.toArray(java.util.concurrent.CompletableFuture[]::new))
                    .get(bound.toMillis(), TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            LOG.warn("the daemons did not settle within {} ms", bound.toMillis());
        } catch (java.util.concurrent.ExecutionException e) {
            LOG.warn("a daemon failed while settling: {}", e.getCause().toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * What the watchdog reports, by each daemon's own {@link Pacing}: a daemon whose batch has run longer than its
     * {@code stall} ({@code "daemon <name>"}), or that has found work waiting at every frame for longer than its
     * {@code busy} ({@code "daemon <name> (busy every frame)"}). Each stall's {@code delivery} names the batch, or the
     * run of busy frames, so the watchdog says each once.
     */
    public List<Lanes.Stall> stalled() {
        long now = System.nanoTime();
        List<Lanes.Stall> found = new ArrayList<>(0);
        for (Daemon d : all()) {
            long batch = d.batchSince;
            if (batch != Daemon.IDLE && now - batch >= d.pacing.stall().toNanos()) {
                found.add(new Lanes.Stall("daemon " + d.name, now - batch, d.batches));
            }
            long busy = d.busySince;
            if (busy != Daemon.IDLE && now - busy >= d.pacing.busy().toNanos()) {
                found.add(new Lanes.Stall("daemon " + d.name + " (busy every frame)", now - busy, d.busyRuns));
            }
        }
        return found;
    }

    /** The shortest of the watchdog's timeouts over every daemon, for how often it looks; zero with no daemons. */
    public long shortestTimeoutNanos() {
        long shortest = 0;
        for (Daemon d : all()) {
            long t = Math.min(d.pacing.stall().toNanos(), d.pacing.busy().toNanos());
            shortest = shortest == 0 ? t : Math.min(shortest, t);
        }
        return shortest;
    }

    /** The daemon that runs on the main thread, or null. */
    public synchronized Daemon mainThread() {
        return onMain;
    }

    /** Start every daemon's thread, in the order declared. They run what they are handed, and do not yet deliver. */
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        for (Daemon d : daemons) {
            if (!d.mainThread) {
                d.thread = Thread.ofPlatform().name("vexel-daemon-" + d.name).daemon(true).unstarted(d::loop);
                d.thread.start();
            } else {
                // The thread that starts the daemons is the main thread: the host starts them there, and runs the
                // main daemon's loop on it next ({@link #runOnMain}). So its started hooks run here, inline.
                d.thread = Thread.currentThread();
            }
        }
    }

    /** Let every daemon deliver: called once the {@code started} stage has run. */
    public void open() {
        for (Daemon d : all()) {
            if (d.bindings != null) {
                d.owed = true;
            }
            d.open = true;
            d.wake();
        }
    }

    /**
     * On the main thread: run the main-thread daemon's loop until it ends, after {@link #close}. Returns at once when
     * there is none.
     */
    public void runOnMain() {
        Daemon d = mainThread();
        if (d != null) {
            if (d.thread != Thread.currentThread()) {
                throw new IllegalStateException("the main-thread daemon " + d.name + " runs on the thread that started"
                        + " the daemons, the main one, and this is " + Thread.currentThread().getName());
            }
            d.loop();
        }
    }

    /**
     * The close begins: every delivery in progress is superseded and nothing further is delivered. The threads stay,
     * to run the {@code stopping} hooks.
     */
    public void stopping() {
        for (Daemon d : all()) {
            d.superseding = true;
            if (d.bindings != null && d.open) {
                d.execute(d::flushWhileStopping);   // before the stopping hooks, which are handed over after this
            }
            d.wake();
        }
    }

    /**
     * End every daemon: each finishes what it was handed and ends, waited for at most the stop bound in all, then
     * interrupted. Supersedes first, if {@link #stopping} was not called. Idempotent.
     */
    @Override
    public void close() {
        List<Daemon> all = all();
        for (Daemon d : all) {
            d.superseding = true;
            d.finishing = true;
            d.wake();
        }
        long deadline = System.nanoTime() + stopBound.toNanos();
        for (int i = all.size() - 1; i >= 0; i--) {
            Daemon d = all.get(i);
            Thread t = d.thread;
            if (t == null || t == Thread.currentThread()) {
                continue;
            }
            try {
                long left = deadline - System.nanoTime();
                if (left > 0) {
                    t.join(Duration.ofNanos(left));
                }
                if (t.isAlive()) {
                    LOG.warn("daemon {} did not end within {} ms; interrupting it", d.name, stopBound.toMillis());
                    t.interrupt();
                    t.join(Duration.ofMillis(100));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** One daemon: its name, its mailbox, and the thread that owns both. An executor for its hooks. */
    public static final class Daemon implements Executor, Superseded {
        private static final long IDLE = Long.MIN_VALUE;
        /** The next frame has not been set: the daemon parks on its mailbox, not on the timer. */
        private static final long NO_FRAME = Long.MIN_VALUE;
        /** What a timed park takes at the least: {@code Object.wait} counts in milliseconds, and Windows may add one. */
        private static final long SHORTEST_PARK = 1_000_000;

        private final String name;
        private final Pump pump;
        private final boolean mainThread;
        private final Pacing pacing;
        private final Cause.Source cause;
        /** When the batch in progress began, or {@link #IDLE}. Written by its thread, read by the watchdog's. */
        private volatile long batchSince = IDLE;
        /** How many batches it has taken. */
        private volatile long batches;
        /** When its run of frames each with work waiting began, or {@link #IDLE}. */
        private volatile long busySince = IDLE;
        /** How many such runs it has had. */
        private volatile long busyRuns;
        /** When its timed park ends: a frame after its last batch began. Its thread only. */
        private long nextFrame = NO_FRAME;
        private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        private final Object gate = new Object();
        private volatile boolean open;
        private volatile boolean superseding;
        private volatile boolean finishing;
        private boolean ended;
        private volatile Thread thread;
        /** Its bindings, or null; flushed after each batch. */
        private Bindings bindings;
        /** Whether its bindings asked for a flush that no batch has given them yet. */
        private volatile boolean owed;

        private Daemon(String name, Pump pump, boolean mainThread, Pacing pacing) {
            this.name = name;
            this.pump = pump;
            this.mainThread = mainThread;
            this.pacing = pacing;
            this.cause = Cause.source("daemon " + name, Cause.Kind.OTHER);
        }

        /** The stop topics its mailboxes name, each heard once, by topic name. */
        private final Map<String, Subscription> stops = new HashMap<>();

        /**
         * The mailbox for {@code stop}, made the first time a mailbox names it: folded by key when the stop is keyed, so
         * {@code hasQueued(sub, key)} can ask for one key. A stop delivered is dropped: what it did, it did by waiting.
         */
        private synchronized <S> Subscription stop(Topic<S> stop) {
            return stops.computeIfAbsent(stop.name(), n -> stop.keyed()
                    ? pump.subscribe(name + "#stop:" + n, stop, s -> { }, CAPACITY, Backpressure.FAIL, stop::keyFor)
                    : pump.subscribe(name + "#stop:" + n, stop, s -> { }, CAPACITY));
        }

        /** Its name: {@code vexel-daemon-<name>}'s. */
        public String name() {
            return name;
        }

        /** How it is paced. */
        public Pacing pacing() {
            return pacing;
        }

        /** How many batches it has taken. */
        public long batches() {
            return batches;
        }

        /** A delivery begins: the first of a batch marks the batch's beginning, for the watchdog and the frame. */
        private void delivering() {
            if (batchSince == IDLE) {
                batches++;
                batchSince = System.nanoTime();
            }
        }

        /**
         * One batch: at most the batch limit, parking on the mailbox for at most {@code parkNanos} when nothing is
         * queued. Returns how many were delivered, and sets the next frame from when the batch began.
         */
        private int batch(long parkNanos) {
            int delivered;
            try {
                delivered = pump.drain(parkNanos, pacing.drainLimit());
            } finally {
                long began = batchSince;
                batchSince = IDLE;
                if (began != IDLE && !pacing.backToBack()) {
                    nextFrame = began + pacing.frame().toNanos();
                }
            }
            if (bindings != null && (delivered > 0 || owed) && !superseding) {
                flush();
            }
            return delivered;
        }

        /** {@link Daemons#settle}, on its own thread: batches back to back until nothing is queued, at most 64. */
        private void settleNow() {
            for (int i = 0; i < 64 && !superseding && batch(0) > 0; i++) {
                // each batch delivers in arrival order and flushes the bindings, as a paced one does
            }
        }

        /** The paced step: a timed park until the frame, a batch at the frame, or a park on the mailbox. */
        private void step() throws InterruptedException {
            if (pacing.backToBack()) {
                batch(PARK_NANOS);
                return;
            }
            if (nextFrame != NO_FRAME) {
                long left = nextFrame - System.nanoTime();
                if (left > 0) {
                    if (pacing.frame().toNanos() < SHORTEST_PARK) {
                        while (nextFrame - System.nanoTime() > 0 && !finishing && !superseding) {
                            Thread.onSpinWait();
                        }
                        return;
                    }
                    synchronized (gate) {   // a task or the close wakes this park; a message does not
                        if (tasks.isEmpty() && !finishing && !superseding) {
                            TimeUnit.NANOSECONDS.timedWait(gate, left);
                        }
                    }
                    return;
                }
                nextFrame = NO_FRAME;
                if (batch(0) == 0) {
                    busySince = IDLE;       // a quiet frame: the next message is heard at once
                }
                return;
            }
            long before = batches;
            batch(PARK_NANOS);
            if (batches != before) {        // woken on its mailbox: perhaps the first of a busy run
                busyRuns++;
                busySince = System.nanoTime();
            }
        }

        /** Whether this daemon runs on the main thread instead of a thread of its own. */
        public boolean onMainThread() {
            return mainThread;
        }

        /** Whether its thread has ended. */
        public boolean ended() {
            synchronized (gate) {
                return ended;
            }
        }

        /** {@link Superseded}, as every delivery on this daemon asks it: the close has begun. */
        @Override
        public boolean now() {
            return superseding || Thread.currentThread().isInterrupted();
        }

        /** Run {@code task} on this daemon's thread, after what it was handed before; on the caller's once it ended. */
        @Override
        public void execute(Runnable task) {
            Objects.requireNonNull(task, "task");
            if (Thread.currentThread() == thread) {
                task.run();     // already on its own thread: handing it to itself would wait on itself
                return;
            }
            synchronized (gate) {
                if (!ended) {
                    tasks.add(task);
                    wake();
                    return;
                }
            }
            task.run();
        }

        private void wake() {
            pump.wake();
            synchronized (gate) {
                gate.notifyAll();
            }
        }

        /** Its bindings want another batch's end: a hook wrote an owned value. */
        private void again() {
            owed = true;
            wake();
        }

        /** Flush the bindings at a batch's end; a throw is a fault, as a delivery's is. */
        private void flush() {
            owed = false;
            try {
                bindings.flush();
            } catch (RuntimeException | Error e) {
                if (superseding) {
                    Diagnostics.dropped("daemon " + name, "a binding while stopping", e.toString());
                    return;
                }
                Atchung.fatal().fault(new IllegalStateException("daemon " + name + "'s bindings failed at the end of"
                        + " a batch, and nothing declared the failure: " + e, e));
                throw e;
            }
        }

        /** The last flush, as the close begins: what the last batch wrote is published, and a throw is said once. */
        private void flushWhileStopping() {
            owed = false;
            try {
                bindings.flush();
            } catch (RuntimeException | Error e) {
                Diagnostics.dropped("daemon " + name, "a binding while stopping", e.toString());
            }
        }

        private Runnable nextTask() {
            synchronized (gate) {
                return tasks.poll();
            }
        }

        private void loop() {
            try {
                while (true) {
                    for (Runnable t = nextTask(); t != null; t = nextTask()) {
                        t.run();
                    }
                    if (finishing) {
                        synchronized (gate) {
                            if (tasks.isEmpty()) {
                                ended = true;
                                return;
                            }
                        }
                        continue;
                    }
                    if (open && !superseding) {
                        step();
                    } else {
                        synchronized (gate) {
                            if (tasks.isEmpty() && !finishing) {
                                gate.wait(TimeUnit.NANOSECONDS.toMillis(PARK_NANOS));
                            }
                        }
                    }
                }
            } catch (InterruptedException e) {
                LOG.warn("daemon {} interrupted while parked; ending it", name);
            } finally {
                List<Runnable> left = new ArrayList<>();
                synchronized (gate) {
                    ended = true;
                    left.addAll(tasks);
                    tasks.clear();
                }
                for (Runnable t : left) {
                    t.run();
                }
            }
        }

        @Override
        public String toString() {
            return "daemon " + name;
        }
    }
}

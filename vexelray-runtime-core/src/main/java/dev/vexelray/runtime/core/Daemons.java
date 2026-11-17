package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.api.Superseded;
import sibarum.atchung.Atchung;
import sibarum.atchung.Pump;
import sibarum.atchung.Sender;
import sibarum.atchung.Topic;
import sibarum.probe.Cause;
import sibarum.probe.Log;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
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
 * <p><b>Not yet as ruled</b> (R4, both additive in atchung): the ordered pump, so a daemon hears its messages in
 * arrival order across topics, and the per-key question, so a newer state message or a declared stop supersedes a
 * delivery. Today a plain {@code Pump} drains mailbox by mailbox, and only the close supersedes.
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

    public Daemons(Atchung bus) {
        this(bus, STOP_BOUND);
    }

    public Daemons(Atchung bus, Duration stopBound) {
        this.bus = Objects.requireNonNull(bus, "bus");
        this.stopBound = Objects.requireNonNull(stopBound, "stopBound");
    }

    /** Declare a daemon with a thread of its own. */
    public Daemon daemon(String name) {
        return daemon(name, false);
    }

    /**
     * Declare a daemon; {@code mainThread} for the one a headless runtime runs on its main thread instead of a thread of
     * its own.
     *
     * @throws IllegalArgumentException for a name that is not one, or taken
     * @throws IllegalStateException    after {@link #start}, or for a second main-thread daemon
     */
    public synchronized Daemon daemon(String name, boolean mainThread) {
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
        Daemon d = new Daemon(name, bus.pump(), mainThread);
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
     * <p>A delivery that throws is a fault, as a component's is: the process-wide policy halts. Except once the daemon
     * is superseded for the close, when it is said once and dropped.
     */
    public <T> void mailbox(Daemon daemon, String mailbox, Topic<T> topic, Delivery<T> delivery, int capacity) {
        Objects.requireNonNull(delivery, "delivery");
        String received = topic.name() + " to daemon " + daemon.name;
        daemon.pump.subscribe(mailbox, topic, message -> {
            try {
                delivery.deliver(message, daemon);
            } catch (RuntimeException | Error e) {
                if (daemon.superseding) {
                    Diagnostics.dropped("daemon " + daemon.name, "a delivery while stopping", e.toString());
                    return;
                }
                Atchung.fatal().fault(new IllegalStateException("daemon " + daemon.name + " failed on "
                        + topic.name() + ", and nothing declared the failure: " + e, e));
                throw e;
            }
        }, capacity);
        LOG.debug("{} subscribed", received);
    }

    /**
     * A sender on {@code topic} for {@code daemon}: what it sends arrives from outside, as a source's does, each send a
     * cause of its own naming the daemon (section 14).
     */
    public <T> Sender<T> sender(Daemon daemon, Topic<T> topic) {
        return Sender.outside(bus, topic, daemon.cause);
    }

    /**
     * Register {@code hook} for {@code stage} on {@code lifecycle}, run on {@code daemon}'s own thread: the generated
     * call for a hook method on a daemon. After the daemon has ended, the hook runs on the thread that fires the stage.
     */
    public void hook(Lifecycle lifecycle, Daemon daemon, String stage, Runnable hook) {
        lifecycle.on(stage, "daemon " + daemon.name, daemon, hook);
    }

    /** Every daemon, in the order declared. */
    public synchronized List<Daemon> all() {
        return List.copyOf(daemons);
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
        private final String name;
        private final Pump pump;
        private final boolean mainThread;
        private final Cause.Source cause;
        private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        private final Object gate = new Object();
        private volatile boolean open;
        private volatile boolean superseding;
        private volatile boolean finishing;
        private boolean ended;
        private volatile Thread thread;

        private Daemon(String name, Pump pump, boolean mainThread) {
            this.name = name;
            this.pump = pump;
            this.mainThread = mainThread;
            this.cause = Cause.source("daemon " + name, Cause.Kind.OTHER);
        }

        /** Its name: {@code vexel-daemon-<name>}'s. */
        public String name() {
            return name;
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
                        pump.drain(PARK_NANOS);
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

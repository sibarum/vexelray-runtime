// Generic half copied from vexelray-framework 3aded73:vexelray-framework-shell/src/main/java/dev/vexelray/framework/shell/Shell.java
// Departs: everything a window needs stays in Shell; the settings file is a hook (stored); daemons and lifecycle are new.
package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Component;
import dev.vexelray.runtime.api.Job;
import dev.vexelray.runtime.api.Stability;
import sibarum.atchung.Atchung;
import sibarum.atchung.Inbox;
import sibarum.probe.Log;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;

/**
 * What the runtime has built so far, and what every kind of executable's host has: the generic half of
 * vexelray-framework's {@code Shell} (clean-slate plan §2.8).
 *
 * <p>Passed to the wiring's phase methods ({@link Wiring}). Deliberately not a bean registry, as {@code Shell} is not:
 * every accessor is a typed method returning one known type, so generated code reads {@code host.bus()} and is checked
 * by javac. The accessor names are {@code Shell}'s, so that when vexelray-framework moves onto the runtime,
 * {@code Shell extends Host} and the generated wiring's calls do not change.
 *
 * <h2>What a kind of executable adds</h2>
 *
 * <p>A host for a kind of executable subclasses this. It adds the values its profile's roots name (a GUI's
 * {@code Gui}, its windows), decides what the main thread does, and fires its own lifecycle stages. Everything here is
 * shared by every kind: the bus, the lanes and the job lane, the timer, the watchdog, the disposer, the settings, the
 * logic lane, the daemons and the lifecycle. A subclass may override {@link #stored} to read a settings file, and
 * {@link #stages} to declare the stages it fires. Nothing generic is reimplemented in a subclass, so a fix here reaches
 * every kind of executable.
 *
 * <h2>The run</h2>
 *
 * <ol>
 *   <li>The wiring's phase methods build the parts, in phase order: providers, components (their inboxes, mailboxes
 *       and senders through {@link Inboxes}), jobs ({@link Jobs}), sources, destinations, daemons ({@link Daemons}),
 *       and every hook ({@link Lifecycle#on}).</li>
 *   <li>{@link #start()}: the logic lane starts, every daemon's thread starts, {@code started} fires, and the daemons
 *       open their mailboxes.</li>
 *   <li>The host's main thread does its kind's work: a window's frame loop, a main-thread daemon, or waiting.</li>
 *   <li>{@link #close()}: {@code stopping} fires (daemons superseded first), the daemons end within their bound,
 *       {@code stopped} fires, the lanes run their last tick and stop within their bound, and the {@link Disposer}
 *       closes everything in reverse construction order, the watchdog last. So no component is closed while a handler
 *       of its own is running; one whose lane outstays the bound is left open ({@link Disposer#register(AutoCloseable,
 *       String)}).</li>
 * </ol>
 */
@Stability(Stability.Level.EXPERIMENTAL)
public class Host implements AutoCloseable {

    private static final Log LOG = Log.of("runtime.host");

    private final Launch launch;
    private final RuntimeInfo info;
    private final Disposer disposer = new Disposer();
    private final Atchung bus = Atchung.create();
    private final Senders senders = new Senders(bus);
    private final Timer timer;
    private final Lanes lanes;
    private final Watchdog watchdog;
    private final MainThreadBeat beat = new MainThreadBeat();
    private final Lifecycle lifecycle;
    private final Daemons daemons;
    private final BindingGraph bindingGraph = new BindingGraph();
    /** Each component's bindings, by component name. */
    private final java.util.Map<String, Bindings> componentBindings = new java.util.HashMap<>();
    /** Where the ticks run, read from the launch when the host is made, so a bad value fails before anything is built. */
    private final boolean logicOnMain;
    /** The logic lane, made when the first component asks for an inbox; null when none does. */
    private Logic logic;
    /** Whether this host is a replay's: no jobs, no sources, a silent timer. */
    private final boolean replaying;
    /** What the logic lane takes in and sends, from launch, in a run launched {@code --replayable}; else null. */
    private final InputRecording recording;
    /** A fresh wiring of this runtime, for a replay to build its parts from; null when it has none. */
    private volatile Wiring again;
    private boolean started;
    private boolean closed;
    private final List<Lifecycle.Failed> closeFailures = new ArrayList<>();
    /** Run first as the close begins, last registered first: a spawned runtime's link closing its children. */
    private final List<Runnable> closing = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** The thread running a close {@link #stop()} began; null until then. */
    private Thread stopper;
    /** The status a {@link #stop(int, String)} asked to end with; 0 when none did. */
    private volatile int stopStatus;

    public Host(Launch launch, RuntimeInfo info) {
        this(launch, info, new Lanes(), false, null);
    }

    /** With the halt supplied: what a test cannot let happen. {@code halter} is handed {@link Watchdog#HALT_STATUS}. */
    public Host(Launch launch, RuntimeInfo info, IntConsumer halter) {
        this(launch, info, new Lanes(), false, halter);
    }

    protected Host(Launch launch, RuntimeInfo info, Lanes lanes, boolean replaying, IntConsumer halter) {
        this.launch = launch;
        this.info = info;
        this.lanes = lanes;
        this.replaying = replaying;
        this.timer = replaying ? Timer.silent(bus) : new Timer(bus);
        this.recording = !replaying && replayable(launch) ? new InputRecording(keepsValues(launch)) : null;
        this.watchdog = halter == null ? new Watchdog(lanes, bus) : new Watchdog(lanes, bus, halter);
        this.logicOnMain = logicOnMain(launch);
        this.lifecycle = new Lifecycle(Daemons.STOP_BOUND, bus);
        for (Lifecycle.Stage s : stages()) {
            lifecycle.declare(s);
        }
        this.daemons = new Daemons(bus);
        disposer.quiesce(this::stopLanes, lane -> logic != null && logic.inside(lane));
        if (replaying) {
            return;
        }
        // First registration, so it is the last thing closed: the backstop for the rest of the teardown (Shell's order).
        disposer.register(watchdog);
        if (recording != null) {
            recording.start(lanes);   // on a thread of the lanes, so stopped with them (stopLanes)
        }
        disposer.beforeClose(timer::close);
    }

    /**
     * The stages this kind of executable fires, besides the built-in three ({@link Lifecycle#BUILT_IN}): what its
     * profile declares to the processor. None for a plain headless host. Called once, from the constructor.
     */
    protected List<Lifecycle.Stage> stages() {
        return List.of();
    }

    // ---- always available -------------------------------------------------------------------------------

    /** What the command line asked for, settled before anything was constructed. */
    public Launch launch() {
        return launch;
    }

    /** The facts from the runtime's entry. */
    public RuntimeInfo info() {
        return info;
    }

    /** The runtime's bus: one for the whole runtime. Available in every phase, as {@code Shell.bus()} is. */
    public Atchung bus() {
        return bus;
    }

    /** Time as a message source ({@link Timer}). Every phase; closed when shutdown begins. */
    public Timer timer() {
        return timer;
    }

    /** A sender for any topic, for what a gesture or a request declares it sends ({@link Senders}). Every phase. */
    public Senders senders() {
        return senders;
    }

    /** Register a resource to be closed in reverse construction order at shutdown. */
    public Disposer disposer() {
        return disposer;
    }

    /** The runtime's lifecycle: its stages, and the hooks registered for each. See {@link Lifecycle}. */
    public Lifecycle lifecycle() {
        return lifecycle;
    }

    /** The runtime's daemons. What the generated wiring declares each {@code @Daemon} on. See {@link Daemons}. */
    public Daemons daemons() {
        return daemons;
    }

    /** The runtime's bound states: their owners, readers and derivations. See {@link Bindings}. */
    public BindingGraph bindingGraph() {
        return bindingGraph;
    }

    /** The liveness watchdog, for a host to start and to arm a halt with. */
    public Watchdog watchdog() {
        return watchdog;
    }

    /** The main thread's pulse, for a host whose main thread loops, so the watchdog can tell idle from wedged. */
    public MainThreadBeat beat() {
        return beat;
    }

    /** The jobs' subscriptions, closed before the lanes stop. */
    private final List<AutoCloseable> closesFirst = new ArrayList<>();

    /** Close {@code subscription} before the lanes stop, so the last tick asks nothing of a job lane that is ending. */
    void closesFirst(AutoCloseable subscription) {
        closesFirst.add(subscription);
    }

    /**
     * Stop everything that runs a part's code on a lane, before the first part is closed ({@link Disposer#quiesce}), and
     * after the timer and the sources have stopped, so what they sent last is in the last tick:
     *
     * <ol>
     *   <li>the jobs take no more requests, and a failure of one in flight is no longer a fault;</li>
     *   <li>the logic lane runs its last tick, to components that are all still open, and is waited for uninterrupted;</li>
     *   <li>the lanes are closed: what is left is interrupted, and waited for within their bound, the jobs in flight
     *       with them;</li>
     *   <li>whatever outstayed that delivers nothing more ({@link Logic#abandon}).</li>
     * </ol>
     */
    private void stopLanes() {
        for (AutoCloseable c : closesFirst.reversed()) {
            try {
                c.close();
            } catch (Exception e) {
                LOG.error("a job's subscription did not close: {}", e.toString());
            }
        }
        if (logic != null) {
            logic.close();
        }
        if (recording != null) {
            recording.close();
        }
        lanes.close();
        if (logic != null) {
            logic.abandon();
        }
    }

    /** The runtime's threads. Not public, as in {@code Shell}: what runs where is the runtime's to decide (T2.5, T7.2). */
    Lanes lanes() {
        return lanes;
    }

    /** Jobs handed to the job lane and not yet finished. */
    private final AtomicInteger jobsOwed = new AtomicInteger();

    /** The job lane, counting what it owes, as {@code Shell.jobLane()}. */
    Executor jobLane() {
        return jobLane(Job.SHARED_LANE);
    }

    /**
     * The job lane {@code lane} names ({@code @Job(lane = ...)}), counting what it owes into the same count as the shared
     * lane, so {@link #owesNothing} waits for a named lane's jobs too.
     */
    Executor jobLane(String lane) {
        Executor jobs = lanes.jobs(lane);
        return work -> {
            jobsOwed.incrementAndGet();
            try {
                jobs.execute(() -> {
                    try {
                        work.run();
                    } finally {
                        jobsOwed.decrementAndGet();
                    }
                });
            } catch (RuntimeException | Error e) {
                jobsOwed.decrementAndGet();
                throw e;
            }
        };
    }

    /** Whether the runtime owes nothing: no job in flight, and every message for the logic lane delivered. */
    public boolean owesNothing() {
        Logic l = logic;
        return jobsOwed.get() == 0 && (l == null || l.quiet());
    }

    /** What {@link #owesNothing} is waiting on, one line per reason; empty when nothing is owed. */
    public List<String> owed() {
        List<String> why = new ArrayList<>();
        int jobs = jobsOwed.get();
        if (jobs > 0) {
            why.add(jobs + (jobs == 1 ? " job" : " jobs") + " on the job lane not finished");
        }
        Logic l = logic;
        long messages = l == null ? 0 : l.undelivered();
        if (messages > 0) {
            why.add(messages + (messages == 1 ? " message" : " messages") + " for the logic lane not delivered");
        }
        return why;
    }

    /** The launch setting choosing where the ticks run ({@code docs/threading.md} T1.7). */
    static final String LOGIC = "logic";

    /**
     * Whether {@code --logic} asks for the ticks on the main thread: {@code main}, or {@code thread}, the default.
     *
     * @throws IllegalArgumentException for any other value
     */
    static boolean logicOnMain(Launch launch) {
        String where = launch.override(LOGIC);
        if (where == null || where.equals("thread")) {
            return false;
        }
        if (where.equals("main")) {
            return true;
        }
        throw new IllegalArgumentException("--" + LOGIC + "=" + where + ": the logic runs on a thread of its own"
                + " (thread) or on the main thread (main)");
    }

    /** Whether the logic's ticks run on the main thread ({@code --logic=main}, T1.7). */
    public boolean logicOnMain() {
        return logicOnMain;
    }

    /** Whether this is a replay's host, whose jobs and sources are not run ({@link Jobs}, {@link Sources}). */
    boolean replaying() {
        return replaying;
    }

    // ---- replay (migration plan D15) --------------------------------------------------------------------

    /** The launch setting that keeps what the logic takes in, so the run can be replayed ({@link Replay}). */
    public static final String REPLAYABLE = "replayable";

    /** What a recording keeps of each send besides its fingerprint: the send itself, with {@code --replayable=values}. */
    public static final String VALUES = "values";

    /** The lane a replay runs on: its thread, {@code vexel-component-replay}, writes the replay's rows, not the run's. */
    public static final String REPLAY_LANE = "replay";

    /**
     * Whether this launch keeps a recording: {@code --replayable}, or {@code VEXELRAY_REPLAYABLE} in the environment
     * when the launch does not say, as a tool that launches the runtime asks for it.
     */
    public static boolean replayable(Launch launch) {
        String asked = replayableAsked(launch);
        return !asked.isEmpty() && !asked.equals("false") && !asked.equals("0");
    }

    /** Whether this launch keeps each send too, so a replay can say what the run sent where it differs. */
    public static boolean keepsValues(Launch launch) {
        return replayableAsked(launch).equals(VALUES);
    }

    private static String replayableAsked(Launch launch) {
        String asked = launch.override(REPLAYABLE);
        if (asked == null) {
            asked = System.getenv("VEXELRAY_REPLAYABLE");
        }
        return asked == null ? "" : asked.trim();
    }

    /** What the logic lane has taken in and sent, or null in a run not launched {@code --replayable}. */
    InputRecording recording() {
        return recording;
    }

    /** A fresh wiring of this runtime ({@link Wiring#again}), for a replay to build its parts from; null for none. */
    public void again(Wiring again) {
        this.again = again;
    }

    /** A fresh wiring of this runtime, or null. */
    Wiring again() {
        return again;
    }

    /** The logic lane's inboxes, in the order the tick delivers them; empty when there is no logic lane. */
    List<String> logicInboxes() {
        return logic == null ? List.of() : logic.names();
    }

    /** The logic lane's tick, for a replay to run. */
    sibarum.atchung.Tick logicTick() {
        return logic().tick();
    }

    /**
     * A host for replaying this one's recording: the same launch and settings, a bus of its own, a silent timer, no jobs
     * or sources, and nothing started. A host with a store of its own overrides this to hand the replay the same one.
     */
    protected Host replayHost() {
        return new Host(launch, info, new Lanes(), true, null);
    }

    /**
     * Build {@code again}'s parts on {@code replay}, as this host's phases built them: {@code config} and {@code run}
     * here. A host whose components are built in other phases (the GUI's {@code CONFIG} and {@code MODEL}) overrides it.
     */
    protected void rebuild(Wiring again, Host replay) {
        again.config(replay);
        again.run(replay);
    }

    /**
     * Run what the logic has taken in so far again, on a fresh set of this runtime's components, and say which sends
     * differ ({@link Replay}): {@code ok replay ticks=.. sends=.. differ=..} and the differences, or
     * {@code err replay: ...}. Any thread but the logic's; the replay runs on a thread of its own, so that the rows its
     * components write are told from the run's by their thread, and this one waits for it.
     */
    public String replay() {
        String[] answer = {"err replay: it ended without an answer"};
        Thread replaying = lanes.thread(REPLAY_LANE, () -> answer[0] = Replay.run(this));
        try {
            replaying.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "err replay: interrupted while it ran";
        }
        return answer[0];
    }

    /** The logic lane, made the first time a component asks for anything on it. */
    private Logic logic() {
        if (logic == null) {
            logic = new Logic(bus, lanes, logicOnMain);
            if (recording != null) {
                logic.record(recording);
            }
            logic.keepBoundsWith(timer);
            if (logicWake != null) {
                logic.onWake(logicWake);
            }
            if (started) {
                logic.start();
            }
        }
        return logic;
    }

    /** A component's inbox on the logic lane, on {@code lane}. Reached through {@link Inboxes}. */
    Inbox inbox(String name, String lane) {
        return logic().inbox(name, lane);
    }

    /**
     * {@code topic}, heard on {@code component}'s inbox, is the wiring's and not its {@code @Hears}': a flow's step on
     * it. Reached through {@link Inboxes#step}.
     */
    void wiringHears(String component, String topic) {
        logic().bound(component, topic);
    }

    /** As {@link #inbox(String, String)}, on the logic lane's own share. */
    Inbox inbox(String name) {
        return inbox(name, Component.DEFAULT_LANE);
    }

    /** As {@link #inbox(String, String)}, for a component that declared what it hears ({@code @Hears}). */
    Inbox inbox(String name, String lane, List<String> hears) {
        Inbox in = inbox(name, lane);
        logic.declare(name, hears);
        return in;
    }

    /** As {@link #inbox(String, String, List)}, on the logic lane's own share. */
    Inbox inbox(String name, List<String> hears) {
        return inbox(name, Component.DEFAULT_LANE, hears);
    }

    /**
     * A component's bindings, made the first time they are asked for, flushed by the logic lane after each tick. Reached
     * through {@link Bindings#component}.
     */
    synchronized Bindings bindings(String component, String lane) {
        Bindings b = componentBindings.get(component);
        if (b != null) {
            return b;
        }
        Logic l = logic();
        Bindings.Wires wires = new Bindings.Wires() {
            @Override
            public <T> void hear(String mailbox, sibarum.atchung.Topic<T> topic, sibarum.atchung.Subscriber<T> s) {
                Inboxes.mailbox(Host.this, component, lane, mailbox, topic, s, Daemons.CAPACITY);
                l.bound(component, topic.name());
            }

            @Override
            public <T> sibarum.atchung.Sender<T> sender(sibarum.atchung.Topic<T> topic) {
                return Inboxes.sender(Host.this, component, lane, topic);
            }
        };
        b = new Bindings(component, bindingGraph, wires, l::again);
        l.adopt(b);
        componentBindings.put(component, b);
        return b;
    }

    /** In single-thread mode, run the logic's tick on this thread if anything waits for one. Nothing otherwise. */
    protected boolean runLogicOnMain() {
        return logic != null && logic.runOnMain();
    }

    /** What {@link #onLogicWake} asked for, connected to the logic lane when it is made; null for nothing. */
    private volatile Runnable logicWake;

    /**
     * Ask to be told when a delivery is owed: on the logic's own thread a tick that delivered, on the main thread
     * ({@code --logic=main}) a tick wanted. A host's loop wakes on it. Connected when the logic lane is made, so a runtime
     * with no component makes no lane by asking.
     */
    protected synchronized void onLogicWake(Runnable wake) {
        this.logicWake = wake;
        if (logic != null) {
            logic.onWake(wake);
        }
    }

    /**
     * Interrupt every thread of the lane {@code lane} names, as a liveness policy asks when a delivery there has stalled,
     * and say whether there was any. {@code Component.DEFAULT_LANE} is the logic lane's own share: a component that names
     * no lane runs there, so either name reaches it.
     */
    public boolean interruptLane(String lane) {
        return lanes.interruptLane(Component.DEFAULT_LANE.equals(lane) ? Logic.LANE : lane);
    }

    // ---- settings ---------------------------------------------------------------------------------------

    /**
     * <b>One {@code @Setting}, resolved by the one precedence</b> {@code @Setting}'s own Javadoc states: an explicit
     * {@code --key=value}, then a {@code -Dkey=value} property, then the host's store ({@link #stored}), then
     * {@code def}. A malformed value falls through to the next source, as in {@code Shell}.
     */
    public String setting(String key, String def) {
        for (String given : given(key)) {
            return given;
        }
        String s = stored(key);
        return s == null ? def : s;
    }

    /** {@link #setting(String, String)}, for an {@code int}. */
    public int setting(String key, int def) {
        for (String given : sources(key)) {
            try {
                return Integer.parseInt(given.trim());
            } catch (NumberFormatException malformed) {
                // Falls through to the next source, as a missing one does.
            }
        }
        return def;
    }

    /** {@link #setting(String, String)}, for a {@code long}. */
    public long setting(String key, long def) {
        for (String given : sources(key)) {
            try {
                return Long.parseLong(given.trim());
            } catch (NumberFormatException malformed) {
                // Falls through to the next source, as a missing one does.
            }
        }
        return def;
    }

    /** {@link #setting(String, String)}, for a {@code float}. */
    public float setting(String key, float def) {
        for (String given : sources(key)) {
            try {
                return Float.parseFloat(given.trim());
            } catch (NumberFormatException malformed) {
                // Falls through to the next source, as a missing one does.
            }
        }
        return def;
    }

    /** {@link #setting(String, String)}, for a {@code boolean}: only {@code true} and {@code false} count as given. */
    public boolean setting(String key, boolean def) {
        for (String given : sources(key)) {
            String g = given.trim();
            if (g.equalsIgnoreCase("true") || g.equalsIgnoreCase("false")) {
                return Boolean.parseBoolean(g);
            }
        }
        return def;
    }

    /** {@link #setting(String, String)}, for a list, split on commas. An absent list is empty. */
    public List<String> settingList(String key) {
        for (String given : sources(key)) {
            return given.isBlank() ? List.of() : List.of(given.split(",", -1));
        }
        return List.of();
    }

    /**
     * The host's own store for {@code key} (a settings file), or null for none: the third source of the precedence.
     * A plain host has none. vexelray-framework's {@code Shell} answers from the user's settings file.
     */
    protected String stored(String key) {
        return null;
    }

    /** What was given for {@code key} on the command line or as a property, highest first. */
    private List<String> given(String key) {
        List<String> found = new ArrayList<>(2);
        String o = launch.override(key);
        if (o != null) {
            found.add(o);
        }
        String p = System.getProperty(key);
        if (p != null) {
            found.add(p);
        }
        return found;
    }

    /** Every source for {@code key}, highest first, the store included. */
    private List<String> sources(String key) {
        List<String> found = given(key);
        String s = stored(key);
        if (s != null) {
            found.add(s);
        }
        return found;
    }

    // ---- the run ----------------------------------------------------------------------------------------

    /**
     * Start what the wiring built: the logic lane, every daemon's thread, then the {@code started} stage, then the
     * daemons' mailboxes. Idempotent.
     *
     * @throws Lifecycle.HaltedStage when a {@code started} hook failed; the host hands it to the fault policy
     */
    public synchronized void start() {
        if (started) {
            return;
        }
        bindingGraph.check();
        started = true;
        startComponents();
        daemons.start();
        lifecycle.fire(Lifecycle.STARTED.name());
        daemons.open();
        if (logic != null && !componentBindings.isEmpty()) {
            logic.again();      // publish what the components wrote while they were built and started
        }
        LOG.info("{} started: {} daemon(s)", info.name(), daemons.all().size());
    }

    /**
     * Start the logic lane, once every publisher a component might hear from exists: {@code Shell.startComponents}'s
     * generic half. A host whose main thread runs the ticks connects its wake first ({@link #onLogicWake}).
     */
    void startComponents() {
        if (logic != null) {
            logic.start();
        }
    }

    /** Whether {@link #start} has run. */
    public synchronized boolean started() {
        return started;
    }

    /**
     * Fire one of this kind of executable's own stages ({@link #stages}). What a subclass calls at the point its stage
     * names: a window opened, a port bound, the arguments parsed.
     */
    protected List<Lifecycle.Failed> fire(String stage) {
        return lifecycle.fire(stage);
    }

    /**
     * The orderly close: {@code stopping} (every daemon superseded first, so a long delivery returns), the daemons
     * ended within their bound, {@code stopped}, the lanes stopped within theirs, then everything
     * the {@link Disposer} holds in reverse order.
     * Idempotent; any thread but a daemon's.
     */
    @Override
    public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
        }
        // The backstop first, as Shell arms it before closing: a close that wedges still ends.
        if (!replaying) {
            watchdog.haltAfter(closeBound().toNanos());
        }
        List<Runnable> first = new ArrayList<>(closing);
        java.util.Collections.reverse(first);
        for (Runnable r : first) {
            try {
                r.run();
            } catch (RuntimeException e) {
                LOG.error("a closing hook of {} failed: {}", info.name(), e.toString());
            }
        }
        daemons.stopping();
        if (!lifecycle.fired(Lifecycle.STOPPING.name())) {
            closeFailures.addAll(lifecycle.fire(Lifecycle.STOPPING.name()));
        }
        daemons.close();
        if (!lifecycle.fired(Lifecycle.STOPPED.name())) {
            closeFailures.addAll(lifecycle.fire(Lifecycle.STOPPED.name()));
        }
        disposer.close();
    }

    /** Whether {@link #close} has begun. */
    public synchronized boolean closed() {
        return closed;
    }

    /**
     * Run {@code hook} as the close begins, before the daemons are superseded and before {@code stopping}, while every
     * part still delivers: what a spawned runtime's link uses to close its children first, so the parent's daemons hear
     * their last state (clean-slate plan §5.1, Q14). Hooks run last registered first; one that throws is logged and the
     * close goes on.
     */
    public void closing(Runnable hook) {
        closing.add(java.util.Objects.requireNonNull(hook, "hook"));
    }

    /**
     * Begin the orderly close on a thread of its own ({@code vexel-stop}) and return: from a daemon, a component, a
     * signal, a link or a test. Idempotent. A host whose kind waits for its close (a headless main thread) overrides
     * this to be told.
     */
    public synchronized void stop() {
        if (stopper != null) {
            return;
        }
        stopper = Thread.ofPlatform().name("vexel-stop").start(this::close);
    }

    /**
     * {@link #stop()}, asking the runtime to end with {@code status} rather than its own: what a link calls when a
     * required child is lost for good (clean-slate plan §5.1, Q14). The first non-zero status asked for is kept.
     */
    public void stop(int status, String why) {
        if (status != 0) {
            synchronized (this) {
                if (stopStatus == 0) {
                    stopStatus = status;
                }
            }
            LOG.error("{} is closing with status {}: {}", info.name(), status, why);
        }
        stop();
    }

    /** The status a {@link #stop(int, String)} asked this runtime to end with, or 0 when none did. */
    public int stopStatus() {
        return stopStatus;
    }

    /** The hooks that failed while closing: the reason a host exits non-zero after an otherwise orderly close. */
    public List<Lifecycle.Failed> closeFailures() {
        return List.copyOf(closeFailures);
    }

    /** How long the whole close may take before the watchdog halts the process: the daemons' bound and a margin. */
    public Duration closeBound() {
        return Daemons.STOP_BOUND.plus(lifecycle.ownBound().multipliedBy(2));
    }
}

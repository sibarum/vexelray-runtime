package dev.vexelray.runtime.host;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.BuildInfo;
import dev.vexelray.runtime.core.Diagnostics;
import dev.vexelray.runtime.core.Faults;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Launch;
import dev.vexelray.runtime.core.Lifecycle;
import dev.vexelray.runtime.core.Pacing;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.core.Stalled;
import dev.vexelray.runtime.core.UncleanExits;
import dev.vexelray.runtime.core.Wiring;
import dev.vexelray.runtime.home.AppHome;
import dev.vexelray.runtime.home.Settings;
import sibarum.probe.Log;
import sibarum.probe.LogConfig;
import sibarum.probe.Logging;
import sibarum.probe.Mode;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * Runs a headless runtime: what {@code VexelApplication.run} is to a windowed one (clean-slate plan §2.3, §3.1).
 *
 * <pre>{@code
 * public static void main(String[] args) {
 *     Headless.run(new ShardWiring(), args);
 * }
 * }</pre>
 *
 * <h2>The run</h2>
 *
 * <ol>
 *   <li>{@code --version} prints what the binary was built from and exits 0.</li>
 *   <li>{@code --runtime=<name>}, if given, picks which runtime of the binary runs ({@link Wiring#runtime}); an
 *       unknown name prints the binary's runtimes and exits with {@link #USAGE}.</li>
 *   <li>The command line is parsed against the runtime's {@code @Setting} keys; a mistake prints the usage and exits
 *       with {@link #USAGE}.</li>
 *   <li>Unless spawned: logging is configured from the launch ({@link Logs}: the mode, {@code --log}, the file), then
 *       the stack on the class path is checked against the build ({@code StackCheck}): a part that differs is a
 *       warning, a module of the runtime's own that differs ends the start with {@link #STALE}.</li>
 *   <li>The fault policy is installed, before anything can publish.</li>
 *   <li>The user's settings file is opened ({@code $HOME/.{name}/settings.properties}), after a rename the first
 *       former name's folder moved to this one's: the third source of a setting, after the command line and
 *       {@code -D}.</li>
 *   <li>The wiring's {@code config} and {@code run} phases build every part, daemon and hook.</li>
 *   <li>{@code Host.start}: the logic lane, the daemons' threads, {@code started}, the daemons' mailboxes. The
 *       watchdog starts watching the lanes.</li>

 *   <li>What drives it from outside, if the application named it ({@link #driven}): the automation socket a launch
 *       asked for.</li> *   <li><b>The main thread</b> runs the main-thread daemon's loop, if the runtime has one, or waits.</li>
 *   <li>A stop ({@link HeadlessHost#stop()}, or SIGTERM, or Ctrl+C) closes in order: {@code stopping}, the daemons
 *       ended, {@code stopped}, the parts in reverse. The exit status is {@code 0}, or {@link #CLOSE_FAILED} when a
 *       hook failed while closing.</li>
 * </ol>
 *
 * <h2>Extending it: stages at named points</h2>
 *
 * <p>A kind of executable that needs different stages, but not different roots, needs no host of its own (plan §2.8):
 * it hands {@link #stage} its stages, each at a {@link Point}, and its parts hook them as they hook {@code started}.
 *
 * <pre>{@code
 * Headless.host()
 *         .stage(new Lifecycle.Stage("args-parsed", FORWARD, HALT), Point.LAUNCHED)
 *         .launch(new ToolWiring(), args);
 * }</pre>
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Headless {

    private static final Log LOG = Log.of("runtime.headless");

    /** The exit status of a command line the runtime could not read: 2, as a shell's builtins use. */
    public static final int USAGE = 2;

    /** The exit status of a runtime whose {@code started} hook failed: 70, atchung's fatal fault status. */
    public static final int START_FAILED = 70;

    /** The exit status of an orderly close in which a {@code stopping} or {@code stopped} hook failed. */
    public static final int CLOSE_FAILED = 1;

    /** How long the lanes may go without progress before the watchdog reports a stall. */
    public static final Duration STALL_THRESHOLD = Duration.ofSeconds(10);

    /** The setting for how often the watchdog logs its heartbeat, as {@link Pacing#duration} reads it; 0 for never. */
    public static final String HEARTBEAT = "vexelray.watchdog.heartbeat";

    /** The heartbeat's default: once a minute. */
    public static final String DEFAULT_HEARTBEAT = "60s";

    /** The prefix of the shared pacing's settings: {@code vexelray.daemons.frame}, {@code .batch} and so on. */
    public static final String PACING = "vexelray.daemons.";

    /** The points of a headless run at which extra stages fire, in the order they come. */
    public enum Point {
        /** The command line is parsed and the fault policy installed; nothing is built. */
        LAUNCHED,
        /** The {@code config} phase has run. */
        CONFIGURED,
        /** The {@code run} phase has run: every part exists, nothing has started. */
        BUILT,
        /** {@code started} has fired and the daemons are delivering. */
        RUNNING
    }

    private final Map<Point, List<Lifecycle.Stage>> extra = new EnumMap<>(Point.class);
    private final Map<Point, List<Consumer<HeadlessHost>>> calls = new EnumMap<>(Point.class);
    private IntConsumer halter;
    private boolean spawned;
    private java.util.function.Predicate<java.nio.file.Path> standardError = Logs.HAS_STANDARD_ERROR;
    private java.util.function.BiFunction<Host, Wiring, AutoCloseable> driver;

    private Headless() {
        for (Point p : Point.values()) {
            extra.put(p, new ArrayList<>());
            calls.put(p, new ArrayList<>());
        }
    }

    /**
     * A runtime spawned in another's JVM (clean-slate plan §5.1, Q4): it installs no fault policy and no signal hook,
     * since the process is its parent's, and {@link #launch} never exits the process. Its watchdog still halts on a
     * stall, which takes the parent with it: an in-JVM child fails with its parent (Q14).
     */
    public Headless spawned() {
        this.spawned = true;
        return this;
    }

    /**
     * Call {@code call} with the host at {@code point}, after that point's extra stages: what a link uses to bridge a
     * spawned runtime's bus once it is built ({@link Point#BUILT}) and to learn it is running ({@link Point#RUNNING}).
     * A call that throws at {@code BUILT} or before ends the start as a wiring that threw does.
     */
    public Headless at(Point point, Consumer<HeadlessHost> call) {
        calls.get(point).add(java.util.Objects.requireNonNull(call, "call"));
        return this;
    }

    /**
     * How this process points its native standard error at a file when it has none, for {@link Logs}: a headless
     * runtime started detached from a console, by a service manager that gives it none, hands a platform's way here.
     * By default a process is taken to have one.
     */
    public Headless standardError(java.util.function.Predicate<java.nio.file.Path> redirect) {
        this.standardError = java.util.Objects.requireNonNull(redirect, "redirect");
        return this;
    }

    /**
     * Open what drives this runtime from outside once it is running: {@code driven(RuntimeDriver::open)}, from
     * {@code vexelray-runtime-automation}, opens the automation socket a launch asks for ({@code --automation=0}), so
     * {@code ottermate} can drive it (framework migration plan MQ5). Named here, by the application, rather than always
     * on, for the reason the framework keeps it a starter: a listening socket linked into every binary is the wrong
     * trade, and a binary that does not name it does not link it.
     *
     * <p>{@code driver} is called with the host and the wiring that runs, as it starts running, before {@link Point#RUNNING}'s calls; what it returns
     * ({@code null} for nothing) is closed with the runtime's parts, after its daemons have stopped. A driver that throws
     * is said and the runtime runs undriven: an application that will not start because a debugging port was busy is a
     * worse outcome than one nobody can drive.
     */
    public Headless driven(java.util.function.BiFunction<Host, Wiring, AutoCloseable> driver) {
        this.driver = java.util.Objects.requireNonNull(driver, "driver");
        return this;
    }

    /** A headless host with nothing extra, to add stages to. */
    public static Headless host() {
        return new Headless();
    }

    /** Fire {@code stage} at {@code point}; its hooks are registered by the wiring as any stage's are. */
    public Headless stage(Lifecycle.Stage stage, Point at) {
        extra.get(at).add(stage);
        return this;
    }

    /** With the watchdog's halt supplied: what a test cannot let happen. */
    Headless halter(IntConsumer halter) {
        this.halter = halter;
        return this;
    }

    /** Run {@code wiring} with {@code args} until it is stopped, then exit the process with its status. */
    public static void run(Wiring wiring, String[] args) {
        host().runAndExit(wiring, args);
    }

    /** {@link #run}, with this host's stages. */
    public void runAndExit(Wiring wiring, String[] args) {
        int status = launch(wiring, args);
        // A close begun by a signal is inside the JVM's shutdown, which exiting again would wait on forever.
        if (!shuttingDown) {
            System.exit(status);
        }
    }

    private volatile boolean shuttingDown;

    /**
     * Run {@code wiring} with {@code args} on this thread, the main one, until it is stopped and closed, and return the
     * exit status. Does not exit the process.
     */
    public int launch(Wiring wiring, String[] args) {
        String[] rest = args;
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith(RUNTIME)) {
                String name = args[i].substring(RUNTIME.length());
                Wiring chosen = wiring.runtime(name);
                if (chosen == null) {
                    System.err.println("no runtime '" + name + "' in this binary; it runs " + wiring.runtimes());
                    return USAGE;
                }
                wiring = chosen;
                List<String> others = new ArrayList<>(List.of(args));
                others.remove(i);
                rest = others.toArray(String[]::new);
                break;
            }
        }
        return launchChosen(wiring, rest);
    }

    /**
     * The flag that picks which runtime of the binary runs (clean-slate plan Q13): {@code --runtime=shard}. Without it,
     * the binary runs the runtime it was launched with; with it, the one {@link Wiring#runtime} answers for the name.
     */
    public static final String RUNTIME = "--runtime=";

    /**
     * The flag that prints what the binary was built from and exits 0 (clean-slate plan Q6): the runtime's
     * {@code group:artifact:version@source}, then each part of the stack it was built with, one to a line.
     */
    public static final String VERSION = "--version";

    /**
     * The exit status of a runtime one of whose own modules is not the one it was built with (the framework's
     * {@code EXIT_STALE}, Rasterware FN-31): 3. {@link StackCheck} says which, and what fixes it.
     */
    public static final int STALE = 3;

    private int launchChosen(Wiring wiring, String[] args) {
        RuntimeInfo info = wiring.info();
        BuildInfo build = wiring.build();
        if (List.of(args).contains(VERSION)) {
            System.out.println(version(build));
            return 0;
        }
        Launch launch;
        try {
            launch = Launch.parse(args, info.name(), wiring.settingKeys());
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.err.println(Launch.usage(info.name(), wiring.settingKeys()));
            return USAGE;
        }
        if (!spawned) {
            // First thing after the flags are known, as VexelApplication does: the mode and the level come from them,
            // and the probe decides once, at class load (Logs). An in-JVM child logs where its parent does.
            Logs.start(info, launch, standardError);
            // A restart waits for the process it replaces before opening anything: the settings that process saves on
            // the way out are this one's to read (Relaunch, migration plan D17).
            Relaunch.awaitPredecessor(launch);
            // Before anything else from the stack runs: a part installed over the one this was built against fails
            // only when the code that differs first runs, so its cause is said here (StackCheck). An in-JVM child
            // shares its parent's class path, which its parent has checked.
            String stale = StackCheck.report(build, Headless.class.getClassLoader());
            if (!stale.isEmpty()) {
                LOG.error(stale);
                return STALE;
            }
            Faults.install(info);
        }
        UncleanExits exits = spawned ? UncleanExits.NONE : unclean(info, build);
        List<Lifecycle.Stage> all = new ArrayList<>();
        extra.values().forEach(all::addAll);
        HeadlessHost host = new HeadlessHost(launch, info, all, halter);
        host.settings(settings(info));
        host.arguments(List.of(args));
        host.again(wiring.again());
        if (spawned) {
            return run(host, wiring, info, null);
        }
        Thread hook = new Thread(() -> {
            shuttingDown = true;
            host.stop();
            Thread closing = host.stopping();
            if (closing != null) {
                try {
                    closing.join(host.closeBound().toMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            // A stop the person asked for is a close: Ctrl+C and SIGTERM run this hook, a halt and a kill do not.
            if (host.closed()) {
                exits.closed();
            }
        }, "vexel-signal");
        Runtime.getRuntime().addShutdownHook(hook);
        int status = run(host, wiring, info, hook);
        exits.closed();   // not reached when the wiring threw: a run stopped by an exception did not close
        return status;
    }

    /**
     * The user's settings file for {@code info} (framework migration plan D14), after a rename the first former name's
     * folder moved to this one's, as {@code VexelApplication} does: only while this one does not exist, and not fatal,
     * since a folder that cannot be moved costs the user their settings and nothing else.
     */
    static Settings settings(RuntimeInfo info) {
        AppHome home = AppHome.of(info.name());
        for (String former : info.formerNames()) {
            try {
                if (home.adopt(former)) {
                    LOG.info("renamed: the settings of {} are now {}'s ({})", former, info.name(), home.dir());
                    break;
                }
            } catch (RuntimeException e) {
                Diagnostics.dropped("Headless.settings", "the settings kept under " + former,
                        e + "; " + info.name() + " starts with its own");
                break;
            }
        }
        return home.settings();
    }

    /**
     * The property that overrides whether a bug report is written for an earlier run that did not close, as the GUI's
     * prompt reads it: {@code write} (or the GUI's {@code ask}) always, {@code log} never, and then no marker is kept.
     */
    public static final String BUG_REPORT = "vexelray.bugReport";

    /**
     * This run's marker, and a bug report for the earlier runs that left one (migration plan D17): a headless runtime
     * has nobody to ask, so the report the GUI offers to save is written beside the log, and the log says where. Not in
     * an automation or test run, whose harness ends it by killing it, and which would take that for a crash.
     */
    private static UncleanExits unclean(RuntimeInfo info, BuildInfo build) {
        LogConfig config = Logging.config();
        if (!writesReport(config.mode(), System.getProperty(BUG_REPORT))) {
            return UncleanExits.NONE;
        }
        UncleanExits exits = UncleanExits.begin(config);
        if (exits.ended().isEmpty()) {
            return exits;
        }
        for (UncleanExits.Ended e : exits.ended()) {
            LOG.warn("an earlier run, process {} started {}, did not close: it crashed, was halted or was killed; its"
                    + " records are earlier in {}", e.pid(), e.started(), config.logFile());
        }
        Path out = config.dir().resolve(BugReport.fileName(info.name(), Instant.now()));
        try {
            List<Path> logs = BugReport.logs(config.logFile());
            List<String> names = logs.stream().map(p -> p.getFileName().toString()).toList();
            String issues = build.issues().getOrDefault(build.group() + ":" + build.artifact(), "");
            BugReport.write(out, BugReport.readme(info.name(), issues, names),
                    BugReport.system(version(build), BugReport.machine(config.mode().name()), exits.ended()), logs,
                    BugReport.Scrub.current());
            LOG.warn("a bug report for it is in {}", out);
        } catch (IOException | RuntimeException e) {
            Diagnostics.dropped("Headless.unclean", "the bug report for an earlier run", e.toString());
        }
        return exits;
    }

    /** Whether a run in {@code mode} writes a report, with {@code property} as {@link #BUG_REPORT} says, or null. */
    static boolean writesReport(Mode mode, String property) {
        if ("write".equalsIgnoreCase(property) || "ask".equalsIgnoreCase(property)) {
            return true;
        }
        if ("log".equalsIgnoreCase(property)) {
            return false;
        }
        return mode != Mode.AUTOMATION && mode != Mode.TEST;
    }

    /** What {@link #VERSION} prints: the build in one line, then each part of its stack, indented. */
    static String version(BuildInfo build) {
        StringBuilder out = new StringBuilder(build.line());
        for (String part : build.stack()) {
            out.append(System.lineSeparator()).append("  ").append(part);
        }
        return out.toString();
    }

    /** Build, start and run {@code host} until it is closed; {@code hook} the signal hook to remove, or null. */
    private int run(HeadlessHost host, Wiring wiring, RuntimeInfo info, Thread hook) {
        LOG.info("{} starting, built from {}", info.name(), wiring.build().line());
        try {
            host.daemons().pacing(sharedPacing(host));
            fire(host, Point.LAUNCHED);
            wiring.config(host);
            fire(host, Point.CONFIGURED);
            wiring.run(host);
            fire(host, Point.BUILT);
            host.start();
            host.bus().subscribe(Stalled.TOPIC, s -> LOG.warn("{} stalled: {} ms", s.lane(),
                    s.stalledFor().toMillis()));
            host.watchdog()
                    .watch(host.daemons()::stalled, host.daemons().shortestTimeoutNanos())
                    .heartbeat(Pacing.duration(host.setting(HEARTBEAT, DEFAULT_HEARTBEAT)).toNanos())
                    .start(STALL_THRESHOLD.toNanos());
            drive(host, wiring);
            fire(host, Point.RUNNING);
        } catch (Lifecycle.HaltedStage e) {
            LOG.error("{} could not start: {}", info.name(), e.getMessage());
            host.close();
            removeHook(hook);
            return START_FAILED;
        } catch (RuntimeException | Error e) {
            // A wiring that threw while building: close what it built, in order, and let the caller see why.
            host.close();
            removeHook(hook);
            throw e;
        }
        try {
            host.daemons().runOnMain();
            host.awaitClosed();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        removeHook(hook);
        if (host.stopStatus() != 0) {
            return host.stopStatus();
        }
        if (!host.closeFailures().isEmpty()) {
            LOG.error("{} closed, but {} hook(s) failed: {}", info.name(), host.closeFailures().size(),
                    host.closeFailures());
            return CLOSE_FAILED;
        }
        return 0;
    }

    /**
     * The runtime's shared pacing: {@link Pacing#HEADLESS}, with what the settings {@code vexelray.daemons.frame},
     * {@code .batch}, {@code .stall} and {@code .busy} change (as {@code -D} or a stored setting). Each {@code @Daemon}
     * changes it further for itself.
     */
    static Pacing sharedPacing(Host host) {
        Pacing p = Pacing.HEADLESS
                .frame(host.setting(PACING + "frame", ""))
                .stall(host.setting(PACING + "stall", ""))
                .busy(host.setting(PACING + "busy", ""));
        int batch = host.setting(PACING + "batch", 0);
        return batch == 0 ? p : p.batch(batch);
    }

    /** Open the {@link #driven driver}, if one was named, and close what it opened with the runtime. */
    private void drive(HeadlessHost host, Wiring wiring) {
        if (driver == null) {
            return;
        }
        try {
            AutoCloseable opened = driver.apply(host, wiring);
            if (opened != null) {
                try {
                    host.disposer().register(opened);
                } catch (IllegalStateException closedMeanwhile) {
                    // Stopped while it opened, by a signal or a daemon: the parts are already closed, so this is too.
                    opened.close();
                }
            }
        } catch (Exception e) {
            Diagnostics.dropped("Headless.driven", "what drives " + host.info().name() + " from outside",
                    e + "; it runs undriven");
        }
    }

    private void fire(HeadlessHost host, Point at) {
        for (Lifecycle.Stage s : extra.get(at)) {
            host.fireExtra(s.name());   // a HALT stage that fails throws HaltedStage, which ends the start
        }
        for (Consumer<HeadlessHost> c : calls.get(at)) {
            c.accept(host);
        }
    }

    private void removeHook(Thread hook) {
        if (hook == null || shuttingDown) {
            return;
        }
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException alreadyShuttingDown) {
            // The JVM is on its way out; the hook will find the host closed.
        }
    }
}

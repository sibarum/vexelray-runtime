package dev.vexelray.runtime.host;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Lanes;
import dev.vexelray.runtime.core.Launch;
import dev.vexelray.runtime.core.Lifecycle;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.home.Settings;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.function.IntConsumer;

/**
 * The headless profile's host: a {@link Host} whose main thread is given to the runtime's main-thread daemon, or waits
 * (clean-slate plan §2.3). Built and run by {@link Headless}; a wiring sees it as the {@code Host} its phases take.
 *
 * <p>The only things it adds to {@code Host} are the ones only the headless host has: the extra stages its
 * {@link Headless} was given, fired at their {@link Headless.Point}s, and {@link #stop()}, which any thread may call to
 * begin the orderly close (a signal's shutdown hook calls it too).
 *
 * <p><b>Its store</b> (framework migration plan D14) is the user's settings file, {@code $HOME/.{name}/settings.properties},
 * the third source of a setting's precedence ({@link #stored}), as {@code Shell}'s is.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class HeadlessHost extends Host {

    private final List<Lifecycle.Stage> extra;
    private final CountDownLatch closed = new CountDownLatch(1);
    private Thread stopping;
    private volatile Settings settings;
    private volatile List<String> arguments = List.of();

    HeadlessHost(Launch launch, RuntimeInfo info, List<Lifecycle.Stage> extra, IntConsumer halter) {
        super(launch, info, halter);
        this.extra = List.copyOf(extra);
        for (Lifecycle.Stage s : this.extra) {
            lifecycle().declare(s);
        }
    }

    /** The user's settings file for this runtime, opened before its first phase; null until then. */
    public Settings settings() {
        return settings;
    }

    void settings(Settings settings) {
        this.settings = settings;
    }

    void arguments(List<String> arguments) {
        this.arguments = List.copyOf(arguments);
    }

    /**
     * How this process was started, to start it again with some settings changed (migration plan D17): a shard
     * restarted with a new setting, say. {@link Relaunch#start} makes the new process wait for this one to exit.
     */
    public Relaunch relaunch() {
        return Relaunch.current(arguments);
    }

    /** A replay's host (migration plan D15): the same launch, settings file and stages, and nothing started. */
    private HeadlessHost(HeadlessHost of) {
        super(of.launch(), of.info(), new Lanes(), true, null);
        this.extra = of.extra;
        for (Lifecycle.Stage s : extra) {
            lifecycle().declare(s);
        }
        this.settings = of.settings;
    }

    @Override
    protected Host replayHost() {
        return new HeadlessHost(this);
    }

    /** A setting from the user's settings file, once it is open. */
    @Override
    protected String stored(String key) {
        Settings s = settings;
        return s == null ? null : s.getString(key, null);
    }

    /**
     * Begin the orderly close, on a thread of its own ({@code vexel-stop}), and return: from a daemon, a component, a
     * signal or a test. Idempotent. The main thread's run returns once the close has finished.
     */
    public synchronized void stop() {
        if (stopping != null) {
            return;
        }
        stopping = Thread.ofPlatform().name("vexel-stop").start(() -> {
            try {
                close();
            } finally {
                closed.countDown();
            }
        });
    }

    /** Wait until a {@link #stop()} has closed everything. */
    void awaitClosed() throws InterruptedException {
        closed.await();
    }

    /** The thread closing this host, once {@link #stop()} was called; else null. */
    synchronized Thread stopping() {
        return stopping;
    }

    /** Fire one of the extra stages. */
    List<Lifecycle.Failed> fireExtra(String stage) {
        return fire(stage);
    }
}

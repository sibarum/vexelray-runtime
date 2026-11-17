package dev.vexelray.runtime.host;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Launch;
import dev.vexelray.runtime.core.Lifecycle;
import dev.vexelray.runtime.core.RuntimeInfo;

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
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class HeadlessHost extends Host {

    private final List<Lifecycle.Stage> extra;
    private final CountDownLatch closed = new CountDownLatch(1);
    private Thread stopping;

    HeadlessHost(Launch launch, RuntimeInfo info, List<Lifecycle.Stage> extra, IntConsumer halter) {
        super(launch, info, halter);
        this.extra = List.copyOf(extra);
        for (Lifecycle.Stage s : this.extra) {
            lifecycle().declare(s);
        }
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

// Copied from vexelray-framework 3aded73:vexelray-framework-core/src/main/java/dev/vexelray/framework/core/Disposer.java
// Departs: the lanes are stopped before the first resource is closed (quiesce), and a component is held with its lane.
package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Stability;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import sibarum.probe.Log;

/**
 * Closes what the container built, in reverse construction order, without letting one failure hide the rest.
 *
 * <p>This replaces a nested try-with-resources, and it is worth being precise about what is gained, because
 * try-with-resources is the better construct wherever it reaches. What it cannot do is close a set of resources
 * whose membership was decided by the graph: the application edge in {@code mainframe-template} nests three
 * resources in one statement and can, because it knows all three at the time it is written. A container does
 * not — which resources exist depends on which providers contributed, which depends on the run mode and the
 * classpath — so the reverse ordering that nesting gives for free has to be kept explicitly here.
 *
 * <p><b>Reverse order, and it is not a nicety.</b> The GPU device outlives everything drawn with it and the
 * window outlives the input attached to it, so closing forwards means closing a device out from under a
 * resource that still holds a handle to it. On this stack that surfaces as a driver-level crash during
 * shutdown: after the last frame, hard to reproduce, and easy to dismiss as "it was exiting anyway".
 *
 * <p><b>The lanes first.</b> Before any resource is closed, everything that runs application code is stopped and waited
 * for ({@code quiesce}), so a {@code close()} never frees what a handler on another thread is still using. The wait is
 * bounded, so a lane can outstay it: a component still inside a handler then is <em>not</em> closed (see
 * {@link #register(AutoCloseable, String)}).
 *
 * <p><b>Every other close is attempted.</b> A throwing close is recorded and the walk continues, because the
 * remaining resources are native handles and skipping them leaks them. The first failure is rethrown with the
 * later ones attached as suppressed exceptions, which is the same shape try-with-resources produces and reads
 * the same way in a log.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Disposer implements AutoCloseable {

    private static final Log LOG = Log.of("runtime.disposer");

    /** A resource, and the lane its handlers run on; null for one no lane runs. */
    private record Held(AutoCloseable resource, String lane) {
    }

    private final List<Held> resources = new ArrayList<>();
    private final List<Runnable> beforeClose = new ArrayList<>(1);

    private Runnable quiesce = () -> { };
    private Predicate<String> inside = lane -> false;

    private boolean closed;

    /**
     * Register {@code resource} as constructed now, to be closed before everything registered before it.
     *
     * <p>{@code null} is accepted and ignored, because an absent optional backend is expected on this stack —
     * a provider for a missing input or clipboard backend answers {@code null} rather than throwing, and the
     * caller should not have to test for it before registering.
     *
     * @return {@code resource}, so a call can wrap a construction expression
     */
    public <T extends AutoCloseable> T register(T resource) {
        return register(resource, null);
    }

    /**
     * {@link #register(AutoCloseable)}, for a component whose handlers run on {@code lane}.
     *
     * <p>If the lane is still inside a handler when the component's turn comes, having outstayed the bound it was given
     * to stop, the component is left open, and that is logged with its lane's name. Closing it would free what the
     * handler is using, which for a native handle is a crash rather than an exception; leaving it costs a leak in a
     * process that is ending. Everything else is still closed in its turn.
     */
    public <T extends AutoCloseable> T register(T resource, String lane) {
        if (closed) {
            throw new IllegalStateException("already closed; nothing more can be registered");
        }
        if (resource != null) {
            resources.add(new Held(resource, lane));
        }
        return resource;
    }

    /**
     * Run {@code action} at the moment {@link #close} begins, before the first resource is closed.
     *
     * <p>For what has to start counting when shutdown starts rather than when a particular resource is reached
     * — a bound on the whole teardown cannot be a resource, because a resource is closed in its turn, after
     * everything registered later, and the turn it is waiting for is the one that hangs.
     */
    public void beforeClose(Runnable action) {
        beforeClose.add(action);
    }

    /**
     * What stops the lanes: {@code stop} runs once, after every {@link #beforeClose} action and before the first
     * resource is closed, and returns when the lanes have stopped or outstayed their bound. After it, {@code inside}
     * says whether a lane is still in a handler; once it has answered no for a lane, no handler may start there again.
     */
    void quiesce(Runnable stop, Predicate<String> inside) {
        this.quiesce = stop;
        this.inside = inside;
    }

    /** How many resources are registered. */
    public int size() {
        return resources.size();
    }

    /**
     * Close everything, newest first. Idempotent: a second call does nothing, so this is safe both in a
     * {@code finally} and in a shutdown path that may also have been reached normally.
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        Throwable failure = null;
        for (Runnable action : beforeClose) {
            try {
                action.run();
            } catch (Throwable t) {
                failure = t;
            }
        }
        try {
            quiesce.run();
        } catch (Throwable t) {
            if (failure == null) {
                failure = t;
            } else {
                failure.addSuppressed(t);
            }
        }
        for (int i = resources.size() - 1; i >= 0; i--) {
            Held held = resources.get(i);
            if (held.lane() != null && inside.test(held.lane())) {
                LOG.error("{} is left open: its lane, {}, is still inside a handler after the time it was given to stop",
                        held.resource().getClass().getName(), held.lane());
                continue;
            }
            try {
                held.resource().close();
            } catch (Throwable t) {
                if (failure == null) {
                    failure = t;
                } else if (t != failure) {
                    failure.addSuppressed(t);
                }
            }
        }
        resources.clear();
        if (failure instanceof RuntimeException e) {
            throw e;
        }
        if (failure instanceof Error e) {
            throw e;
        }
        if (failure != null) {
            // A checked exception from a close, which the container's own signature cannot declare. Wrapped
            // rather than swallowed: shutdown has already completed by this point, so the only question left
            // is whether anyone hears about it.
            throw new IllegalStateException("shutdown failed", failure);
        }
    }
}

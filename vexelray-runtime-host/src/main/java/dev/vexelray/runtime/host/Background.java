package dev.vexelray.runtime.host;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Wiring;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * A headless runtime launched in the background of a process that is not its own: an application calls a library, and
 * the library runs a runtime to do its work. {@link Headless#launch} gives the runtime its caller's thread until it
 * ends; this gives it a thread of its own, and returns once it runs.
 *
 * <pre>{@code
 * try (Background client = Background.launch(new ClientWiring(), Duration.ofSeconds(30), "--connect.server.address=" + at)) {
 *     ...
 * }
 * }</pre>
 *
 * <p>The process stays the application's, as it stays a parent's when a child runs in its JVM
 * ({@link Headless#spawned}): no fault policy and no signal hook are installed, logging is left as it is, and the end
 * of the runtime does not exit the process. So nothing closes the runtime but {@link #stop} or {@link #close}:
 * <ul>
 *   <li>its threads keep the JVM running until it is stopped;</li>
 *   <li>a JVM that exits by a signal or {@code System.exit} ends it as a kill would;</li>
 *   <li>its watchdog still halts the process on a stall, as an in-JVM child's does.</li>
 * </ul>
 *
 * <p>Tests of a runtime use {@code Runtimes}, in {@code -link}, which also records what its bus carries.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Background implements AutoCloseable {

    /** How long {@link #close} waits for an orderly close. */
    public static final Duration CLOSE = Duration.ofSeconds(60);

    private final String name;
    /** The host once its parts are built: what a start that takes too long is stopped by. */
    private final CompletableFuture<HeadlessHost> built = new CompletableFuture<>();
    private final CompletableFuture<HeadlessHost> running = new CompletableFuture<>();
    private final CompletableFuture<Integer> ended = new CompletableFuture<>();

    private Background(String name) {
        this.name = name;
    }

    /**
     * Launch {@code wiring} with {@code args}, as its command line would, and return once it runs.
     *
     * @param within how long to wait for it to run; one that takes longer is stopped as soon as it can be
     * @throws IllegalStateException if it ended instead of running, or did not run in time: its message has the
     *                               runtime's name and exit status, and its cause is what the wiring threw, if it did
     */
    public static Background launch(Wiring wiring, Duration within, String... args) {
        return launch(Headless.host(), wiring, within, args);
    }

    /** {@link #launch(Wiring, Duration, String...)}, with {@code headless}'s stages, calls and driver. */
    public static Background launch(Headless headless, Wiring wiring, Duration within, String... args) {
        Objects.requireNonNull(within, "within");
        Background b = new Background(wiring.info().name());
        String[] given = args.clone();
        headless.spawned()
                .at(Headless.Point.BUILT, b.built::complete)
                .at(Headless.Point.RUNNING, b.running::complete);
        Thread.ofPlatform().name("vexel-background-" + b.name).start(() -> {
            try {
                b.ended.complete(headless.launch(wiring, given));
            } catch (Throwable t) {
                b.ended.completeExceptionally(t);
            }
        });
        b.awaitRunning(within);
        return b;
    }

    private void awaitRunning(Duration within) {
        try {
            CompletableFuture.anyOf(running, ended).get(within.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            abandon();
            throw new IllegalStateException(name + " did not start within " + within.toMillis() + " ms", e);
        } catch (InterruptedException e) {
            abandon();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while " + name + " started", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(name + " could not start: " + e.getCause(), e.getCause());
        }
        if (!running.isDone()) {
            throw new IllegalStateException(name + " did not start: it ended with status " + ended.join()
                    + ", and the log says why");
        }
    }

    /** Stop a runtime nobody will hold, once it has a host to stop. */
    private void abandon() {
        built.thenAccept(HeadlessHost::stop);
    }

    /** Its host: to publish on its bus, or to read a setting. */
    public HeadlessHost host() {
        return running.join();
    }

    /**
     * Its exit status, once it has ended: by {@link #stop}, or by itself (a required child lost, a part that stopped
     * it). Completed exceptionally if it ended by throwing. Completing or cancelling it does nothing to the runtime.
     */
    public CompletableFuture<Integer> ended() {
        return ended.copy();
    }

    /**
     * Begin the orderly close if it has not ended, and return its exit status once it has closed. Idempotent. Not from
     * a part of the runtime itself, which would wait for its own end.
     *
     * @throws IllegalStateException if it has not closed {@code within} the time, or it ended by throwing
     */
    public int stop(Duration within) {
        running.join().stop();
        try {
            return ended.get(within.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IllegalStateException(name + " did not close within " + within.toMillis() + " ms", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while " + name + " closed", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(name + " ended by throwing: " + e.getCause(), e.getCause());
        }
    }

    /**
     * {@link #stop} within {@link #CLOSE}.
     *
     * @throws IllegalStateException also if its exit status is not 0
     */
    @Override
    public void close() {
        int status = stop(CLOSE);
        if (status != 0) {
            throw new IllegalStateException(name + " closed with status " + status + ", and the log says why");
        }
    }
}

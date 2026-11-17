package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Hook;
import dev.vexelray.runtime.api.Stability;
import sibarum.probe.Log;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * The runtime's lifecycle: named stages, the hooks registered for each, and firing them in order on the right thread
 * (clean-slate plan §2.9).
 *
 * <p><b>The same pattern for any kind of executable.</b> Every runtime has {@link #STARTED}, {@link #STOPPING} and
 * {@link #STOPPED}. A kind of executable adds its own stages ({@link #declare}), a GUI's {@code window-opened}, a
 * server's {@code listening}, a CLI's {@code args-parsed}, and its host fires them by name ({@link #fire}). A part hooks
 * any of them the same way: the generated wiring registers each hook method as a direct method reference, in
 * construction order, with {@link #on}. Nothing is looked up, so nothing is reflected.
 *
 * <p><b>Order and thread are the stage's</b>, not the hook's. A {@link Order#FORWARD} stage runs its hooks in
 * registration order, which is construction order; a {@link Order#REVERSE} one runs them backwards, as the
 * {@link Disposer} closes. A hook registered with an executor ({@link #on(String, String, Executor, Runnable)}) runs on
 * it and is waited for, at most {@link #ownBound()}: that is how a daemon's hook runs on the daemon's own thread and
 * keeps its confinement rule ({@link Daemons#hook}). Without one it runs on the thread that fired the stage.
 *
 * <p><b>Failure is the stage's too.</b> A {@link Failure#HALT} stage stops at the first hook that throws and throws
 * {@link Failed}, which the host hands to the fault policy: a runtime that could not start does not run half-started.
 * A {@link Failure#CONTINUE} stage runs every hook whatever the others did and returns what failed, so one daemon's
 * bad flush does not keep the rest from reaching disk.
 *
 * <p>Each stage fires at most once: a stage is a point in a runtime's life, not an event stream. What happens many
 * times is a message.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Lifecycle {

    private static final Log LOG = Log.of("runtime.lifecycle");

    /** The order a stage's hooks run in. */
    public enum Order {
        /** Registration order, which is construction order: what was built first is told first. */
        FORWARD,
        /** The reverse, as the {@link Disposer} closes: what was built last is told first. */
        REVERSE
    }

    /** What a stage does when a hook throws. */
    public enum Failure {
        /** Stop at the first failure and throw {@link Failed}. For stages on the way up. */
        HALT,
        /** Run every hook and return what failed. For stages on the way down. */
        CONTINUE
    }

    /**
     * A point in a runtime's life that hooks can be registered for.
     *
     * @param name    lower case words joined by {@code -}: what a {@link Hook} annotation names
     * @param order   the order its hooks run in
     * @param failure what a throwing hook does to the rest
     */
    public record Stage(String name, Order order, Failure failure) {

        private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9]*(-[a-z0-9]+)*");

        public Stage {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(order, "order");
            Objects.requireNonNull(failure, "failure");
            if (!NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("a stage's name is lower case words joined by '-': '" + name + "'");
            }
        }
    }

    /** {@value Hook#STARTED}: every part built, every daemon's thread running, before any first delivery. */
    public static final Stage STARTED = new Stage(Hook.STARTED, Order.FORWARD, Failure.HALT);

    /** {@value Hook#STOPPING}: the orderly close has begun, before the bounded wait for daemons. */
    public static final Stage STOPPING = new Stage(Hook.STOPPING, Order.REVERSE, Failure.CONTINUE);

    /** {@value Hook#STOPPED}: every daemon has ended, before parts are closed. */
    public static final Stage STOPPED = new Stage(Hook.STOPPED, Order.REVERSE, Failure.CONTINUE);

    /** The stages every runtime has, whatever kind of executable it is. */
    public static final List<Stage> BUILT_IN = List.of(STARTED, STOPPING, STOPPED);

    /**
     * For a provided value whose class the project does not own, and so cannot annotate: told every stage, by name, on
     * the thread that fired it. The wiring registers one for each provided value that implements it.
     */
    @FunctionalInterface
    public interface Aware {
        void stage(String stage) throws Exception;
    }

    /** A hook that threw, or that its executor did not run within the bound. */
    public record Failed(String stage, String part, Throwable cause) {
        @Override
        public String toString() {
            return part + " failed in its " + stage + " hook: " + (cause.getMessage() == null
                    ? cause.getClass().getName() : cause.getMessage());
        }
    }

    /** Thrown by {@link #fire} on a {@link Failure#HALT} stage: the first hook that failed. */
    public static final class HaltedStage extends RuntimeException {
        private final Failed failed;

        HaltedStage(Failed failed) {
            super(failed.toString(), failed.cause());
            this.failed = failed;
        }

        public Failed failed() {
            return failed;
        }
    }

    /** One registration: whose, and how to run it. */
    private record Registered(String part, Executor on, Task task) {
    }

    /** A hook body, allowed to throw, since an {@link Aware} may. */
    @FunctionalInterface
    private interface Task {
        void run() throws Exception;
    }

    private final Map<String, Stage> stages = new LinkedHashMap<>();
    private final Map<String, List<Registered>> hooks = new LinkedHashMap<>();
    private final Map<String, Boolean> fired = new LinkedHashMap<>();
    private final Duration ownBound;

    /** A lifecycle with the built-in stages, waiting at most five seconds for a hook on another thread. */
    public Lifecycle() {
        this(Duration.ofSeconds(5));
    }

    /**
     * A lifecycle with the built-in stages.
     *
     * @param ownBound how long {@link #fire} waits for a hook registered with an executor, before counting it failed
     */
    public Lifecycle(Duration ownBound) {
        this.ownBound = Objects.requireNonNull(ownBound, "ownBound");
        for (Stage s : BUILT_IN) {
            declare(s);
        }
    }

    /** How long a hook run on another thread is waited for. */
    public Duration ownBound() {
        return ownBound;
    }

    /**
     * Declare a stage this kind of executable fires, before anything registers for it. A profile's stages are declared
     * by its host, from the same list the profile hands the processor, so a hook for a stage the host never declared
     * fails the start, naming the stage, instead of never running.
     *
     * @throws IllegalArgumentException when a stage of that name is already declared differently
     */
    public synchronized Lifecycle declare(Stage stage) {
        Stage was = stages.putIfAbsent(stage.name(), stage);
        if (was != null && !was.equals(stage)) {
            throw new IllegalArgumentException("stage '" + stage.name() + "' is already declared as " + was);
        }
        hooks.putIfAbsent(stage.name(), new ArrayList<>());
        return this;
    }

    /** The declared stages, built-in first, in the order they were declared. */
    public synchronized List<Stage> stages() {
        return List.copyOf(stages.values());
    }

    /** Whether {@code stage} has been fired. */
    public synchronized boolean fired(String stage) {
        return fired.getOrDefault(stage, false);
    }

    /** Register {@code hook} for {@code stage}, run on the thread that fires it. {@code part} is what a failure names. */
    public void on(String stage, String part, Runnable hook) {
        Objects.requireNonNull(hook, "hook");
        register(stage, part, null, hook::run);
    }

    /**
     * Register {@code hook} for {@code stage}, run on {@code on} and waited for: what keeps a hook on its part's own
     * thread. {@code part} is what a failure names.
     */
    public void on(String stage, String part, Executor on, Runnable hook) {
        Objects.requireNonNull(on, "on");
        Objects.requireNonNull(hook, "hook");
        register(stage, part, on, hook::run);
    }

    /** Register {@code aware} for every stage declared now or later, by name, on the thread that fires it. */
    public synchronized void aware(String part, Aware aware) {
        Objects.requireNonNull(part, "part");
        Objects.requireNonNull(aware, "aware");
        awares.put(part, aware);
    }

    /** Every {@link Aware}, by part, in registration order. */
    private final Map<String, Aware> awares = new LinkedHashMap<>();

    private synchronized void register(String stage, String part, Executor on, Task task) {
        Objects.requireNonNull(part, "part");
        List<Registered> list = hooks.get(stage);
        if (list == null) {
            throw new IllegalArgumentException(part + " hooks stage '" + stage + "', which this runtime does not have"
                    + " (declared: " + String.join(", ", stages.keySet()) + "): its profile declares the stage and"
                    + " its host must declare and fire it");
        }
        if (fired(stage)) {
            throw new IllegalStateException(part + " hooks stage '" + stage + "', which has already fired");
        }
        list.add(new Registered(part, on, task));
    }

    /**
     * Fire {@code stage}: run its hooks in the stage's order, each on its executor or this thread.
     *
     * @return the hooks that failed; always empty for a {@link Failure#HALT} stage, which throws instead
     * @throws HaltedStage            on a {@link Failure#HALT} stage, at its first failure
     * @throws IllegalArgumentException for a stage never declared
     * @throws IllegalStateException    when the stage has already fired
     */
    public List<Failed> fire(String stage) {
        Stage s;
        List<Registered> run;
        synchronized (this) {
            s = stages.get(stage);
            if (s == null) {
                throw new IllegalArgumentException("stage '" + stage + "' was never declared");
            }
            if (fired(stage)) {
                throw new IllegalStateException("stage '" + stage + "' has already fired: a stage fires once");
            }
            fired.put(stage, true);
            run = new ArrayList<>(hooks.get(stage));
            awares.forEach((part, a) -> run.add(new Registered(part, null, () -> a.stage(stage))));
        }
        if (s.order() == Order.REVERSE) {
            java.util.Collections.reverse(run);
        }
        List<Failed> failed = new ArrayList<>();
        for (Registered r : run) {
            Throwable cause = runOne(r);
            if (cause == null) {
                continue;
            }
            Failed f = new Failed(stage, r.part(), cause);
            if (s.failure() == Failure.HALT) {
                throw new HaltedStage(f);
            }
            LOG.error("{}", f);
            failed.add(f);
        }
        return failed;
    }

    /** Run one hook where it belongs; what it threw, or null. */
    private Throwable runOne(Registered r) {
        if (r.on() == null) {
            try {
                r.task().run();
                return null;
            } catch (Exception | Error e) {
                return e;
            }
        }
        CompletableFuture<Void> done = new CompletableFuture<>();
        try {
            r.on().execute(() -> {
                try {
                    r.task().run();
                    done.complete(null);
                } catch (Throwable e) {
                    done.completeExceptionally(e);
                }
            });
            done.get(ownBound.toNanos(), TimeUnit.NANOSECONDS);
            return null;
        } catch (ExecutionException e) {
            return e.getCause();
        } catch (TimeoutException e) {
            return new TimeoutException("did not run within " + ownBound.toMillis() + " ms on its own thread");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return e;
        } catch (RuntimeException e) {
            return e;   // the executor refused it
        }
    }
}

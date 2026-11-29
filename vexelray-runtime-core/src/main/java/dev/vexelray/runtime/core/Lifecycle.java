package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Hook;
import dev.vexelray.runtime.api.Stability;
import sibarum.atchung.Atchung;
import sibarum.atchung.Sender;
import sibarum.atchung.Topic;
import sibarum.probe.Cause;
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
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * The runtime's lifecycle: named stages, the hooks registered for each, and firing them in order on the right thread
 * (clean-slate plan §2.9, §2.9.1).
 *
 * <p><b>The same pattern for any kind of executable.</b> Every runtime has {@link #STARTED}, {@link #STOPPING} and
 * {@link #STOPPED}. A kind of executable adds its own stages ({@link #declare}), a GUI's {@code window-opened}, a
 * server's {@code listening}, a CLI's {@code args-parsed}, and its host fires them by name ({@link #fire}). A part hooks
 * any of them the same way: the generated wiring registers each hook method as a direct method reference, in
 * the plan's hook order, with {@link #on}. Nothing is looked up, so nothing is reflected.
 *
 * <p><b>Order and thread are the stage's</b>, not the hook's. A {@link Order#FORWARD} stage runs its hooks in
 * registration order, which is the plan's hook order (construction order, with {@code @Daemon(after)}); a
 * {@link Order#REVERSE} one runs them backwards, as the {@link Disposer} closes. A hook registered with an executor
 * ({@link #on(String, String, Executor, Runnable)}) runs on it and is waited for, at most {@link #ownBound()} or the
 * bound it was registered with: that is how a daemon's hook runs on the daemon's own thread and keeps its confinement
 * rule ({@link Daemons#hook}). Without one it runs on the thread that fired the stage.
 *
 * <p><b>Failure is the stage's too.</b> A {@link Failure#HALT} stage stops at the first hook that throws and throws
 * {@link Failed}, which the host hands to the fault policy: a runtime that could not start does not run half-started.
 * A {@link Failure#CONTINUE} stage runs every hook whatever the others did and returns what failed, so one daemon's
 * bad flush does not keep the rest from reaching disk.
 *
 * <p><b>A payload is the stage's</b> ({@link Stage#payload}): {@link #fire(String, Object)} hands it to every hook
 * registered with {@link #on(String, String, Class, Consumer)}, and a hook that does not want it is registered as a
 * {@link Runnable}. The built-in three carry none.
 *
 * <p><b>Once, or each time</b> ({@link Fires}). A {@link Fires#ONCE} stage fires at most once: a point in a runtime's
 * life. A {@link Fires#EACH} stage, a window opened or a peer lost, is a message: it fires after {@code started} any
 * number of times, each with its payload, published on the stage's {@link #topic}, and a hook for it is a mailbox
 * ({@link Daemons#hook(Lifecycle, Daemons.Daemon, String, Class, Consumer)}, {@link Inboxes#hook}), heard in arrival order with the rest of the
 * part's mail and not waited for.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Lifecycle {

    private static final Log LOG = Log.of("runtime.lifecycle");

    /** The order a stage's hooks run in. */
    public enum Order {
        /** Registration order, which is the plan's hook order: what was built (or listed in {@code after}) first is told first. */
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

    /** How often a stage fires (plan §2.9.1, A4). */
    public enum Fires {
        /** At most once: a point in the runtime's life. Its hooks are run in order and waited for. */
        ONCE,
        /** Any number of times after {@code started}, each with a payload: a message in each hooking part's mailbox. */
        EACH
    }

    /**
     * A point in a runtime's life that hooks can be registered for.
     *
     * @param name    lower case words joined by {@code -}: what a {@link Hook} annotation names
     * @param order   the order its hooks run in; {@link Order#FORWARD} for an {@link Fires#EACH} stage, where it means
     *                nothing
     * @param failure what a throwing hook does to the rest; {@link Failure#HALT} for an {@link Fires#EACH} stage, whose
     *                throwing hook goes to the fault policy as a throwing delivery does
     * @param payload what it hands its hooks, or {@code Void.class} for nothing
     * @param fires   once, or each time
     */
    public record Stage(String name, Order order, Failure failure, Class<?> payload, Fires fires) {

        private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9]*(-[a-z0-9]+)*");

        public Stage {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(order, "order");
            Objects.requireNonNull(failure, "failure");
            Objects.requireNonNull(payload, "payload");
            Objects.requireNonNull(fires, "fires");
            if (!NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("a stage's name is lower case words joined by '-': '" + name + "'");
            }
            if (fires == Fires.EACH && payload == Void.class) {
                throw new IllegalArgumentException("stage '" + name + "' fires each time and carries nothing: a stage"
                        + " that happens many times says what happened, so it has a payload");
            }
            if (fires == Fires.EACH && (order != Order.FORWARD || failure != Failure.HALT)) {
                throw new IllegalArgumentException("stage '" + name + "' fires each time, so it is a message: arrival"
                        + " order and the fault policy are its, not an order or a failure of its own");
            }
        }

        /** A stage that fires once and carries nothing, as the built-in three. */
        public Stage(String name, Order order, Failure failure) {
            this(name, order, failure, Void.class, Fires.ONCE);
        }

        /** A stage that fires once and hands its hooks {@code payload}. */
        public Stage(String name, Order order, Failure failure, Class<?> payload) {
            this(name, order, failure, payload, Fires.ONCE);
        }

        /** A stage that fires any number of times after {@code started}, each time with a {@code payload}. */
        public static Stage each(String name, Class<?> payload) {
            return new Stage(name, Order.FORWARD, Failure.HALT, payload, Fires.EACH);
        }

        /** Whether it carries a payload. */
        public boolean carries() {
            return payload != Void.class;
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
     * For a provided value whose class the project does not own, and so cannot annotate: told every stage that fires
     * once, by name, on the thread that fired it. The wiring registers one for each provided value that implements it.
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

    /** One registration: whose, how to run it, and how long to wait for it on another thread (null: the own bound). */
    private record Registered(String part, Executor on, Duration bound, Task task) {
    }

    /** A hook body, handed the stage's payload (null for none), allowed to throw, since an {@link Aware} may. */
    @FunctionalInterface
    private interface Task {
        void run(Object payload) throws Exception;
    }

    private final Map<String, Stage> stages = new LinkedHashMap<>();
    private final Map<String, List<Registered>> hooks = new LinkedHashMap<>();
    private final Map<String, Boolean> fired = new LinkedHashMap<>();
    private final Map<String, Topic<?>> topics = new LinkedHashMap<>();
    private final Map<String, Sender<?>> senders = new LinkedHashMap<>();
    private final Duration ownBound;
    private final Atchung bus;

    /** A lifecycle with the built-in stages, waiting at most five seconds for a hook on another thread. */
    public Lifecycle() {
        this(Duration.ofSeconds(5));
    }

    /**
     * A lifecycle with the built-in stages and no bus, so a stage that fires each time can be declared and hooked but
     * not fired.
     *
     * @param ownBound how long {@link #fire} waits for a hook registered with an executor, before counting it failed
     */
    public Lifecycle(Duration ownBound) {
        this(ownBound, null);
    }

    /**
     * A lifecycle with the built-in stages, firing a stage that fires each time on {@code bus}.
     *
     * @param ownBound how long {@link #fire} waits for a hook registered with an executor, before counting it failed
     * @param bus      the runtime's bus, or null
     */
    public Lifecycle(Duration ownBound, Atchung bus) {
        this.ownBound = Objects.requireNonNull(ownBound, "ownBound");
        this.bus = bus;
        for (Stage s : BUILT_IN) {
            declare(s);
        }
    }

    /** How long a hook run on another thread is waited for, unless it was registered with a bound of its own. */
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
        if (stage.fires() == Fires.EACH) {
            topics.computeIfAbsent(stage.name(), n -> Topic.edge(STAGE_TOPIC + n, stage.payload()));
        }
        return this;
    }

    /** What a stage's topic is named by: {@code "stage window-opened"}. */
    private static final String STAGE_TOPIC = "stage ";

    /**
     * Whether {@code topic} is a stage's that fires each time: the runtime's, heard by a hook, so not one a component's
     * {@code @Hears} lists.
     */
    public static boolean isStageTopic(Topic<?> topic) {
        return topic.name().startsWith(STAGE_TOPIC);
    }

    /** The declared stages, built-in first, in the order they were declared. */
    public synchronized List<Stage> stages() {
        return List.copyOf(stages.values());
    }

    /** The stage named {@code name}. @throws IllegalArgumentException when none is declared */
    public synchronized Stage stage(String name) {
        Stage s = stages.get(name);
        if (s == null) {
            throw new IllegalArgumentException("stage '" + name + "' was never declared (declared: "
                    + String.join(", ", stages.keySet()) + "): its profile declares the stage and its host must"
                    + " declare and fire it");
        }
        return s;
    }

    /**
     * The topic a stage that fires each time is published on: what a hook for it is a mailbox on.
     *
     * @throws IllegalArgumentException for a stage that is not declared, fires once, or carries another type
     */
    @SuppressWarnings("unchecked")
    public synchronized <P> Topic<P> topic(String stage, Class<P> payload) {
        Stage s = stage(stage);
        if (s.fires() != Fires.EACH) {
            throw new IllegalArgumentException("stage '" + stage + "' fires once, so it has no topic: its hooks are"
                    + " registered with on(...)");
        }
        payloadIs(s, payload, "a hook for it");
        return (Topic<P>) topics.get(stage);
    }

    /** Whether {@code stage} has been fired; for a stage that fires each time, whether it has fired at all. */
    public synchronized boolean fired(String stage) {
        return fired.getOrDefault(stage, false);
    }

    /** Register {@code hook} for {@code stage}, run on the thread that fires it. {@code part} is what a failure names. */
    public void on(String stage, String part, Runnable hook) {
        Objects.requireNonNull(hook, "hook");
        register(stage, part, null, null, null, p -> hook.run());
    }

    /**
     * Register {@code hook} for {@code stage}, run on {@code on} and waited for at most {@link #ownBound}: what keeps a
     * hook on its part's own thread. {@code part} is what a failure names.
     */
    public void on(String stage, String part, Executor on, Runnable hook) {
        on(stage, part, on, null, hook);
    }

    /**
     * Register {@code hook} for {@code stage}, run on {@code on} and waited for at most {@code bound} (null: the
     * {@link #ownBound}). A daemon's {@code started} hook is waited for as long as its stall (plan §2.9.1, B6).
     */
    public void on(String stage, String part, Executor on, Duration bound, Runnable hook) {
        Objects.requireNonNull(on, "on");
        Objects.requireNonNull(hook, "hook");
        register(stage, part, on, bound, null, p -> hook.run());
    }

    /** Register {@code hook} for {@code stage}, handed its payload of type {@code payload}, on the thread that fires it. */
    public <P> void on(String stage, String part, Class<P> payload, Consumer<P> hook) {
        Objects.requireNonNull(hook, "hook");
        register(stage, part, null, null, payload, p -> hook.accept(payload.cast(p)));
    }

    /** As {@link #on(String, String, Class, Consumer)}, run on {@code on} and waited for at most {@code bound}. */
    public <P> void on(String stage, String part, Executor on, Duration bound, Class<P> payload, Consumer<P> hook) {
        Objects.requireNonNull(on, "on");
        Objects.requireNonNull(hook, "hook");
        register(stage, part, on, bound, payload, p -> hook.accept(payload.cast(p)));
    }

    /** Register {@code aware} for every stage that fires once, declared now or later, by name, on the firing thread. */
    public synchronized void aware(String part, Aware aware) {
        Objects.requireNonNull(part, "part");
        Objects.requireNonNull(aware, "aware");
        awares.put(part, aware);
    }

    /** Every {@link Aware}, by part, in registration order. */
    private final Map<String, Aware> awares = new LinkedHashMap<>();

    /** Each part's {@code after}: the parts whose hooks run before its own on a forward stage. */
    private final Map<String, List<String>> after = new LinkedHashMap<>();

    /**
     * Order {@code part}'s hooks after {@code before}'s on every forward stage that fires once, and before them on every
     * reverse one: what {@code @Daemon(after = ...)} generates (plan §2.9.1, B1–B3). Otherwise registration order
     * stands, and a part listed here that hooks nothing for a stage holds nothing up in it.
     *
     * @throws IllegalArgumentException when it closes a loop of {@code after}s
     */
    public synchronized void after(String part, List<String> before) {
        Objects.requireNonNull(part, "part");
        List<String> list = after.computeIfAbsent(part, p -> new ArrayList<>());
        for (String b : before) {
            Objects.requireNonNull(b, "before");
            if (follows(b, part, new java.util.HashSet<>())) {
                throw new IllegalArgumentException(part + " is to come after " + b + ", which comes after " + part
                        + " already: a loop of afters has no order");
            }
            if (!list.contains(b)) {
                list.add(b);
            }
        }
    }

    /** Whether {@code part} comes after {@code other}, directly or through others. */
    private boolean follows(String part, String other, java.util.Set<String> seen) {
        if (part.equals(other)) {
            return true;
        }
        if (!seen.add(part)) {
            return false;
        }
        for (String b : after.getOrDefault(part, List.of())) {
            if (follows(b, other, seen)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code run} in registration order, each part's hooks moved after those of the parts it comes after: at each
     * step, the first hook in registration order whose part waits for no part with a hook still to run.
     */
    private List<Registered> ordered(List<Registered> run) {
        if (after.isEmpty()) {
            return run;
        }
        List<Registered> left = new ArrayList<>(run);
        List<Registered> out = new ArrayList<>(run.size());
        while (!left.isEmpty()) {
            Registered next = null;
            for (Registered r : left) {
                if (waitsFor(r.part(), left).isEmpty()) {
                    next = r;
                    break;
                }
            }
            if (next == null) {        // after() refuses a loop, so this is not reached; keep registration order
                out.addAll(left);
                break;
            }
            left.remove(next);
            out.add(next);
        }
        return out;
    }

    /** The parts {@code part} comes after, directly or through others, that still have a hook in {@code left}. */
    private List<String> waitsFor(String part, List<Registered> left) {
        List<String> waiting = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        java.util.ArrayDeque<String> todo = new java.util.ArrayDeque<>(after.getOrDefault(part, List.of()));
        while (!todo.isEmpty()) {
            String b = todo.pop();
            if (!seen.add(b)) {
                continue;
            }
            for (Registered r : left) {
                if (r.part().equals(b)) {
                    waiting.add(b);
                    break;
                }
            }
            todo.addAll(after.getOrDefault(b, List.of()));
        }
        return waiting;
    }

    private synchronized void register(String stage, String part, Executor on, Duration bound, Class<?> payload,
                                       Task task) {
        Objects.requireNonNull(part, "part");
        Stage s = stages.get(stage);
        if (s == null) {
            throw new IllegalArgumentException(part + " hooks stage '" + stage + "', which this runtime does not have"
                    + " (declared: " + String.join(", ", stages.keySet()) + "): its profile declares the stage and"
                    + " its host must declare and fire it");
        }
        if (s.fires() == Fires.EACH) {
            throw new IllegalArgumentException(part + " hooks stage '" + stage + "', which fires each time: a hook for"
                    + " it is a mailbox on the stage's topic (Daemons.hook), not a registration");
        }
        if (payload != null) {
            payloadIs(s, payload, part + "'s hook");
        }
        if (fired(stage)) {
            throw new IllegalStateException(part + " hooks stage '" + stage + "', which has already fired");
        }
        list(stage).add(new Registered(part, on, bound, task));
    }

    private List<Registered> list(String stage) {
        return hooks.get(stage);
    }

    private static void payloadIs(Stage s, Class<?> payload, String who) {
        if (!s.payload().equals(payload)) {
            throw new IllegalArgumentException(who + " takes " + payload.getName() + ", but stage '" + s.name()
                    + "' hands " + (s.carries() ? s.payload().getName() : "nothing"));
        }
    }

    /**
     * Fire {@code stage}, which carries nothing: run its hooks in the stage's order, each on its executor or this
     * thread.
     *
     * @return the hooks that failed; always empty for a {@link Failure#HALT} stage, which throws instead
     * @throws HaltedStage            on a {@link Failure#HALT} stage, at its first failure
     * @throws IllegalArgumentException for a stage never declared, or one that carries a payload
     * @throws IllegalStateException    when the stage has already fired
     */
    public List<Failed> fire(String stage) {
        return fire(stage, null);
    }

    /**
     * Fire {@code stage} with {@code payload}: for a stage that fires once, run its hooks in the stage's order, each
     * on its executor or this thread; for one that fires each time, publish {@code payload} on its {@link #topic}.
     *
     * @param payload the stage's payload, or null for a stage that carries none
     * @return the hooks that failed; always empty for a {@link Failure#HALT} stage, which throws instead, and for a
     *         stage that fires each time, whose hooks are deliveries
     * @throws HaltedStage            on a {@link Failure#HALT} stage that fires once, at its first failure
     * @throws IllegalArgumentException for a stage never declared, or a payload that is not the stage's
     * @throws IllegalStateException    when a stage that fires once has already fired, or one that fires each time
     *                                  is fired before {@code started} or with no bus
     */
    public List<Failed> fire(String stage, Object payload) {
        Stage s;
        List<Registered> run;
        synchronized (this) {
            s = stages.get(stage);
            if (s == null) {
                throw new IllegalArgumentException("stage '" + stage + "' was never declared");
            }
            if (s.carries() && !s.payload().isInstance(payload)) {
                throw new IllegalArgumentException("stage '" + stage + "' hands " + s.payload().getName()
                        + ", and was fired with " + (payload == null ? "nothing" : payload.getClass().getName()));
            }
            if (!s.carries() && payload != null) {
                throw new IllegalArgumentException("stage '" + stage + "' hands nothing, and was fired with "
                        + payload.getClass().getName());
            }
            if (s.fires() == Fires.EACH) {
                return publish(s, payload);
            }
            if (fired(stage)) {
                throw new IllegalStateException("stage '" + stage + "' has already fired: a stage fires once");
            }
            fired.put(stage, true);
            run = ordered(new ArrayList<>(list(stage)));
            awares.forEach((part, a) -> run.add(new Registered(part, null, null, p -> a.stage(stage))));
        }
        if (s.order() == Order.REVERSE) {
            java.util.Collections.reverse(run);
        }
        List<Failed> failed = new ArrayList<>();
        for (Registered r : run) {
            Throwable cause = runOne(r, payload);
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

    /** A stage that fires each time: its payload, published from outside, a cause of its own naming the stage. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private List<Failed> publish(Stage s, Object payload) {
        if (!fired(STARTED.name())) {
            throw new IllegalStateException("stage '" + s.name() + "' fired before started: a stage that fires each"
                    + " time happens to a running runtime");
        }
        if (bus == null) {
            throw new IllegalStateException("stage '" + s.name() + "' fires each time, and this lifecycle has no bus"
                    + " to publish it on");
        }
        fired.put(s.name(), true);
        Sender sender = senders.computeIfAbsent(s.name(), n -> Sender.outside(bus, topics.get(n),
                Cause.source("stage " + n, Cause.Kind.OTHER)));
        sender.send(payload);
        return List.of();
    }

    /** Run one hook where it belongs; what it threw, or null. */
    private Throwable runOne(Registered r, Object payload) {
        if (r.on() == null) {
            try {
                r.task().run(payload);
                return null;
            } catch (Exception | Error e) {
                return e;
            }
        }
        Duration bound = r.bound() == null ? ownBound : r.bound();
        CompletableFuture<Void> done = new CompletableFuture<>();
        try {
            r.on().execute(() -> {
                try {
                    r.task().run(payload);
                    done.complete(null);
                } catch (Throwable e) {
                    done.completeExceptionally(e);
                }
            });
            done.get(bound.toNanos(), TimeUnit.NANOSECONDS);
            return null;
        } catch (ExecutionException e) {
            return e.getCause();
        } catch (TimeoutException e) {
            return new TimeoutException("did not run within " + bound.toMillis() + " ms on its own thread");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return e;
        } catch (RuntimeException e) {
            return e;   // the executor refused it
        }
    }
}

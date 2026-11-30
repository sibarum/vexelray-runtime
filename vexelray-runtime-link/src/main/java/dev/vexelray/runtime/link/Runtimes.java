package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Wiring;
import dev.vexelray.runtime.host.Headless;
import dev.vexelray.runtime.host.HeadlessHost;
import sibarum.atchung.Topic;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

/**
 * The two-runtime harness (clean-slate plan R5): a runtime and the children it spawns, run in a test as an application
 * runs them, with what crosses to the parent heard from the start and waited for by what it says, not by sleeping.
 *
 * <pre>{@code
 * try (Runtimes.Running app = Runtimes.of(new ParentWiring()).hearing(Pong.TOPIC).launch("--worker.factor=7")) {
 *     app.publish(Ping.TOPIC, new Ping("p1", 1));
 *     Pong pong = app.await(Pong.TOPIC, p -> p.n() == 7, Duration.ofSeconds(10));
 *     assertEquals(List.of(LinkState.CONNECTED), app.states("worker"));
 *     assertEquals(0, app.stop());
 * }
 * }</pre>
 *
 * <p>The runtime is launched as {@code Headless.host().spawned()} launches it: on a thread of its own, with no fault
 * policy and no signal hook, and never exiting the JVM. Its children run in its JVM or as processes, as their spawns
 * say; a child process is the test JVM's {@code java} with its class path. What the parent's bus carries is recorded
 * from before the parent starts, for each topic named by {@link Builder#hearing}, and always its links' states
 * ({@link LinkState}) and its children's ends ({@link ChildExited}).
 *
 * <p>Plain Java, no test framework: a wait that runs out throws an {@link AssertionError} saying what was heard, which
 * any framework reports as a failure. It lives in {@code -link}, not {@code -testing}, because {@code -link}'s own tests
 * use {@code -testing}, and a module cannot be on both sides.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Runtimes {

    /** How long {@link Builder#launch} waits for the runtime to run, or to fail to: a child's start bound, and more. */
    public static final Duration START = Link.START_BOUND.plusSeconds(30);

    /** How long {@link Running#stop} waits for an orderly close. */
    public static final Duration CLOSE = Duration.ofSeconds(60);

    private Runtimes() {
    }

    /** A runtime to launch, from its wiring: generated, or written by hand. */
    public static Builder of(Wiring wiring) {
        return new Builder(wiring);
    }

    /** What to hear before launching. */
    public static final class Builder {
        private final Wiring wiring;
        private final Set<Topic<?>> topics = new LinkedHashSet<>(List.of(LinkState.TOPIC, ChildExited.TOPIC));

        private Builder(Wiring wiring) {
            this.wiring = Objects.requireNonNull(wiring, "wiring");
        }

        /** Record every message on these topics of the parent's bus, from before it starts. */
        public Builder hearing(Topic<?>... topics) {
            this.topics.addAll(List.of(topics));
            return this;
        }

        /**
         * Launch it with {@code args}, and return once it runs, its children with it, or once it has ended trying: a
         * runtime that fails to start is returned {@linkplain Running#started() not started}, with its status.
         */
        public Running launch(String... args) {
            Running running = new Running(topics);
            running.launch(wiring, args.clone());
            return running;
        }
    }

    /** A launched runtime: what it heard, and its end. */
    public static final class Running implements AutoCloseable {
        private final Set<Topic<?>> topics;
        private final Map<Topic<?>, List<Object>> heard = new HashMap<>();
        private final CompletableFuture<HeadlessHost> running = new CompletableFuture<>();
        private final CompletableFuture<Integer> status = new CompletableFuture<>();
        private String name = "runtime";

        private Running(Set<Topic<?>> topics) {
            this.topics = topics;
            for (Topic<?> t : topics) {
                heard.put(t, new ArrayList<>());
            }
        }

        private void launch(Wiring wiring, String[] args) {
            name = wiring.info().name();
            Thread.ofPlatform().name("runtimes-" + name).start(() -> {
                try {
                    status.complete(Headless.host().spawned()
                            .at(Headless.Point.BUILT, this::hear)
                            .at(Headless.Point.RUNNING, running::complete)
                            .launch(wiring, args));
                } catch (Throwable t) {
                    status.completeExceptionally(t);
                }
            });
            try {
                CompletableFuture.anyOf(running, status).get(START.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                throw new AssertionError(name + " neither ran nor ended within " + START.toSeconds() + " s");
            } catch (ExecutionException e) {
                throw new AssertionError(name + " could not be launched: " + e.getCause(), e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while " + name + " started");
            }
        }

        private void hear(HeadlessHost host) {
            for (Topic<?> t : topics) {
                record(host, t);
            }
        }

        private <T> void record(HeadlessHost host, Topic<T> topic) {
            host.bus().subscribe(topic, event -> {
                synchronized (heard) {
                    heard.get(topic).add(event);
                    heard.notifyAll();
                }
            });
        }

        /** Whether it started and runs: false for one that failed to start, whose {@link #status} is already known. */
        public boolean started() {
            return running.isDone();
        }

        /** Its host: to publish, or to read a setting. Fails for a runtime that did not start. */
        public HeadlessHost host() {
            if (!running.isDone()) {
                throw new AssertionError(name + " did not start; it ended with status " + status.getNow(null));
            }
            return running.join();
        }

        /** Publish {@code message} on the parent's bus, as a part of it would. */
        public <T> void publish(Topic<T> topic, T message) {
            host().bus().publish(topic, message);
        }

        /** Everything heard on {@code topic} so far, in order. */
        @SuppressWarnings("unchecked")
        public <T> List<T> heard(Topic<T> topic) {
            synchronized (heard) {
                List<Object> list = heard.get(topic);
                if (list == null) {
                    throw new IllegalArgumentException(name + " is not hearing " + topic.name() + ": hearing(...) it"
                            + " before launch");
                }
                return (List<T>) List.copyOf(list);
            }
        }

        /** The first message heard on {@code topic}, from the start, that {@code wanted} accepts; waiting for it. */
        public <T> T await(Topic<T> topic, Predicate<? super T> wanted, Duration within) {
            List<T> found = awaitAll(topic, 1, wanted, within);
            return found.get(0);
        }

        /** The first {@code count} messages heard on {@code topic}, from the start; waiting for them. */
        public <T> List<T> await(Topic<T> topic, int count, Duration within) {
            return awaitAll(topic, count, t -> true, within);
        }

        private <T> List<T> awaitAll(Topic<T> topic, int count, Predicate<? super T> wanted, Duration within) {
            long deadline = System.nanoTime() + within.toNanos();
            synchronized (heard) {
                while (true) {
                    List<T> matching = heard(topic).stream().filter(wanted).limit(count).map(t -> (T) t).toList();
                    if (matching.size() >= count) {
                        return matching;
                    }
                    long left = deadline - System.nanoTime();
                    if (left <= 0) {
                        throw new AssertionError(name + " heard " + matching.size() + " of " + count + " wanted on "
                                + topic.name() + " within " + within.toMillis() + " ms; it heard " + heard(topic));
                    }
                    try {
                        heard.wait(Math.max(1, TimeUnit.NANOSECONDS.toMillis(left)));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError("interrupted while waiting on " + topic.name());
                    }
                }
            }
        }

        /** The states the link named {@code link} has been in, in order, as {@link LinkState} said. */
        public List<String> states(String link) {
            return heard(LinkState.TOPIC).stream().filter(s -> s.runtime().equals(link)).map(LinkState::state)
                    .toList();
        }

        /** Each end of a child the parent heard of, in order. */
        public List<ChildExited> exits() {
            return heard(ChildExited.TOPIC);
        }

        /** Wait for the end of the child named {@code link}, and return what the parent heard of it. */
        public ChildExited awaitExit(String link, Duration within) {
            return await(ChildExited.TOPIC, e -> e.runtime().equals(link), within);
        }

        /** Ask it to stop, as an operator would, and return its exit status once it has closed. */
        public int stop() {
            if (running.isDone() && !status.isDone()) {
                running.join().stop();
            }
            return status(CLOSE);
        }

        /** Wait for it to end by itself (a required child lost, a part that stopped it), and return its exit status. */
        public int status(Duration within) {
            try {
                return status.get(within.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                throw new AssertionError(name + " did not end within " + within.toSeconds() + " s");
            } catch (ExecutionException e) {
                throw new AssertionError(name + " ended by throwing: " + e.getCause(), e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting for " + name + " to end");
            }
        }

        /** Whether it has ended. */
        public boolean ended() {
            return status.isDone();
        }

        /** Stop it if it still runs, so no test leaves a runtime, or a child process, behind. */
        @Override
        public void close() {
            if (!status.isDone()) {
                stop();
            }
        }
    }
}

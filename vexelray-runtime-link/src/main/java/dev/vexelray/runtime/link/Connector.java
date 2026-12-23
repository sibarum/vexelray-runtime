package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Lifecycle;
import sibarum.elektro.queue.Action;
import sibarum.elektro.queue.Conduit;
import sibarum.elektro.queue.DefaultConduit;
import sibarum.elektro.queue.message.PeerId;
import sibarum.elektro.queue.transport.PeerListener;
import sibarum.probe.Log;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * A connect end (clean-slate plan Q23, ruled A): a runtime connecting to another's accept end, which it did not start.
 * Declared while the runtime is built ({@link Link#connect}), it connects in the runtime's {@code started} and closes in
 * its close. Its {@link LinkState} is keyed by its name.
 *
 * <ul>
 *   <li><b>Each attempt</b> is {@link LinkState#CONNECTING}: it connects, says {@link Hello} with what it carries, and
 *       waits for the answer. Welcomed, it is {@link LinkState#CONNECTED}. Refused, it is {@link LinkState#REFUSED}
 *       with why, and does not try again: the two programs do not match, and trying cannot change that.</li>
 *   <li><b>A required end</b> (the default) that is not welcomed within {@link Link#START_BOUND} fails its runtime's
 *       start, as does a refusal. One not required goes on trying.</li>
 *   <li><b>What the runtime sends</b> on a topic carried up is held while the link is not welcomed, up to
 *       {@link Link.Connect#outbox} edges and states latest per key, and sent in order once it is.</li>
 *   <li><b>A dropped link</b> is {@link LinkState#DISCONNECTED} and tried again after a backoff that doubles from
 *       {@link Child#BACKOFF} to {@link Child#BACKOFF_MAX}. Over TCP, a link silent for
 *       {@link Link#SILENCE} is dropped.</li>
 * </ul>
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Connector {

    private static final Log LOG = Log.of("runtime.link");

    private final Host host;
    private final Link.Connect spec;
    private final CompletableFuture<String> first = new CompletableFuture<>();
    private final Outbox outbox;
    private final Map<String, Action<?>> actions = new ConcurrentHashMap<>();
    private final List<Runnable> subscriptions = new ArrayList<>();
    private boolean open;
    private volatile Address address;
    private volatile Attempt current;
    private volatile boolean closing;
    private volatile long peer;
    private volatile String state = "";
    private Thread thread;

    Connector(Host host, Link.Connect spec) {
        this.host = host;
        this.spec = spec;
        this.outbox = new Outbox(spec.outbox);
    }

    void register() {
        host.lifecycle().on(Lifecycle.STARTED.name(), "connect:" + spec.name, this::start);
        host.closing(this::close);
    }

    /** The end's name. */
    public String name() {
        return spec.name;
    }

    /** Where it connects; null before it starts. */
    public String address() {
        Address a = address;
        return a == null ? null : a.toString();
    }

    /** Its {@link LinkState} now: empty before it starts. */
    public String state() {
        return state;
    }

    /** Its number on the accept end while welcomed; 0 otherwise. */
    public long peer() {
        return peer;
    }

    // ---- the runtime's started --------------------------------------------------------------------------------------

    private void start() {
        String key = Link.connectKey(spec.name);
        address = Address.parse(host.setting(key, spec.address != null ? spec.address
                : Address.byDefault(spec.transport, spec.end.isEmpty() ? spec.name : spec.end)), key);
        for (Link.Carried<?> u : spec.up) {
            held(u);
        }
        thread = Thread.ofVirtual().name("vexel-connect-" + spec.name).start(this::loop);
        if (!spec.required) {
            return;
        }
        String said = host.info().name() + "'s connect end " + spec.name;
        String refusal;
        try {
            refusal = first.get(Link.START_BOUND.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            stopTrying();
            throw new IllegalStateException(said + " was not welcomed at " + address + " within "
                    + Link.START_BOUND.toSeconds() + " s");
        } catch (ExecutionException e) {
            stopTrying();
            throw new IllegalStateException(said + " failed: " + e.getCause(), e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stopTrying();
            throw new IllegalStateException(said + " was interrupted while connecting");
        }
        if (refusal != null) {
            throw new IllegalStateException(said + " was refused at " + address + ": " + refusal);
        }
    }

    private void loop() {
        long wait = Child.BACKOFF.toMillis();
        while (!closing) {
            state(LinkState.CONNECTING, "");
            Attempt attempt = new Attempt();
            current = attempt;
            String refusal = attempt.run();
            if (refusal != null) {
                LOG.error("{}'s connect end {} is refused at {}: {}", host.info().name(), spec.name, address, refusal);
                state(LinkState.REFUSED, refusal);
                first.complete(refusal);
                return;
            }
            if (closing) {
                break;
            }
            if (attempt.welcomed) {
                state(LinkState.DISCONNECTED, "");
                wait = Child.BACKOFF.toMillis();
            }
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                break;
            }
            wait = Math.min(wait * 2, Child.BACKOFF_MAX.toMillis());
        }
    }

    /** One connection: connect, say hello, and carry while welcomed. */
    private final class Attempt {
        final CompletableFuture<Answer> answered = new CompletableFuture<>();
        final CompletableFuture<Void> dropped = new CompletableFuture<>();
        volatile boolean welcomed;

        /** The refusal, if refused; null when it ended otherwise. */
        String run() {
            Conduit c = new DefaultConduit(host.info().name(), address.connecting(spec.beat, spec.silence),
                    spec.registry());
            c.subscribe(Link.ANSWER, (a, context) -> answered.complete(a));
            for (Link.Carried<?> d : spec.down) {
                inbound(c, d);
            }
            c.addPeerListener(new PeerListener() {
                @Override
                public void onConnected(PeerId p) {
                }

                @Override
                public void onDisconnected(PeerId p) {
                    answered.completeExceptionally(new IllegalStateException("the link dropped"));
                    dropped.complete(null);
                }
            });
            try {
                if (closing) {
                    return null;
                }
                c.start().toCompletableFuture().get(Link.START_BOUND.toMillis(), TimeUnit.MILLISECONDS);
                c.action(Link.HELLO).emit(new Hello(host.info().name(), spec.end,
                        Carries.write(Carries.of(spec.up, spec.down))));
                Answer a = answered.get(Link.START_BOUND.toMillis(), TimeUnit.MILLISECONDS);
                if (!a.welcome()) {
                    return a.refusal();
                }
                opened(c, a.peer());
                welcomed = true;
                state(LinkState.CONNECTED, "");
                first.complete(null);
                LOG.info("{}'s connect end {} is welcomed at {} as peer {}", host.info().name(), spec.name, address,
                        a.peer());
                dropped.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | TimeoutException | RuntimeException e) {
                LOG.debug("{}'s connect end {} at {}: {}", host.info().name(), spec.name, address, e.toString());
            } finally {
                synchronized (outbox) {
                    open = false;
                }
                peer = 0;
                c.close();
            }
            return null;
        }
    }

    // ---- what crosses ----------------------------------------------------------------------------------------------

    private <T> void inbound(Conduit c, Link.Carried<T> carried) {
        c.subscribe(carried.type(), (message, context) -> host.bus().publish(carried.topic(), message));
    }

    /** Carry {@code carried} up: sent while welcomed, held while not. */
    private <T> void held(Link.Carried<T> carried) {
        var sub = host.bus().subscribe(carried.topic(), event -> {
            synchronized (outbox) {
                if (open) {
                    try {
                        emit(carried, event);
                        return;
                    } catch (Bounded.TooLarge e) {
                        LOG.error("{}'s connect end {} could not send {}: {}", host.info().name(), spec.name,
                                carried.topic().name(), e.getMessage());
                        return;
                    } catch (RuntimeException e) {
                        open = false;       // the link dropped under the send: hold it for the next
                    }
                }
                if (!outbox.hold(carried, event) && outbox.refused() == 1) {
                    LOG.warn("{}'s connect end {} holds {} edges while it is not connected: what is sent until it"
                            + " is connected again is refused, and counted", host.info().name(), spec.name,
                            spec.outbox);
                }
            }
        });
        synchronized (subscriptions) {
            subscriptions.add(sub::close);
        }
    }

    /** Welcomed: send what was held, in order, then send as it comes. */
    private void opened(Conduit c, long id) {
        for (Link.Carried<?> u : spec.up) {
            actions.put(u.topic().name(), c.action(u.type()));
        }
        peer = id;
        synchronized (outbox) {
            outbox.drain(this::emit);
            open = true;
        }
    }

    @SuppressWarnings("unchecked")
    private void emit(Link.Carried<?> carried, Object event) {
        ((Action<Object>) actions.get(carried.topic().name())).emit(event);
    }

    /** How many messages are held now, and how many were refused: for tests. */
    int[] outboxCounts() {
        synchronized (outbox) {
            return new int[]{outbox.size(), outbox.refused()};
        }
    }

    // ---- the end ---------------------------------------------------------------------------------------------------

    private synchronized void state(String now, String why) {
        if (state.equals(LinkState.CLOSED)) {
            return;
        }
        state = now;
        host.bus().publish(LinkState.TOPIC, new LinkState(spec.name, now, why));
    }

    private void stopTrying() {
        closing = true;
        Attempt a = current;
        if (a != null) {
            a.dropped.complete(null);
            a.answered.completeExceptionally(new IllegalStateException("closing"));
        }
        Thread t = thread;
        if (t != null) {
            t.interrupt();
        }
    }

    private void close() {
        stopTrying();
        synchronized (subscriptions) {
            subscriptions.forEach(Runnable::run);
            subscriptions.clear();
        }
        Thread t = thread;
        if (t != null) {
            try {
                t.join(Duration.ofSeconds(5).toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (!state.equals(LinkState.REFUSED)) {
            state(LinkState.CLOSED, "");
        }
        int dropped;
        synchronized (outbox) {
            dropped = outbox.discard();
        }
        if (dropped > 0) {
            LOG.warn("{}'s connect end {} closes with {} message(s) held", host.info().name(), spec.name, dropped);
        }
    }

    @Override
    public String toString() {
        return "connect end " + spec.name + " of " + host.info().name() + " to " + address();
    }
}

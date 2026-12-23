package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Lifecycle;
import sibarum.elektro.queue.Action;
import sibarum.elektro.queue.Conduit;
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
 * A connect end (clean-slate plan Q23, ruled A): a runtime connecting to another's accept end, which it did not start, at
 * one address or at whichever of several welcomes it.
 * Declared while the runtime is built ({@link Link#connect}), it connects in the runtime's {@code started} and closes in
 * its close. Its {@link LinkState} is keyed by its name.
 *
 * <ul>
 *   <li><b>Each attempt</b> is {@link LinkState#CONNECTING}: it connects, says {@link Hello} with what it carries, and
 *       waits for the answer. Welcomed, it is {@link LinkState#CONNECTED}. Refused, it is {@link LinkState#REFUSED}
 *       with why, and does not try again: the two programs do not match, and trying cannot change that. With several
 *       addresses that is once all have refused it, one after another; until then it goes on to the next.</li>
 *   <li><b>Several addresses</b> are tried in turn, with no wait before the next. Each has {@link Link#DIAL_BOUND} to
 *       answer the dial and {@link Link#ANSWER_BOUND} to answer the hello.</li>
 *   <li><b>A required end</b> (the default) that is not welcomed within {@link Link#START_BOUND} fails its runtime's
 *       start, as does a refusal. One not required goes on trying.</li>
 *   <li><b>What the runtime sends</b> on a topic carried up is held while the link is not welcomed, up to
 *       {@link Link.Connect#outbox} edges and states latest per key, and sent in order once it is.</li>
 *   <li><b>A dropped link</b> is {@link LinkState#DISCONNECTED} and tried again after a backoff that doubles from
 *       {@link Child#BACKOFF} to {@link Child#BACKOFF_MAX}, or to its setting ({@link Link#backoffKey}).
 *       Over TCP, a link silent for {@link Link#SILENCE} is dropped.</li>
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
    private List<Address> addresses = List.of();
    /** The one it is connected to, or tried last. */
    private volatile Address address;
    private long longest;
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

    /** Where it is connected, or tried last; null before it starts. */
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
        if (host.setting(Link.connectsKey(spec.name), (String) null) != null) {
            throw new IllegalStateException(host.info().name() + "'s connect end " + spec.name + " is one link: give its"
                    + " address in " + Link.connectKey(spec.name) + ", or declare it many");
        }
        String key = Link.connectKey(spec.name);
        addresses = addresses(key);
        address = addresses.get(0);
        longest = Link.longestBackoff(host, spec.name);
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
            throw new IllegalStateException(said + " was not welcomed at " + where() + " within "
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
            throw new IllegalStateException(said + " was refused at " + where() + ": " + refusal);
        }
    }

    /** The setting's addresses, else the declared ones, else the default. */
    private List<Address> addresses(String key) {
        List<String> given = new ArrayList<>();
        if (host.setting(key, (String) null) != null) {
            given.addAll(host.settingList(key));
        } else if (spec.address != null) {
            given.add(spec.address);
            given.addAll(spec.others);
        } else {
            given.add(Address.byDefault(spec.transport, spec.end.isEmpty() ? spec.name : spec.end));
        }
        if (given.isEmpty()) {
            throw new IllegalArgumentException(key + " is empty: a connect end needs an address, or several split on"
                    + " commas");
        }
        return given.stream().map(text -> Address.parse(text, key)).toList();
    }

    /**
     * One attempt after another. Each address is tried in turn with no wait between, and after a round in which none
     * welcomed it, it waits. A link that drops is tried again where it was first, since a drop is most often the
     * network's; a server that has gone refuses the dial, and the next is tried at once.
     */
    private void loop() {
        long wait = Math.min(Child.BACKOFF.toMillis(), longest);
        int at = 0;
        int tried = 0;
        int refusals = 0;
        while (!closing) {
            address = addresses.get(at);
            state(LinkState.CONNECTING, "");
            Attempt attempt = new Attempt(host, spec, address, spec.name, new Carrying());
            current = attempt;
            if (closing) {
                break;      // the close may have missed this one
            }
            String refusal = attempt.run();
            if (refusal != null && ++refusals == addresses.size()) {
                // Every address in turn: none of them matches, and trying cannot change that.
                LOG.error("{}'s connect end {} is refused at {}: {}", host.info().name(), spec.name, address, refusal);
                state(LinkState.REFUSED, refusal);
                first.complete(refusal);
                return;
            }
            if (closing) {
                break;
            }
            if (refusal != null) {
                LOG.warn("{}'s connect end {} is refused at {}, and tries its next address: {}", host.info().name(),
                        spec.name, address, refusal);
            } else {
                refusals = 0;
            }
            if (attempt.welcomed()) {
                state(LinkState.DISCONNECTED, "");
                wait = Math.min(Child.BACKOFF.toMillis(), longest);
                tried = 0;
            } else {
                at = (at + 1) % addresses.size();
                if (++tried < addresses.size()) {
                    continue;
                }
                tried = 0;
            }
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                break;
            }
            wait = Math.min(wait * 2, longest);
        }
    }

    private String where() {
        return String.join(" or ", addresses.stream().map(Address::toString).toList());
    }

    /** What each connection carries: all of it on the carried topics themselves. */
    private final class Carrying implements Attempt.Carrier {
        @Override
        public void inbound(Conduit c) {
            for (Link.Carried<?> d : spec.down) {
                Connector.this.inbound(c, d);
            }
        }

        @Override
        public void opened(Conduit c, long number) {
            Connector.this.opened(c, number);
            state(LinkState.CONNECTED, "");
            first.complete(null);
            LOG.info("{}'s connect end {} is welcomed at {} as peer {}", host.info().name(), spec.name, address, number);
        }

        @Override
        public void ended() {
            synchronized (outbox) {
                open = false;
            }
            peer = 0;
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
            a.drop("closing");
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

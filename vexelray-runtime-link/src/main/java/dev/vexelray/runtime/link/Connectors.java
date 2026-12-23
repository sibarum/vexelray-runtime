package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Lifecycle;
import sibarum.elektro.queue.Action;
import sibarum.elektro.queue.Conduit;
import sibarum.probe.Log;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A connect end declared many (clean-slate plan Q24, ruled A): a link to each of several accept ends, their addresses
 * chosen at launch, and each spoken to alone. Declared while the runtime is built ({@link Link.Connect#openMany}), its
 * links connect in the runtime's {@code started} and close in its close.
 *
 * <ul>
 *   <li><b>Each address</b> in the setting {@code connect.<name>.addresses} is one link, numbered by its place from 0.
 *       It is the {@link Peer} {@link Peer#at Peer.at(name, i)}, and keeps that name when it reconnects. With no
 *       addresses there are no links.</li>
 *   <li><b>A daemon uses it as an accept end:</b> what comes down a link is published on {@link Peers#from}, with its
 *       peer, and what is sent on {@link Peers#to} goes up the link it names, or up every one. So an edge may go both
 *       ways, and a daemon need not know which side opened a link.</li>
 *   <li><b>Each link has a queue and a writer of its own</b>, of {@link Link.Connect#outbox} edges, as an accept end's
 *       peer has: one that does not read holds up no one, and is reported as {@link Overflow}.</li>
 *   <li><b>What is sent to a link that is not connected is dropped</b>, and so is what was queued when it dropped. A
 *       single connect end holds it instead.</li>
 *   <li><b>A link that drops, or is refused, is tried again</b>, with {@link Connector}'s backoff. A refused one waits
 *       the longest: its accept end may be restarted with a build that matches.</li>
 *   <li><b>A link a daemon closes</b> ({@link PeerSender#close}) is {@link LinkState#DISCONNECTED} and tried again too,
 *       its backoff going on from where it was.</li>
 * </ul>
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Connectors {

    private static final Log LOG = Log.of("runtime.link");

    private final Host host;
    private final Link.Connect spec;
    private final List<String> defaults;
    private final List<Runnable> subscriptions = new ArrayList<>();
    private volatile List<One> links = List.of();
    private volatile boolean closing;
    private long longest;

    Connectors(Host host, Link.Connect spec, List<String> defaults) {
        this.host = host;
        this.spec = spec;
        this.defaults = List.copyOf(defaults);
    }

    void register() {
        host.lifecycle().on(Lifecycle.STARTED.name(), "connect:" + spec.name, this::start);
        host.closing(this::close);
    }

    /** The end's name. */
    public String name() {
        return spec.name;
    }

    /** Its links, connected or not, in the order of their addresses; empty before it starts. */
    public List<Peer> peers() {
        return links.stream().map(l -> l.peer).toList();
    }

    /** The {@link LinkState} of link {@code index} now. */
    public String state(int index) {
        return links.get(index).state;
    }

    // ---- the runtime's started --------------------------------------------------------------------------------------

    private void start() {
        String said = host.info().name() + "'s connect end " + spec.name;
        if (host.setting(Link.connectKey(spec.name), (String) null) != null) {
            throw new IllegalStateException(said + " is declared many: give its addresses in "
                    + Link.connectsKey(spec.name) + ", not " + Link.connectKey(spec.name));
        }
        longest = Link.longestBackoff(host, spec.name);
        String key = Link.connectsKey(spec.name);
        List<String> given = host.setting(key, (String) null) == null ? defaults : host.settingList(key);
        List<One> all = new ArrayList<>();
        Map<String, Integer> seen = new HashMap<>();
        for (String text : given) {
            Integer twice = seen.put(text.strip(), all.size());
            if (twice != null) {
                throw new IllegalStateException(key + " gives " + text.strip() + " twice, as " + twice + " and "
                        + all.size() + ": each address is one link");
            }
            all.add(new One(all.size(), Address.parse(text, key)));
        }
        links = List.copyOf(all);
        for (Link.Carried<?> u : spec.up) {
            outbound(u);
        }
        LOG.info("{} connects to {}", said, all.isEmpty() ? "no one: " + key + " is empty" : given);
        all.forEach(One::start);
        if (!spec.required) {
            return;
        }
        long until = System.nanoTime() + Link.START_BOUND.toNanos();
        for (One link : all) {
            link.awaitFirst(until);
        }
    }

    // ---- what crosses ----------------------------------------------------------------------------------------------

    private <T> void outbound(Link.Carried<T> carried) {
        var sub = host.bus().subscribe(Peers.to(spec.name, carried.topic()), sent -> {
            if (sent.peer() == null) {
                for (One link : links) {
                    link.offer(carried, sent.message());
                }
                return;
            }
            long i = sent.peer().id();
            if (i < 0 || i >= links.size()) {
                LOG.warn("{}'s connect end {} has no link {} to send {} to: it has {}", host.info().name(), spec.name,
                        i, carried.topic().name(), links.size());
                return;
            }
            One link = links.get((int) i);
            if (sent.message() == null) {
                link.closeByDaemon();
            } else {
                link.offer(carried, sent.message());
            }
        });
        synchronized (subscriptions) {
            subscriptions.add(sub::close);
        }
    }

    /** One link: its address, and one connection after another to it. */
    private final class One {
        final Peer peer;
        final Address address;
        final AtomicLong refused = new AtomicLong();
        final CompletableFuture<String> first = new CompletableFuture<>();
        volatile String state = "";
        volatile Connection current;
        Thread thread;

        One(int index, Address address) {
            this.peer = Peer.at(spec.name, index);
            this.address = address;
        }

        void start() {
            thread = Thread.ofVirtual().name("vexel-connect-" + peer.name()).start(this::loop);
        }

        void loop() {
            long wait = Math.min(Child.BACKOFF.toMillis(), longest);
            String refusedLast = "";
            while (!closing) {
                state(LinkState.CONNECTING, "");
                Connection connection = new Connection(this);
                current = connection;
                if (closing) {
                    break;      // the close may have missed this one
                }
                String refusal = connection.attempt.run();
                if (closing) {
                    break;
                }
                if (refusal != null) {
                    if (!refusal.equals(refusedLast)) {
                        LOG.error("{}'s connect end {} is refused at {}, and goes on trying: {}", host.info().name(),
                                peer.name(), address, refusal);
                    }
                    refusedLast = refusal;
                    state(LinkState.REFUSED, refusal);
                    first.complete(refusal);
                    wait = longest;
                } else if (connection.attempt.welcomed()) {
                    refusedLast = "";
                    state(LinkState.DISCONNECTED, "");
                    if (!connection.closedByDaemon) {
                        wait = Math.min(Child.BACKOFF.toMillis(), longest);
                    }
                }
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException e) {
                    break;
                }
                wait = Math.min(wait * 2, longest);
            }
        }

        /** Required: wait to be welcomed, until {@code until}, or fail the runtime's start. */
        void awaitFirst(long until) {
            String said = host.info().name() + "'s connect end " + peer.name();
            String refusal;
            try {
                refusal = first.get(Math.max(0, until - System.nanoTime()), TimeUnit.NANOSECONDS);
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
                stopTrying();
                throw new IllegalStateException(said + " was refused at " + address + ": " + refusal);
            }
        }

        void offer(Link.Carried<?> carried, Object message) {
            Connection c = current;
            PeerQueue queue = c == null ? null : c.queue;
            if (queue != null) {
                queue.offer(carried, message);
            }
        }

        void closeByDaemon() {
            Connection c = current;
            PeerQueue queue = c == null ? null : c.queue;
            if (queue != null) {
                c.closedByDaemon = true;
                queue.close(() -> c.attempt.drop("a daemon closed the link"));
            }
        }

        synchronized void state(String now, String why) {
            if (state.equals(LinkState.CLOSED)) {
                return;
            }
            state = now;
            host.bus().publish(LinkState.TOPIC, new LinkState(peer.name(), now, why));
        }

        void stop() {
            Connection c = current;
            if (c != null) {
                c.attempt.drop("closing");
            }
            Thread t = thread;
            if (t != null) {
                t.interrupt();
            }
        }

        void join() {
            Thread t = thread;
            if (t != null) {
                try {
                    t.join(Duration.ofSeconds(5).toMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            state(LinkState.CLOSED, "");
        }
    }

    /** One connection of one link: what comes down it, and its queue while it is welcomed. */
    private final class Connection implements Attempt.Carrier {
        final One link;
        final Attempt attempt;
        /** Opened once the link's {@code connected} is published, so nothing that came over it is heard before that. */
        final CountDownLatch said = new CountDownLatch(1);
        volatile PeerQueue queue;
        volatile boolean closedByDaemon;

        Connection(One link) {
            this.link = link;
            this.attempt = new Attempt(host, spec, link.address, link.peer.name(), this);
        }

        @Override
        public void inbound(Conduit c) {
            for (Link.Carried<?> d : spec.down) {
                inbound(c, d);
            }
        }

        private <T> void inbound(Conduit c, Link.Carried<T> carried) {
            var topic = Peers.from(spec.name, carried.topic());
            c.subscribe(carried.type(), (message, context) -> {
                try {
                    said.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                PeerQueue q = queue;
                if (q != null && !q.isClosing()) {
                    host.bus().publish(topic, new Peered<>(link.peer, message));
                }
            });
        }

        @Override
        public void opened(Conduit c, long number) {
            Map<String, Action<?>> actions = new HashMap<>();
            for (Link.Carried<?> u : spec.up) {
                actions.put(u.topic().name(), c.action(u.type()));
            }
            PeerQueue q = new PeerQueue(host, link.peer, spec.outbox, link.refused,
                    (carried, message) -> emit(actions.get(carried.topic().name()), message),
                    () -> attempt.drop("a write failed"));
            queue = q;      // before the state, so a daemon that hears it may send at once
            q.start();
            link.state(LinkState.CONNECTED, "");
            said.countDown();
            link.first.complete(null);
            LOG.info("{}'s connect end {} is welcomed at {} as peer {}", host.info().name(), link.peer.name(),
                    link.address, number);
        }

        @SuppressWarnings("unchecked")
        private void emit(Action<?> action, Object message) {
            ((Action<Object>) action).emit(message);
        }

        @Override
        public void ended() {
            PeerQueue q = queue;
            queue = null;
            said.countDown();
            if (q == null) {
                return;
            }
            int dropped = q.end();
            q.interrupt();
            if (dropped > 0) {
                LOG.warn("{}'s connect end {} dropped with {} message(s) queued for it", host.info().name(),
                        link.peer.name(), dropped);
            }
        }
    }

    // ---- the end ---------------------------------------------------------------------------------------------------

    private void stopTrying() {
        closing = true;
        links.forEach(One::stop);
    }

    private void close() {
        stopTrying();
        synchronized (subscriptions) {
            subscriptions.forEach(Runnable::run);
            subscriptions.clear();
        }
        links.forEach(One::join);
    }

    @Override
    public String toString() {
        return "connect end " + spec.name + " of " + host.info().name() + " to " + links.stream().map(l ->
                l.address.toString()).toList();
    }
}

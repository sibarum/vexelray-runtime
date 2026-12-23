package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Lifecycle;
import sibarum.elektro.queue.Action;
import sibarum.elektro.queue.Conduit;
import sibarum.elektro.queue.DefaultConduit;
import sibarum.elektro.queue.MessageContext;
import sibarum.elektro.queue.message.PeerId;
import sibarum.elektro.queue.transport.PeerListener;
import sibarum.probe.Log;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * An accept end (clean-slate plan Q23, ruled A): a runtime listening for peers it did not spawn, each a link of its own.
 * Declared while the runtime is built ({@link Link#accept}), it listens in the runtime's {@code started} and closes in
 * its close.
 *
 * <ul>
 *   <li><b>A peer says hello first</b>, listing what it carries. The lists are compared ({@link Carries}): a peer that
 *       does not match is answered with why, naming the topic, and nothing it sends is heard. One that matches is
 *       welcomed, and is {@link LinkState#CONNECTED} under its {@link Peer#name}.</li>
 *   <li><b>What a peer sends</b> on a topic carried up is published on {@link Peers#from}, with the peer, in the order
 *       that peer sent it.</li>
 *   <li><b>What a daemon sends</b> on {@link Peers#to} goes to the peer it names, or to every peer that hears the topic.
 *       Each peer has a queue of its own and a writer of its own, so a slow peer holds up no one. A queue holds
 *       {@link Link.Accept#outbox} edges, states latest per key; past that a message is refused and reported as
 *       {@link Overflow}, never waited for.</li>
 *   <li><b>A peer a daemon closes</b> ({@link PeerSender#close}) is written what was sent to it before, within
 *       {@link #CLOSE_BOUND}, and is then {@link LinkState#CLOSED}.</li>
 *   <li><b>A peer that goes</b> is {@link LinkState#LOST}, with whatever was queued for it dropped. It may connect
 *       again, as a new peer. Over TCP, so is one that has said nothing for {@link Link#SILENCE}: its
 *       machine is gone, or the way to it.</li>
 * </ul>
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Acceptor {

    private static final Log LOG = Log.of("runtime.link");

    /** How long a runtime's close waits for its daemons to hear its peers' last states. */
    private static final Duration SETTLE_BOUND = Duration.ofSeconds(2);

    /** How long a peer being closed has to be written what was sent to it before. */
    public static final Duration CLOSE_BOUND = Duration.ofSeconds(2);

    private final Host host;
    private final Link.Accept spec;
    private final List<Carries.Line> ours;
    private final AtomicLong ids = new AtomicLong();
    private final Map<Long, PeerLink> byHandle = new ConcurrentHashMap<>();
    private final Map<Long, PeerLink> byId = new ConcurrentHashMap<>();
    private final Map<String, Action<?>> actions = new ConcurrentHashMap<>();
    private final List<Runnable> subscriptions = new ArrayList<>();
    private volatile Address address;
    private volatile Conduit conduit;
    private Action<Answer> answer;
    private volatile boolean closed;

    Acceptor(Host host, Link.Accept spec) {
        this.host = host;
        this.spec = spec;
        this.ours = Carries.of(spec.up, spec.down);
    }

    void register() {
        host.lifecycle().on(Lifecycle.STARTED.name(), "accept:" + spec.name, this::start);
        host.closing(this::close);
    }

    /** The end's name. */
    public String name() {
        return spec.name;
    }

    /** Where it listens, once started: a TCP port the system picked given as the one it is. Null before. */
    public String address() {
        Address a = address;
        return a == null || conduit == null ? null : a.bound();
    }

    /** The peers welcomed and not yet gone, in no order. */
    public List<Peer> peers() {
        List<Peer> all = new ArrayList<>();
        for (PeerLink p : byId.values()) {
            all.add(p.peer);
        }
        return List.copyOf(all);
    }

    // ---- the runtime's started --------------------------------------------------------------------------------------

    private void start() {
        String key = Link.acceptKey(spec.name);
        Address a = Address.parse(host.setting(key, spec.address != null ? spec.address
                : Address.byDefault(spec.transport, spec.name)), key);
        Conduit c = new DefaultConduit(host.info().name(), a.listening(spec.beat, spec.silence), spec.registry());
        answer = c.action(Link.ANSWER);
        for (Link.Carried<?> d : spec.down) {
            actions.put(d.topic().name(), c.action(d.type()));
        }
        c.subscribe(Link.HELLO, this::hello);
        for (Link.Carried<?> u : spec.up) {
            inbound(c, u);
        }
        c.addPeerListener(new PeerListener() {
            @Override
            public void onConnected(PeerId peer) {
                // welcomed on its hello, not before
            }

            @Override
            public void onDisconnected(PeerId peer) {
                gone(peer, LinkState.LOST);
            }
        });
        address = a;
        try {
            c.start().toCompletableFuture().get(Link.START_BOUND.toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            c.close();
            Throwable cause = e instanceof java.util.concurrent.ExecutionException ? e.getCause() : e;
            throw new IllegalStateException(host.info().name() + "'s accept end " + spec.name
                    + " could not listen at " + a + ": " + cause, cause);
        }
        conduit = c;
        for (Link.Carried<?> d : spec.down) {
            outbound(d);
        }
        LOG.info("{} accepts {} at {}", host.info().name(), spec.name, a.bound());
        host.bus().publish(Listening.TOPIC, new Listening(spec.name, a.bound()));
    }

    // ---- a peer's hello ---------------------------------------------------------------------------------------------

    private void hello(Hello hello, MessageContext context) {
        PeerId handle = context.source();
        if (closed || byHandle.containsKey(handle.handle())) {
            return;
        }
        Peer peer = new Peer(spec.name, ids.incrementAndGet(), hello.runtime());
        Set<String> hears = new HashSet<>();
        String why = !hello.end().isEmpty() && !hello.end().equals(spec.name)
                ? hello.runtime() + " connects to an end named " + hello.end() + ", and this one is " + spec.name
                : Carries.judge(spec.name, hello.runtime(), Carries.read(hello.carries()), ours, hears);
        if (why != null) {
            LOG.warn("{}'s accept end {} refuses {}: {}", host.info().name(), spec.name, peer, why);
            state(peer, LinkState.REFUSED, why);
            try {
                answer.emit(new Answer(0, why), handle);
            } catch (RuntimeException e) {
                // gone already
            }
            return;
        }
        PeerLink link = new PeerLink(peer, handle, hears);
        byHandle.put(handle.handle(), link);
        byId.put(peer.id(), link);
        try {
            answer.emit(new Answer(peer.id(), ""), handle);
        } catch (RuntimeException e) {
            gone(handle, LinkState.LOST);
            return;
        }
        state(peer, LinkState.CONNECTED, "");
        link.writer = Thread.ofVirtual().name("vexel-peer-" + peer.name()).start(link::write);
        if (!conduit.peers().contains(handle)) {
            gone(handle, LinkState.LOST);      // it went while it was being welcomed
        }
        LOG.info("{}'s accept end {} welcomes {}", host.info().name(), spec.name, peer);
    }

    private void gone(PeerId handle, String state) {
        PeerLink link = byHandle.remove(handle.handle());
        if (link == null) {
            return;
        }
        byId.remove(link.peer.id());
        if (link.closing) {
            state = LinkState.CLOSED;
        }
        int dropped = link.end();
        if (dropped > 0) {
            LOG.warn("{}'s peer {} is {} with {} message(s) queued for it", host.info().name(), link.peer, state,
                    dropped);
        }
        state(link.peer, state, "");
    }

    /** Close {@code link} once what is queued for it is written, or {@link #CLOSE_BOUND} has passed. */
    private void close(PeerLink link) {
        if (!link.closing()) {
            return;
        }
        Thread.ofVirtual().name("vexel-peer-close-" + link.peer.name()).start(() -> {
            if (!link.awaitWritten(CLOSE_BOUND)) {
                LOG.warn("{} closes its peer {} with messages it did not read in {} ms", host.info().name(), link.peer,
                        CLOSE_BOUND.toMillis());
            }
            conduit.disconnect(link.handle);
            gone(link.handle, LinkState.CLOSED);
            Thread w = link.writer;
            if (w != null) {
                w.interrupt();      // an in-VM peer's full inbox holds a write its disconnect does not end
            }
        });
    }

    private void state(Peer peer, String state, String why) {
        host.bus().publish(LinkState.TOPIC, new LinkState(peer.name(), state, why));
    }

    // ---- what crosses ----------------------------------------------------------------------------------------------

    private <T> void inbound(Conduit c, Link.Carried<T> carried) {
        var topic = Peers.from(spec.name, carried.topic());
        c.subscribe(carried.type(), (message, context) -> {
            PeerLink link = byHandle.get(context.source().handle());
            if (link != null && !link.closing) {
                host.bus().publish(topic, new Peered<>(link.peer, message));
            }
        });
    }

    private <T> void outbound(Link.Carried<T> carried) {
        var sub = host.bus().subscribe(Peers.to(spec.name, carried.topic()), sent -> {
            if (sent.peer() == null) {
                for (PeerLink link : byId.values()) {
                    if (link.hears.contains(carried.topic().name())) {
                        link.offer(carried, sent.message());
                    }
                }
                return;
            }
            PeerLink link = byId.get(sent.peer().id());
            if (link != null && sent.message() == null) {
                close(link);
                return;
            }
            if (link != null && link.hears.contains(carried.topic().name())) {
                link.offer(carried, sent.message());
            }
        });
        synchronized (subscriptions) {
            subscriptions.add(sub::close);
        }
    }

    @SuppressWarnings("unchecked")
    private void emit(Link.Carried<?> carried, Object message, PeerId to) {
        ((Action<Object>) actions.get(carried.topic().name())).emit(message, to);
    }

    /** One peer: its queue, and the writer that empties it. */
    private final class PeerLink {
        final Peer peer;
        final PeerId handle;
        final Set<String> hears;
        final Outbox outbox = new Outbox(spec.outbox);
        long refused;
        boolean full;
        boolean ended;
        boolean written;
        volatile boolean closing;
        volatile Thread writer;

        PeerLink(Peer peer, PeerId handle, Set<String> hears) {
            this.peer = peer;
            this.handle = handle;
            this.hears = Set.copyOf(hears);
        }

        /** Queue {@code message}; when the queue is full, refuse it and say so, once each time it fills. */
        <T> void offer(Link.Carried<T> carried, Object message) {
            Overflow report = null;
            synchronized (this) {
                if (ended || closing) {
                    return;
                }
                @SuppressWarnings("unchecked") T typed = (T) message;
                if (outbox.hold(carried, typed)) {
                    notifyAll();
                    return;
                }
                refused++;
                if (!full) {
                    full = true;
                    report = new Overflow(peer, carried.topic().name(), Overflow.FULL, refused);
                }
            }
            LOG.warn("{}'s peer {} is sent faster than it reads: its queue of {} is full, and what is sent to it is"
                    + " refused", host.info().name(), peer, spec.outbox);
            host.bus().publish(Overflow.TOPIC, report);
        }

        void write() {
            while (true) {
                List<Outbox.Held> batch = new ArrayList<>();
                synchronized (this) {
                    while (outbox.size() == 0 && !ended && !closing) {
                        try {
                            wait();
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    if (ended || outbox.size() == 0) {
                        written = true;
                        notifyAll();
                        return;
                    }
                    outbox.drain((c, m) -> batch.add(new Outbox.Held(c, m)));
                    full = false;
                }
                for (Outbox.Held held : batch) {
                    try {
                        emit(held.carried(), held.event(), handle);
                    } catch (Bounded.TooLarge e) {
                        long n;
                        synchronized (this) {
                            n = ++refused;
                        }
                        LOG.error("{} could not send {} to {}: {}", host.info().name(), held.carried().topic().name(),
                                peer, e.getMessage());
                        host.bus().publish(Overflow.TOPIC,
                                new Overflow(peer, held.carried().topic().name(), Overflow.TOO_LARGE, n));
                    } catch (RuntimeException e) {
                        gone(handle, LinkState.LOST);     // its connection failed under the write
                        return;
                    }
                }
            }
        }

        /** Take nothing more for this peer, and let the writer finish; false if it was closing or gone already. */
        synchronized boolean closing() {
            if (closing || ended) {
                return false;
            }
            closing = true;
            notifyAll();
            return true;
        }

        /** Wait until the writer has written everything, or the peer has gone; false if {@code within} passed first. */
        synchronized boolean awaitWritten(Duration within) {
            long until = System.nanoTime() + within.toNanos();
            while (!written && !ended) {
                long left = (until - System.nanoTime() + 999_999) / 1_000_000;
                if (left <= 0) {
                    return false;
                }
                try {
                    wait(left);
                } catch (InterruptedException e) {
                    return false;
                }
            }
            return true;
        }

        /** Stop: drop what is queued and end the writer; how many were dropped. */
        synchronized int end() {
            ended = true;
            notifyAll();
            return outbox.discard();
        }
    }

    // ---- the runtime's close ----------------------------------------------------------------------------------------

    private void close() {
        closed = true;
        synchronized (subscriptions) {
            subscriptions.forEach(Runnable::run);
            subscriptions.clear();
        }
        boolean any = false;
        for (PeerLink link : List.copyOf(byHandle.values())) {
            gone(link.handle, LinkState.CLOSED);
            any = true;
        }
        Conduit c = conduit;
        if (c != null) {
            c.close();
        }
        Address a = address;
        if (a != null) {
            a.clear();
        }
        if (any) {
            host.daemons().settle(SETTLE_BOUND);
        }
    }

    @Override
    public String toString() {
        return "accept end " + spec.name + " of " + host.info().name() + " at " + address();
    }
}

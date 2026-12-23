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
import sibarum.elektro.queue.transport.Transport;
import sibarum.probe.Log;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * An accept end (clean-slate plan Q23, ruled A): a runtime listening for peers it did not spawn, each a link of its own.
 * Declared while the runtime is built ({@link Link#accept}), it listens in the runtime's {@code started} and closes in
 * its close. A daemon may close it before that and open it again, or open one declared closed, by sending {@link Listen}
 * (Q25, ruled A): it then stops accepting at once, and lets each peer go as one a daemon closes.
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

    /** Each runtime's accept ends, so one of them can say when none has the name a daemon gave. */
    private static final Map<Host, List<Acceptor>> ENDS = new ConcurrentHashMap<>();

    private final Host host;
    private final Link.Accept spec;
    private final List<Carries.Line> ours;
    private final AtomicLong ids = new AtomicLong();
    private final Map<Long, PeerLink> byId = new ConcurrentHashMap<>();
    private final List<Runnable> subscriptions = new ArrayList<>();
    private Address address;
    /** Guards what is wanted against what is, and wakes the keeper. */
    private final Object lock = new Object();
    private boolean wanted;
    private volatile Listener listener;
    /** Where it listens, or null while it does not. */
    private volatile String bound;
    private volatile Thread keeper;
    private volatile boolean closed;

    Acceptor(Host host, Link.Accept spec) {
        this.host = host;
        this.spec = spec;
        this.ours = Carries.of(spec.up, spec.down);
        this.wanted = spec.openAtStart;
    }

    void register() {
        synchronized (ENDS) {
            ENDS.computeIfAbsent(host, h -> new CopyOnWriteArrayList<>()).add(this);
        }
        // From here, so what a daemon says in its own started is heard, whichever comes first.
        subscriptions.add(host.bus().subscribe(Listen.TOPIC, this::told)::close);
        host.lifecycle().on(Lifecycle.STARTED.name(), "accept:" + spec.name, this::start);
        host.closing(this::close);
    }

    /** The end's name. */
    public String name() {
        return spec.name;
    }

    /** Where it listens: a TCP port the system picked given as the one it is. Null while it does not. */
    public String address() {
        return bound;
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
        address = Address.parse(host.setting(key, spec.address != null ? spec.address
                : Address.byDefault(spec.transport, spec.name)), key);
        try {
            if (spec.openAtStart) {
                listen();
            } else {
                tryOnce();
            }
        } catch (RuntimeException e) {
            throw new IllegalStateException(cannot(e.getMessage()), e.getCause());
        }
        for (Link.Carried<?> d : spec.down) {
            outbound(d);
        }
        if (!spec.openAtStart) {
            LOG.info("{}'s accept end {} is closed until it is told to open", host.info().name(), spec.name);
            listening("", "");
        }
        keeper = Thread.ofVirtual().name("vexel-accept-" + spec.name).start(this::keep);
    }

    private String cannot(String why) {
        return host.info().name() + "'s accept end " + spec.name + " could not listen at " + address + ": " + why;
    }

    private void listening(String at, String why) {
        host.bus().publish(Listening.TOPIC, new Listening(spec.name, at, why));
    }

    /** Listen at the address for a moment and let it go: a wrong one is found now, not when the end is first opened. */
    private void tryOnce() {
        Transport trial = address.listening(spec.beat, spec.silence);
        try {
            started(trial.start());
        } finally {
            trial.close();
        }
    }

    /** Listen, with a conduit of its own. Throws with why it cannot. */
    private void listen() {
        Listener l = new Listener();
        try {
            started(l.conduit.start());
        } catch (RuntimeException e) {
            l.conduit.close();
            throw e;
        }
        String at = address.bound();
        synchronized (lock) {
            if (!closed) {
                listener = l;
                bound = at;
            }
        }
        if (closed) {
            l.conduit.close();
            return;
        }
        LOG.info("{} accepts {} at {}", host.info().name(), spec.name, at);
        listening(at, "");
    }

    private static void started(CompletionStage<Void> starting) {
        try {
            starting.toCompletableFuture().get(Link.START_BOUND.toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            Throwable cause = e;
            while (cause.getCause() != null) {      // what the system said, under the conduit's and the transport's
                cause = cause.getCause();
            }
            throw new IllegalStateException(String.valueOf(cause), cause);
        }
    }

    // ---- told to open and to close ----------------------------------------------------------------------------------

    /** On the sender's thread: it says what is wanted, and the keeper does it. */
    private void told(Listen listen) {
        if (listen.end().equals(spec.name)) {
            synchronized (lock) {
                wanted = listen.open();
                lock.notifyAll();
            }
        } else {
            List<Acceptor> ends = ENDS.getOrDefault(host, List.of());
            if (ends.indexOf(this) == 0 && ends.stream().noneMatch(a -> a.spec.name.equals(listen.end()))) {
                LOG.error("{} is told to {} its accept end {}, and has none of that name: {}", host.info().name(),
                        listen.open() ? "open" : "close", listen.end(), ends.stream().map(Acceptor::name).toList());
            }
        }
    }

    /** Make what is be what was last told, one step after another, until the runtime closes. */
    private void keep() {
        long wait = Child.BACKOFF.toMillis();
        String said = "";
        while (true) {
            boolean open;
            synchronized (lock) {
                while (!closed && wanted == (listener != null) && said.isEmpty()) {
                    if (!waited(0)) {
                        return;
                    }
                }
                if (closed) {
                    return;
                }
                open = wanted;
            }
            if (!open) {
                if (listener != null) {
                    stop(listener);
                } else {
                    listening("", "");      // it was still trying
                }
                said = "";
                wait = Child.BACKOFF.toMillis();
                continue;
            }
            try {
                listen();
                said = "";
                wait = Child.BACKOFF.toMillis();
            } catch (RuntimeException e) {
                String why = String.valueOf(e.getMessage());
                if (!why.equals(said)) {
                    LOG.error("{}. It tries again until it can, or is told to close", cannot(why));
                    listening("", why);
                    said = why;
                }
                long until = System.nanoTime() + wait * 1_000_000;
                synchronized (lock) {
                    for (long left = wait; left > 0 && wanted && !closed;
                         left = (until - System.nanoTime()) / 1_000_000) {
                        if (!waited(left)) {
                            return;
                        }
                    }
                }
                wait = Math.min(wait * 2, Child.BACKOFF_MAX.toMillis());
            }
        }
    }

    /** Wait on the lock, which is held; false if interrupted. */
    private boolean waited(long millis) {
        try {
            lock.wait(millis);
            return true;
        } catch (InterruptedException e) {
            return false;
        }
    }

    /** Take no more peers, then let each go once it is written what it was sent. */
    private void stop(Listener l) {
        synchronized (l) {
            l.stopping = true;      // a hello after this is not answered, and one before it is in byHandle
        }
        l.conduit.stopAccepting();
        synchronized (lock) {
            bound = null;
        }
        int peers = l.byHandle.size();
        LOG.info("{}'s accept end {} is told to close, with {} peer(s)", host.info().name(), spec.name, peers);
        listening("", "");
        for (PeerLink link : l.byHandle.values()) {
            close(link);
        }
        long until = System.nanoTime() + CLOSE_BOUND.plusSeconds(1).toNanos();
        synchronized (lock) {
            while (!l.byHandle.isEmpty() && !closed && System.nanoTime() < until) {
                if (!waited(50)) {
                    break;
                }
            }
        }
        for (PeerLink link : List.copyOf(l.byHandle.values())) {
            gone(link, LinkState.CLOSED);
        }
        l.conduit.close();
        synchronized (lock) {
            listener = null;
        }
    }

    /** One listening, from opening to closing: its conduit, and the connections that came by it. */
    private final class Listener {
        final Conduit conduit = new DefaultConduit(host.info().name(), address.listening(spec.beat, spec.silence),
                spec.registry());
        final Map<Long, PeerLink> byHandle = new ConcurrentHashMap<>();
        final Map<String, Action<?>> actions = new ConcurrentHashMap<>();
        final Action<Answer> answer = conduit.action(Link.ANSWER);
        boolean stopping;

        Listener() {
            for (Link.Carried<?> d : spec.down) {
                actions.put(d.topic().name(), conduit.action(d.type()));
            }
            conduit.subscribe(Link.HELLO, (hello, context) -> hello(this, hello, context));
            for (Link.Carried<?> u : spec.up) {
                inbound(this, u);
            }
            conduit.addPeerListener(new PeerListener() {
                @Override
                public void onConnected(PeerId peer) {
                    // welcomed on its hello, not before; one that leaves without a word was never a peer
                }

                @Override
                public void onDisconnected(PeerId peer) {
                    PeerLink link = byHandle.get(peer.handle());
                    if (link != null) {
                        gone(link, LinkState.LOST);
                    }
                }
            });
        }
    }

    // ---- a peer's hello ---------------------------------------------------------------------------------------------

    private void hello(Listener l, Hello hello, MessageContext context) {
        PeerId handle = context.source();
        if (closed || l.byHandle.containsKey(handle.handle())) {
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
                l.answer.emit(new Answer(0, why), handle);
            } catch (RuntimeException e) {
                // gone already
            }
            return;
        }
        PeerLink link = new PeerLink(l, peer, handle, hears);
        boolean late;
        synchronized (l) {
            late = l.stopping || closed;
            if (!late) {
                l.byHandle.put(handle.handle(), link);
                byId.put(peer.id(), link);
            }
        }
        if (late) {
            l.conduit.disconnect(handle);       // it hears its link drop, and tries again, or its next address
            return;
        }
        try {
            l.answer.emit(new Answer(peer.id(), ""), handle);
        } catch (RuntimeException e) {
            gone(link, LinkState.LOST);
            return;
        }
        state(peer, LinkState.CONNECTED, "");
        link.queue.start();
        if (!l.conduit.peers().contains(handle)) {
            gone(link, LinkState.LOST);      // it went while it was being welcomed
        }
        LOG.info("{}'s accept end {} welcomes {}", host.info().name(), spec.name, peer);
    }

    private void gone(PeerLink link, String state) {
        if (link.by.byHandle.remove(link.handle.handle()) == null) {
            return;
        }
        byId.remove(link.peer.id());
        if (link.queue.isClosing()) {
            state = LinkState.CLOSED;
        }
        int dropped = link.queue.end();
        if (dropped > 0) {
            LOG.warn("{}'s peer {} is {} with {} message(s) queued for it", host.info().name(), link.peer, state,
                    dropped);
        }
        state(link.peer, state, "");
        synchronized (lock) {
            lock.notifyAll();
        }
    }

    /** Close {@code link} once what is queued for it is written, or {@link #CLOSE_BOUND} has passed. */
    private void close(PeerLink link) {
        link.queue.close(() -> {
            link.by.conduit.disconnect(link.handle);
            gone(link, LinkState.CLOSED);
        });
    }

    private void state(Peer peer, String state, String why) {
        host.bus().publish(LinkState.TOPIC, new LinkState(peer.name(), state, why));
    }

    // ---- what crosses ----------------------------------------------------------------------------------------------

    private <T> void inbound(Listener l, Link.Carried<T> carried) {
        var topic = Peers.from(spec.name, carried.topic());
        l.conduit.subscribe(carried.type(), (message, context) -> {
            PeerLink link = l.byHandle.get(context.source().handle());
            if (link != null && !link.queue.isClosing()) {
                host.bus().publish(topic, new Peered<>(link.peer, message));
            }
        });
    }

    private <T> void outbound(Link.Carried<T> carried) {
        var sub = host.bus().subscribe(Peers.to(spec.name, carried.topic()), sent -> {
            if (sent.peer() == null) {
                for (PeerLink link : byId.values()) {
                    if (link.hears.contains(carried.topic().name())) {
                        link.queue.offer(carried, sent.message());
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
                link.queue.offer(carried, sent.message());
            }
        });
        synchronized (subscriptions) {
            subscriptions.add(sub::close);
        }
    }

    @SuppressWarnings("unchecked")
    private static void emit(PeerLink to, Link.Carried<?> carried, Object message) {
        ((Action<Object>) to.by.actions.get(carried.topic().name())).emit(message, to.handle);
    }

    /** One peer: its connection, what it hears, and its queue. */
    private final class PeerLink {
        final Listener by;
        final Peer peer;
        final PeerId handle;
        final Set<String> hears;
        final PeerQueue queue;

        PeerLink(Listener by, Peer peer, PeerId handle, Set<String> hears) {
            this.by = by;
            this.peer = peer;
            this.handle = handle;
            this.hears = Set.copyOf(hears);
            this.queue = new PeerQueue(host, peer, spec.outbox, new AtomicLong(),
                    (carried, message) -> emit(this, carried, message), () -> gone(this, LinkState.LOST));
        }
    }

    // ---- the runtime's close ----------------------------------------------------------------------------------------

    private void close() {
        Listener l;
        synchronized (lock) {
            closed = true;
            l = listener;
            bound = null;
            lock.notifyAll();
        }
        synchronized (ENDS) {
            List<Acceptor> ends = ENDS.get(host);
            if (ends != null && ends.remove(this) && ends.isEmpty()) {
                ENDS.remove(host);
            }
        }
        synchronized (subscriptions) {
            subscriptions.forEach(Runnable::run);
            subscriptions.clear();
        }
        boolean any = false;
        if (l != null) {
            for (PeerLink link : List.copyOf(l.byHandle.values())) {
                gone(link, LinkState.CLOSED);
                any = true;
            }
            l.conduit.close();
        }
        Thread k = keeper;
        if (k != null) {
            k.interrupt();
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

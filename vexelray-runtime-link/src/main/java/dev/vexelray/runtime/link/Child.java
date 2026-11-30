package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Lifecycle;
import dev.vexelray.runtime.host.Headless;
import dev.vexelray.runtime.host.HeadlessHost;
import sibarum.atchung.elektroq.ElektroBridge;
import sibarum.elektro.queue.Conduit;
import sibarum.elektro.queue.DefaultConduit;
import sibarum.elektro.queue.message.ArrayMessageRegistry;
import sibarum.elektro.queue.message.MessageRegistry;
import sibarum.elektro.queue.message.PeerId;
import sibarum.elektro.queue.transport.PeerListener;
import sibarum.elektro.queue.transport.local.ElektroLocal;
import sibarum.elektro.queue.transport.tcp.ElektroTcp;
import sibarum.elektro.queue.transport.tcp.TcpTransport;
import sibarum.elektro.queue.transport.uds.ElektroUds;
import sibarum.probe.Log;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A spawned runtime, as its parent holds it ({@link Link}): started in the parent's {@code started}, closed first in
 * the parent's close, and reported on the parent's bus as {@link LinkState} and {@link ChildExited}.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Child {

    private static final Log LOG = Log.of("runtime.link");
    /** Runs in this JVM, for names no two links share. */
    private static final AtomicInteger RUNS = new AtomicInteger();

    private final Host parent;
    private final Link.Spawn spec;
    private final int run = RUNS.incrementAndGet();
    private final CompletableFuture<Void> running = new CompletableFuture<>();
    private final CompletableFuture<Void> connected = new CompletableFuture<>();
    private final CompletableFuture<Integer> exited = new CompletableFuture<>();

    private Conduit server;
    private ElektroBridge parentBridge;
    private TcpTransport tcp;
    private Path socket;
    private volatile Conduit client;
    private volatile ElektroBridge childBridge;
    private volatile HeadlessHost child;
    private volatile boolean parentClosing;
    private Thread thread;

    Child(Link.Spawn spec) {
        this.spec = spec;
        this.parent = spec.parent;
    }

    /** The child's name, as it was spawned. */
    public String name() {
        return spec.name;
    }

    /** The transport its link runs over. */
    public Link.Transport transport() {
        return spec.transport;
    }

    /** Whether it has started and not yet ended. */
    public boolean running() {
        return running.isDone() && !exited.isDone();
    }

    /** Completed with its exit status when it has ended. */
    public CompletionStage<Integer> exited() {
        return exited;
    }

    /** The child's host once it is built, for tests: null before. */
    HeadlessHost host() {
        return child;
    }

    void register() {
        parent.lifecycle().on(Lifecycle.STARTED.name(), "link:" + spec.name, this::start);
        parent.closing(this::closeWithParent);
    }

    // ---- the parent's started -------------------------------------------------------------------------------------

    private void start() {
        server = serverConduit();
        server.start().toCompletableFuture().join();
        parentBridge = new ElektroBridge(parent.bus(), server);
        for (Link.Carried<?> c : spec.down) {
            outbound(parentBridge, c);
        }
        for (Link.Carried<?> c : spec.up) {
            inbound(parentBridge, c);
        }
        server.addPeerListener(new PeerListener() {
            @Override
            public void onConnected(PeerId peer) {
                state(LinkState.CONNECTED);
                connected.complete(null);
            }

            @Override
            public void onDisconnected(PeerId peer) {
                state(LinkState.DISCONNECTED);      // ignored once lost
            }
        });
        thread = Thread.ofPlatform().name("vexel-runtime-" + spec.name).start(this::run);
        try {
            CompletableFuture.anyOf(running.thenCombine(connected, (a, b) -> null), exited)
                    .get(Link.START_BOUND.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            notStarted("did not start within " + Link.START_BOUND.toSeconds() + " s");
            return;
        } catch (ExecutionException e) {
            notStarted("failed: " + e.getCause());
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            notStarted("was interrupted while starting");
            return;
        }
        if (exited.isDone()) {
            notStarted("ended while starting, with status " + exited.join());
            return;
        }
        LOG.info("{} spawned {} over {}", parent.info().name(), spec.name, spec.transport);
    }

    /** A required child that did not start fails the parent's {@code started}; another is only reported. */
    private void notStarted(String why) {
        String said = parent.info().name() + "'s child " + spec.name + " " + why;
        if (spec.required) {
            throw new IllegalStateException(said);
        }
        LOG.warn("{}; it is not required, so {} goes on", said, parent.info().name());
    }

    // ---- the child's own thread -----------------------------------------------------------------------------------

    private void run() {
        int status;
        try {
            status = Headless.host().spawned()
                    .at(Headless.Point.BUILT, this::attach)
                    .at(Headless.Point.RUNNING, h -> {
                        running.complete(null);
                        if (parentClosing) {
                            h.stop();
                        }
                    })
                    .launch(spec.wiring, spec.args);
        } catch (RuntimeException | Error e) {
            LOG.error("{}'s child {} could not be built: {}", parent.info().name(), spec.name, e.toString());
            status = Headless.START_FAILED;
        } finally {
            if (childBridge != null) {
                childBridge.close();
            }
            if (client != null) {
                client.close();
            }
        }
        ended(status);
    }

    /** The child is built and not started: link it, so what it sends while starting crosses. */
    private void attach(HeadlessHost host) {
        if (parentClosing) {
            throw new IllegalStateException(parent.info().name() + " is closing");
        }
        child = host;
        Conduit c = clientConduit();
        c.start().toCompletableFuture().join();
        client = c;
        ElektroBridge b = new ElektroBridge(host.bus(), c);
        for (Link.Carried<?> carried : spec.down) {
            inbound(b, carried);
        }
        for (Link.Carried<?> carried : spec.up) {
            outbound(b, carried);
        }
        childBridge = b;
    }

    private void ended(int status) {
        boolean byParent = parentClosing;
        state(LinkState.LOST);
        parent.bus().publish(ChildExited.TOPIC, new ChildExited(spec.name + "#" + run, spec.name, status, byParent));
        if (parentBridge != null) {
            parentBridge.close();
        }
        if (server != null) {
            server.close();
        }
        if (socket != null) {
            try {
                Files.deleteIfExists(socket);
            } catch (IOException e) {
                LOG.warn("could not delete {}: {}", socket, e.toString());
            }
        }
        boolean wasRunning = running.isDone();
        exited.complete(status);
        if (byParent || !wasRunning) {
            return;     // the parent's close, or a start that failed: the parent's started said so already
        }
        String said = spec.name + " ended with status " + status;
        if (spec.required) {
            parent.stop(status != 0 ? status : Link.LOST, said + ", and it is required");
        } else {
            LOG.warn("{}'s child {}; it is not required, so {} goes on", parent.info().name(), said,
                    parent.info().name());
        }
    }

    // ---- the parent's close ---------------------------------------------------------------------------------------

    /** First in the parent's close: the child closes in order, and the parent waits for it within its bound. */
    private void closeWithParent() {
        parentClosing = true;
        HeadlessHost c = child;
        if (c != null) {
            c.stop();
        }
        Thread t = thread;
        if (t == null) {
            return;
        }
        Duration bound = c != null ? c.closeBound().plusSeconds(1) : Link.START_BOUND;
        try {
            t.join(bound.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (t.isAlive()) {
            LOG.error("{}'s child {} did not close within {} ms", parent.info().name(), spec.name, bound.toMillis());
        }
        parent.daemons().settle(SETTLE_BOUND);     // its last state heard before the parent's daemons are superseded
    }

    /** How long the parent's close waits for its daemons to hear a closed child's last messages. */
    private static final Duration SETTLE_BOUND = Duration.ofSeconds(2);

    // ---- the wire -------------------------------------------------------------------------------------------------

    /**
     * Publish the link's state, one transition at a time. {@code lost} is final: the transport's own report of the
     * closing socket, on its thread, can come after the child has ended, and must not undo it.
     */
    private synchronized void state(String state) {
        if (lost) {
            return;
        }
        lost = state.equals(LinkState.LOST);
        parent.bus().publish(LinkState.TOPIC, new LinkState(spec.name, state));
    }

    /** Whether {@code lost} has been published. */
    private boolean lost;

    private MessageRegistry registry() {
        MessageRegistry registry = new ArrayMessageRegistry();
        for (Link.Carried<?> c : spec.down) {
            registry.register(c.type());
        }
        for (Link.Carried<?> c : spec.up) {
            registry.register(c.type());
        }
        return registry;
    }

    private String endpoint() {
        return "vexel-link-" + parent.info().name() + "-" + spec.name + "-" + run;
    }

    private Conduit serverConduit() {
        String name = parent.info().name();
        return switch (spec.transport) {
            case LOCAL -> ElektroLocal.server(name, endpoint(), registry());
            case UDS -> {
                socket = Path.of(System.getProperty("java.io.tmpdir"),
                        "vexel-" + ProcessHandle.current().pid() + "-" + run + ".sock");
                try {
                    Files.deleteIfExists(socket);
                } catch (IOException e) {
                    throw new IllegalStateException("cannot clear " + socket + " for " + spec.name + "'s link", e);
                }
                yield ElektroUds.server(name, socket, registry());
            }
            case TCP -> {
                tcp = TcpTransport.listening(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
                yield new DefaultConduit(name, tcp, registry());
            }
        };
    }

    private Conduit clientConduit() {
        return switch (spec.transport) {
            case LOCAL -> ElektroLocal.client(spec.name, endpoint(), registry());
            case UDS -> ElektroUds.client(spec.name, socket, registry());
            case TCP -> ElektroTcp.client(spec.name, InetAddress.getLoopbackAddress().getHostAddress(),
                    tcp.boundPort(), registry());
        };
    }

    private static <T> void outbound(ElektroBridge bridge, Link.Carried<T> c) {
        bridge.outbound(c.topic(), c.type());
    }

    private static <T> void inbound(ElektroBridge bridge, Link.Carried<T> c) {
        bridge.inbound(c.topic(), c.type());
    }

    @Override
    public String toString() {
        return "child " + spec.name + " of " + parent.info().name() + " over " + spec.transport;
    }
}

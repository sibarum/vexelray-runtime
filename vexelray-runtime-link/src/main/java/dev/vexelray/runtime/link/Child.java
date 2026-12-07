package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Lifecycle;
import dev.vexelray.runtime.host.Headless;
import dev.vexelray.runtime.host.HeadlessHost;
import sibarum.atchung.elektroq.ElektroBridge;
import sibarum.elektro.queue.Conduit;
import sibarum.elektro.queue.DefaultConduit;
import sibarum.elektro.queue.message.PeerId;
import sibarum.elektro.queue.transport.PeerListener;
import sibarum.elektro.queue.transport.local.ElektroLocal;
import sibarum.elektro.queue.transport.local.LocalTransport;
import sibarum.elektro.queue.Action;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A spawned runtime, as its parent holds it ({@link Link}): started in the parent's {@code started}, closed first in
 * the parent's close, and reported on the parent's bus as {@link LinkState} and {@link ChildExited}. In the parent's
 * JVM on a thread of its own, or as a process of its own, restarted on failure if its spawn says so.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Child {

    private static final Log LOG = Log.of("runtime.link");
    /** Runs in this JVM, for names no two links share. */
    private static final AtomicInteger RUNS = new AtomicInteger();

    /** The first wait before a failed child process is started again; each further one doubles, to {@link #BACKOFF_MAX}. */
    public static final Duration BACKOFF = Duration.ofMillis(250);

    /** The longest wait before a restart. */
    public static final Duration BACKOFF_MAX = Duration.ofSeconds(5);

    /** How long a parent's close waits for a child process it asked to close, before it ends it. */
    public static final Duration CLOSE_BOUND = Duration.ofSeconds(15);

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

    // A child process: the one running now, whether it has said it is ready, and what is left of its restarts.
    private volatile Process process;
    private volatile CompletableFuture<Void> ready = new CompletableFuture<>();
    private volatile boolean starting = true;
    private int restartsLeft;
    private int incarnation;
    private final List<Long> pids = new java.util.concurrent.CopyOnWriteArrayList<>();

    // What the parent sends a child process while it is not ready (Outbox), and whether it is: one lock for both.
    private final Outbox outbox;
    private boolean open;
    private final List<Runnable> heldSubscriptions = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final java.util.Map<Link.Carried<?>, Action<?>> actions = new java.util.concurrent.ConcurrentHashMap<>();

    Child(Host parent, Link.Spawn spec) {
        this.parent = parent;
        this.spec = spec;
        this.restartsLeft = spec.restarts;
        this.outbox = new Outbox(spec.outbox);
    }

    /** The child's name, as it was spawned. */
    public String name() {
        return spec.name;
    }

    /** The transport its link runs over. */
    public Link.Transport transport() {
        return spec.transport;
    }

    /** Where it runs. */
    public Link.In in() {
        return spec.in;
    }

    /** Whether it has started and not yet ended for good. */
    public boolean running() {
        return running.isDone() && !exited.isDone();
    }

    /** Completed with its exit status when it has ended for good. */
    public CompletionStage<Integer> exited() {
        return exited;
    }

    /** The process ids of a child process, one for each time it was started, the first first: empty in the JVM. */
    public List<Long> pids() {
        return List.copyOf(pids);
    }

    /** The child's host once it is built, for tests: null before, and always for a child process. */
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
            if (spec.in == Link.In.CHILD_PROCESS) {
                held(c);           // through the outbox: a child process may be down, and restarted
            } else {
                outbound(parentBridge, c);
            }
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
                synchronized (outbox) {
                    open = false;
                }
                state(LinkState.DISCONNECTED);      // ignored once lost
            }
        });
        if (spec.in == Link.In.CHILD_PROCESS) {
            parentBridge.inbound(ChildReady.TOPIC, Link.READY);
            parentBridge.outbound(CloseChild.TOPIC, Link.CLOSE);
            parent.bus().subscribe(ChildReady.TOPIC, r -> {
                if (r.runtime().equals(spec.name)) {
                    opened();
                    ready.complete(null);
                    running.complete(null);
                }
            });
            launch();
        } else {
            thread = Thread.ofPlatform().name("vexel-runtime-" + spec.name).start(this::run);
        }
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
        } finally {
            starting = false;
        }
        if (exited.isDone()) {
            notStarted("ended while starting, with status " + exited.join());
            return;
        }
        LOG.info("{} spawned {} {} over {}", parent.info().name(), spec.name,
                spec.in == Link.In.CHILD_PROCESS ? "as process " + process.pid() : "in its JVM", spec.transport);
    }

    /** A required child that did not start fails the parent's {@code started}; another is only reported. */
    private void notStarted(String why) {
        Process p = process;
        if (p != null && p.isAlive()) {
            p.destroyForcibly();
        }
        String said = parent.info().name() + "'s child " + spec.name + " " + why;
        if (spec.required) {
            throw new IllegalStateException(said);
        }
        LOG.warn("{}; it is not required, so {} goes on", said, parent.info().name());
    }

    // ---- in the JVM: the child's own thread -----------------------------------------------------------------------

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
                    .launch(spec.wiring, childArgs());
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

    // ---- a child process ------------------------------------------------------------------------------------------

    /** Start the child process: this binary, as the child's runtime, given the link's address. */
    private void launch() {
        CompletableFuture<Void> now = new CompletableFuture<>();
        ready = now;
        incarnation++;
        List<String> command = command();
        command.add(Headless.RUNTIME + spec.name);
        command.addAll(List.of(childArgs()));
        ProcessBuilder builder = new ProcessBuilder(command).redirectInput(ProcessBuilder.Redirect.INHERIT);
        builder.environment().put(Link.ADDRESS, address());
        String main = mainClass();
        if (main != null) {
            builder.environment().put(Link.MAIN, main);
        }
        Process p;
        try {
            p = builder.start();
        } catch (IOException e) {
            LOG.error("{}'s child {} could not be launched as {}: {}", parent.info().name(), spec.name, command,
                    e.toString());
            processEnded(null, Headless.START_FAILED);
            return;
        }
        process = p;
        pids.add(p.pid());
        relay(p.getInputStream(), System.out);
        relay(p.getErrorStream(), System.err);
        p.onExit().thenAccept(done -> processEnded(done, done.exitValue()));
    }

    /** One run of the child process has ended: start it again if its spawn says so, or it has ended for good. */
    private void processEnded(Process p, int status) {
        if (p != null && p != process) {
            return;
        }
        boolean byParent = parentClosing;
        boolean wasReady = ready.isDone();
        if (!byParent && !starting && restartsLeft > 0 && (status != 0 || !wasReady)) {
            restartsLeft--;
            parent.bus().publish(ChildExited.TOPIC, new ChildExited(id(), spec.name, status, false));
            long wait = Math.min(BACKOFF.toMillis() << (spec.restarts - restartsLeft - 1), BACKOFF_MAX.toMillis());
            LOG.warn("{}'s child {} ended with status {}; starting it again in {} ms, {} restart(s) left",
                    parent.info().name(), spec.name, status, wait, restartsLeft);
            Thread.ofVirtual().name("vexel-restart-" + spec.name).start(() -> {
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                if (parentClosing) {
                    ended(status);
                } else {
                    launch();
                }
            });
            return;
        }
        ended(status);
    }

    /**
     * The child's output, line by line, through the parent's own stream, each line marked with the child's name: not
     * the parent's file handles inherited, which whatever reads the parent's output (a test runner, a supervisor) may
     * use for itself.
     */
    private void relay(java.io.InputStream from, java.io.PrintStream to) {
        Thread.ofVirtual().name("vexel-output-" + spec.name).start(() -> {
            try (var lines = new java.io.BufferedReader(new java.io.InputStreamReader(from,
                    java.nio.charset.StandardCharsets.UTF_8))) {
                for (String line; (line = lines.readLine()) != null; ) {
                    to.println("[" + spec.name + "] " + line);
                }
            } catch (IOException e) {
                // the process is gone
            }
        });
    }

    private String id() {
        return spec.name + "#" + run + "." + incarnation;
    }

    /**
     * The child's command line: each of the parent's overrides whose key the child declares (its own, or one of its
     * spawns'), by key, then what its spawn gives ({@link Link.Spawn#args}), which wins. Settings are named for their
     * runtime ({@code greeter.journal}), so {@code parent --greeter.journal=x} sets the greeter's.
     *
     * <p>An instance of a counted child (clean-slate plan Q22) has each override's {@code {index}} and
     * {@code {instance}} filled in for it ({@code --knowledge.dir=data/{instance}}), its spawn's arguments were filled
     * when it was made, and it is passed {@link Link#INSTANCE} and {@link Link#INDEX} last, when it declares them, so
     * nothing on the parent's command line names it as another.
     */
    private String[] childArgs() {
        java.util.Set<String> keys = spec.wiring.settingKeys();
        List<String> out = new ArrayList<>();
        new java.util.TreeMap<>(parent.launch().overrides()).forEach((key, value) -> {
            if (keys.contains(key)) {
                out.add("--" + key + "=" + (spec.index >= 0 ? Link.fill(value, spec.index, spec.name) : value));
            }
        });
        out.addAll(List.of(spec.args));
        if (spec.index >= 0) {
            if (keys.contains(Link.INSTANCE)) {
                out.add("--" + Link.INSTANCE + "=" + spec.name);
            }
            if (keys.contains(Link.INDEX)) {
                out.add("--" + Link.INDEX + "=" + spec.index);
            }
        }
        return out.toArray(String[]::new);
    }

    /** The binary itself, before {@code --runtime}: a native image runs itself; a JVM, its java with its class path. */
    private List<String> command() {
        if (spec.command != null) {
            return new ArrayList<>(spec.command);
        }
        if ("runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode"))) {
            return new ArrayList<>(List.of(ProcessHandle.current().info().command().orElseThrow(
                    () -> new IllegalStateException("this native image cannot tell its own path, to start "
                            + spec.name + " from"))));
        }
        String main = mainClass();
        if (main == null) {
            throw new IllegalStateException(spec.name + " runs as a child process on a JVM, and names no entry class"
                    + " to launch it from: entry(...)");
        }
        return new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                System.getProperty("java.class.path"), main));
    }

    /** The entry class this JVM's tree of runtimes is launched from: the one this process was, or the spawn's. */
    private String mainClass() {
        String inherited = System.getenv(Link.MAIN);
        return inherited != null && !inherited.isBlank() ? inherited : spec.entry;
    }

    private String address() {
        return switch (spec.transport) {
            case UDS -> "uds:" + socket;
            case TCP -> "tcp:" + InetAddress.getLoopbackAddress().getHostAddress() + ":" + tcp.boundPort();
            case LOCAL -> throw new IllegalStateException("the in-VM transport has no address outside the JVM");
        };
    }

    // ---- the outbox ----------------------------------------------------------------------------------------------

    /** Carry {@code c} down through the outbox: sent while the child is ready, held while it is not. */
    private <T> void held(Link.Carried<T> c) {
        Action<T> action = server.action(c.type());
        actions.put(c, action);
        var sub = parent.bus().subscribe(c.topic(), event -> {
            synchronized (outbox) {
                if (open) {
                    action.emit(event);
                } else if (!outbox.hold(c, event) && outbox.refused() == 1) {
                    LOG.warn("{}'s outbox for {} is full ({} edges): what it is sent until the child is ready again"
                            + " is refused, and counted", parent.info().name(), spec.name, spec.outbox);
                }
            }
        });
        heldSubscriptions.add(sub::close);
    }

    /** The child is ready: send what was held, in order, then send as it comes. */
    private void opened() {
        int sent;
        synchronized (outbox) {
            sent = outbox.size();
            outbox.drain(this::emit);
            open = true;
        }
        if (sent > 0 || outbox.refused() > 0) {
            LOG.info("{} sent {} its {} held message(s); {} refused past the outbox's capacity so far",
                    parent.info().name(), spec.name, sent, outbox.refused());
        }
    }

    @SuppressWarnings("unchecked")
    private <T> void emit(Link.Carried<T> c, Object event) {
        ((Action<T>) actions.get(c)).emit((T) event);
    }

    /** Whether the child is ready and what is sent goes straight to it: for tests. */
    boolean open() {
        synchronized (outbox) {
            return open;
        }
    }

    /** How many messages are held for the child now, and how many were refused: for tests. */
    int[] outboxCounts() {
        synchronized (outbox) {
            return new int[]{outbox.size(), outbox.refused()};
        }
    }

    // ---- the end --------------------------------------------------------------------------------------------------

    private void ended(int status) {
        boolean byParent = parentClosing;
        int dropped;
        synchronized (outbox) {
            open = false;
            dropped = outbox.discard();
        }
        if (dropped > 0) {
            LOG.warn("{}'s link to {} is lost with {} message(s) held for it", parent.info().name(), spec.name,
                    dropped);
        }
        heldSubscriptions.forEach(Runnable::run);
        state(LinkState.LOST);
        parent.bus().publish(ChildExited.TOPIC, new ChildExited(id(), spec.name, status, byParent));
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
        if (byParent || !wasRunning || starting) {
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
        if (spec.in == Link.In.CHILD_PROCESS) {
            closeProcess();
        } else {
            closeThread();
        }
        parent.daemons().settle(SETTLE_BOUND);     // its last state heard before the parent's daemons are superseded
    }

    private void closeThread() {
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
    }

    /** Ask the child process to close over its link, wait for it, and end it if it does not. */
    private void closeProcess() {
        Process p = process;
        if (p != null && p.isAlive()) {
            parent.bus().publish(CloseChild.TOPIC, new CloseChild(spec.name));
            if (!waitFor(p, CLOSE_BOUND)) {
                LOG.error("{}'s child {} did not close within {} ms; ending it", parent.info().name(), spec.name,
                        CLOSE_BOUND.toMillis());
                p.destroy();
                if (!waitFor(p, Duration.ofSeconds(2))) {
                    p.destroyForcibly();
                    waitFor(p, Duration.ofSeconds(2));
                }
            }
        }
        try {
            exited.get(SETTLE_BOUND.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException | ExecutionException e) {
            LOG.warn("{}'s child {} was not reported ended", parent.info().name(), spec.name);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean waitFor(Process p, Duration bound) {
        try {
            return p.waitFor(bound.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** How long the parent's close waits for its daemons to hear a closed child's last messages. */
    private static final Duration SETTLE_BOUND = Duration.ofSeconds(2);

    /** For tests: drop the link as a parent that died would, without asking the child to close. */
    void dropLink() {
        server.close();
    }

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
        parent.bus().publish(LinkState.TOPIC, new LinkState(spec.name, state, ""));
    }

    /** Whether {@code lost} has been published. */
    private boolean lost;

    private String endpoint() {
        return "vexel-link-" + parent.info().name() + "-" + spec.name + "-" + run;
    }

    private Conduit serverConduit() {
        String name = parent.info().name();
        return switch (spec.transport) {
            case LOCAL -> spec.wrap == null ? ElektroLocal.server(name, endpoint(), spec.registry())
                    : new DefaultConduit(name, spec.wrap.apply(LocalTransport.listening(endpoint()), true),
                    spec.registry());
            case UDS -> {
                socket = Path.of(System.getProperty("java.io.tmpdir"),
                        "vexel-" + ProcessHandle.current().pid() + "-" + run + ".sock");
                try {
                    Files.deleteIfExists(socket);
                } catch (IOException e) {
                    throw new IllegalStateException("cannot clear " + socket + " for " + spec.name + "'s link", e);
                }
                yield ElektroUds.server(name, socket, spec.registry());
            }
            case TCP -> {
                tcp = TcpTransport.listening(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
                yield new DefaultConduit(name, tcp, spec.registry());
            }
        };
    }

    private Conduit clientConduit() {
        return switch (spec.transport) {
            case LOCAL -> spec.wrap == null ? ElektroLocal.client(spec.name, endpoint(), spec.registry())
                    : new DefaultConduit(spec.name, spec.wrap.apply(LocalTransport.connecting(endpoint()), false),
                    spec.registry());
            case UDS -> ElektroUds.client(spec.name, socket, spec.registry());
            case TCP -> ElektroTcp.client(spec.name, InetAddress.getLoopbackAddress().getHostAddress(),
                    tcp.boundPort(), spec.registry());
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
        return "child " + spec.name + " of " + parent.info().name() + " " + spec.in + " over " + spec.transport;
    }
}

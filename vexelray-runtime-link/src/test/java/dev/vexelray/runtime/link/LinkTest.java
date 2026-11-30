package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Daemons;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Lifecycle;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.core.Wiring;
import dev.vexelray.runtime.host.Headless;
import dev.vexelray.runtime.host.HeadlessHost;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import sibarum.atchung.Sender;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runtimes spawning runtimes in one JVM (clean-slate plan R5a, §5.1), from hand-written wirings: one conversation over
 * every transport, the parent's close reaching its child first, and a child's end reported, with the parent closed for
 * it when the child is required.
 */
final class LinkTest {

    /** The parent asks: carried down. */
    @IntrabufMessage(name = "test.link.Ping")
    record Ping(String id, int n) {
        static final Topic<Ping> TOPIC = Topic.edge(Ping.class);
    }

    /** The child answers: carried up. */
    @IntrabufMessage(name = "test.link.Pong")
    record Pong(String id, int n, String thread) {
        static final Topic<Pong> TOPIC = Topic.edge(Pong.class);
    }

    /** What a child does, besides answering. */
    enum Child { ANSWERS, FAILS_TO_START }

    /** A child runtime: one daemon that answers each ping with ten times its number, and closes itself on -1. */
    static final class WorkerWiring extends Wiring {
        final List<String> said;
        final Child kind;

        WorkerWiring(List<String> said, Child kind) {
            this.said = said;
            this.kind = kind;
        }

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("worker");
        }

        @Override
        public void run(Host host) {
            Daemons daemons = host.daemons();
            Daemons.Daemon worker = daemons.daemon("worker");
            Sender<Pong> pong = daemons.sender(worker, Pong.TOPIC);
            daemons.mailbox(worker, "Worker#ping", Ping.TOPIC, (ping, superseded) -> {
                if (ping.n() < 0) {
                    host.stop();
                    return;
                }
                pong.send(new Pong(ping.id(), ping.n() * 10, Thread.currentThread().getName()));
            }, Daemons.CAPACITY);
            daemons.hook(host.lifecycle(), worker, Lifecycle.STARTED.name(), () -> {
                if (kind == Child.FAILS_TO_START) {
                    throw new IllegalStateException("no disk");
                }
                said.add("worker started");
            });
            daemons.hook(host.lifecycle(), worker, Lifecycle.STOPPING.name(),
                    () -> said.add("worker stopping"));
        }
    }

    /** A parent runtime: spawns the worker, and keeps what its asker daemon hears. */
    static final class ParentWiring extends Wiring {
        final List<String> said = Collections.synchronizedList(new ArrayList<>());
        final List<String> states = Collections.synchronizedList(new ArrayList<>());
        final List<Pong> pongs = Collections.synchronizedList(new ArrayList<>());
        final List<ChildExited> exits = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch threePongs = new CountDownLatch(3);
        final CountDownLatch exited = new CountDownLatch(1);
        final CompletableFuture<HeadlessHost> host = new CompletableFuture<>();
        final Link.Transport transport;
        final boolean required;
        final Child kind;
        dev.vexelray.runtime.link.Child child;

        ParentWiring(Link.Transport transport, boolean required, Child kind) {
            this.transport = transport;
            this.required = required;
            this.kind = kind;
        }

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("parent");
        }

        @Override
        public void run(Host host) {
            Daemons daemons = host.daemons();
            Daemons.Daemon asker = daemons.daemon("asker");
            daemons.mailbox(asker, "Asker#pong", Pong.TOPIC, (pong, superseded) -> {
                pongs.add(pong);
                threePongs.countDown();
            }, Daemons.CAPACITY);
            daemons.mailbox(asker, "Asker#exited", ChildExited.TOPIC, (exit, superseded) -> {
                exits.add(exit);
                said.add("parent heard " + exit.runtime() + " exit " + exit.status());
                exited.countDown();
            }, Daemons.CAPACITY);
            host.bus().subscribe(LinkState.TOPIC, s -> states.add(s.state()));
            daemons.hook(host.lifecycle(), asker, Lifecycle.STOPPING.name(),
                    () -> said.add("parent stopping"));
            child = Link.child(host, "worker", new WorkerWiring(said, kind))
                    .over(transport)
                    .required(required)
                    .down(Ping.TOPIC, LinkTest_PingIntrabuf.CODEC)
                    .up(Pong.TOPIC, LinkTest_PongIntrabuf.CODEC)
                    .spawn();
        }

        /** The parent, launched on a thread of its own; completed with its exit status. */
        CompletableFuture<Integer> launch() {
            CompletableFuture<Integer> status = new CompletableFuture<>();
            Thread.ofPlatform().name("parent-main").start(() -> {
                try {
                    status.complete(Headless.host().spawned()
                            .at(Headless.Point.RUNNING, this.host::complete)
                            .launch(this, new String[0]));
                } catch (Throwable t) {
                    status.completeExceptionally(t);
                }
            });
            return status;
        }

        HeadlessHost running() throws Exception {
            return host.get(30, TimeUnit.SECONDS);
        }
    }

    private static int await(CompletableFuture<Integer> status) throws Exception {
        return status.get(30, TimeUnit.SECONDS);
    }

    @ParameterizedTest
    @EnumSource(Link.Transport.class)
    void oneConversationOverEveryTransportAndTheParentsCloseReachesTheChildFirst(Link.Transport transport)
            throws Exception {
        ParentWiring parent = new ParentWiring(transport, true, Child.ANSWERS);
        CompletableFuture<Integer> status = parent.launch();
        HeadlessHost host = parent.running();
        assertTrue(parent.child.running(), "running once the parent's started returned");
        assertEquals(List.of(LinkState.CONNECTED), parent.states, "connected before the parent runs");

        for (int n = 1; n <= 3; n++) {
            host.bus().publish(Ping.TOPIC, new Ping("p" + n, n));
        }
        assertTrue(parent.threePongs.await(10, TimeUnit.SECONDS), "answered over " + transport + ": " + parent.pongs);
        assertEquals(List.of(10, 20, 30), parent.pongs.stream().map(Pong::n).toList(), "in order");
        assertTrue(parent.pongs.stream().allMatch(p -> p.thread().equals("vexel-daemon-worker")),
                "answered on the child's daemon: " + parent.pongs);

        host.stop();
        assertEquals(0, await(status), "an orderly close");
        assertEquals(List.of("worker started", "worker stopping", "parent heard worker exit 0", "parent stopping"),
                parent.said, "the child closes first, and the parent's daemon hears it before its own stopping");
        Thread.sleep(100);      // room for the transport's late report of the closed socket, which must not count
        assertEquals(LinkState.LOST, parent.states.get(parent.states.size() - 1), parent.states.toString());
        assertEquals(1, parent.exits.size());
        assertTrue(parent.exits.get(0).parent(), "ended by its parent's close");
        assertTrue(parent.child.exited().toCompletableFuture().isDone());
    }

    @Test
    void aRequiredChildThatEndsClosesItsParentWithTheLostStatus() throws Exception {
        ParentWiring parent = new ParentWiring(Link.Transport.LOCAL, true, Child.ANSWERS);
        CompletableFuture<Integer> status = parent.launch();
        parent.running().bus().publish(Ping.TOPIC, new Ping("bye", -1));
        assertEquals(Link.LOST, await(status), "a clean end of a required child still closes the parent, non-zero");
        assertEquals(1, parent.exits.size(), parent.said.toString());
        ChildExited exit = parent.exits.get(0);
        assertEquals(0, exit.status());
        assertTrue(!exit.parent(), "it ended by itself");
        assertTrue(parent.said.indexOf("parent heard worker exit 0") < parent.said.indexOf("parent stopping"),
                parent.said.toString());
    }

    @Test
    void aChildThatIsNotRequiredIsOnlyReported() throws Exception {
        ParentWiring parent = new ParentWiring(Link.Transport.LOCAL, false, Child.ANSWERS);
        CompletableFuture<Integer> status = parent.launch();
        HeadlessHost host = parent.running();
        host.bus().publish(Ping.TOPIC, new Ping("bye", -1));
        assertTrue(parent.exited.await(10, TimeUnit.SECONDS), "reported: " + parent.said);
        Thread.sleep(200);
        assertTrue(!status.isDone(), "the parent goes on");
        assertTrue(!host.closed());
        host.stop();
        assertEquals(0, await(status));
        assertEquals(1, parent.exits.size(), "one end, reported once: " + parent.exits);
    }

    @Test
    void aRequiredChildThatFailsToStartFailsItsParentsStart() throws Exception {
        ParentWiring parent = new ParentWiring(Link.Transport.LOCAL, true, Child.FAILS_TO_START);
        assertEquals(Headless.START_FAILED, await(parent.launch()), parent.said.toString());
        assertEquals(Headless.START_FAILED, (int) parent.child.exited().toCompletableFuture().get(5, TimeUnit.SECONDS));
        // The parent never opened its daemons' mailboxes, so its daemons hear nothing; its log says why.
        assertEquals(List.of(), parent.exits);
        assertEquals(LinkState.LOST, parent.states.get(parent.states.size() - 1), parent.states.toString());
    }

    @Test
    void aChildThatIsNotRequiredMayFailToStart() throws Exception {
        ParentWiring parent = new ParentWiring(Link.Transport.LOCAL, false, Child.FAILS_TO_START);
        CompletableFuture<Integer> status = parent.launch();
        HeadlessHost host = parent.running();
        assertTrue(!parent.child.running());
        host.stop();
        assertEquals(0, await(status));
    }

    @Test
    void aTopicCrossesOneWay() {
        Host host = new Host(dev.vexelray.runtime.core.Launch.parse(new String[0], "p", Set.of()),
                new RuntimeInfo("p"), s -> { });
        Link.Spawn spawn = Link.child(host, "c", new WorkerWiring(new ArrayList<>(), Child.ANSWERS))
                .down(Ping.TOPIC, LinkTest_PingIntrabuf.CODEC);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> spawn.up(Ping.TOPIC, LinkTest_PingIntrabuf.CODEC));
        assertTrue(e.getMessage().contains("crosses one way"), e.getMessage());
        host.close();
    }
}

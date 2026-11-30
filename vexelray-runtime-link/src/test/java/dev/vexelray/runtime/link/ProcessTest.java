package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Daemons;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.core.Wiring;
import dev.vexelray.runtime.host.Headless;
import dev.vexelray.runtime.host.HeadlessHost;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A child runtime as a process of its own (clean-slate plan R5b): launched from this JVM's {@code java} and class path
 * as {@link ProcessMain} {@code --runtime=worker}, linked over {@code uds} or {@code tcp}, restarted on failure when its
 * spawn says so, asked to close when its parent closes, and closing by itself when its link is lost.
 */
final class ProcessTest {

    /** The parent: spawns the worker as a process, and keeps what its asker daemon hears. */
    static final class Parent extends Wiring {
        final List<LinkTest.Pong> pongs = Collections.synchronizedList(new ArrayList<>());
        final List<ChildExited> exits = Collections.synchronizedList(new ArrayList<>());
        final List<String> ready = Collections.synchronizedList(new ArrayList<>());
        final CompletableFuture<HeadlessHost> host = new CompletableFuture<>();
        final Link.Transport transport;
        final boolean required;
        final int restarts;
        final String[] args;
        Link.In in = Link.In.CHILD_PROCESS;
        String[] own = new String[0];
        int outbox = 256;
        Link.Wrap wrap;
        Child child;

        Parent(Link.Transport transport, boolean required, int restarts, String... args) {
            this.transport = transport;
            this.required = required;
            this.restarts = restarts;
            this.args = args;
        }

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("parent");
        }

        /** Its own keys and the worker's, so its command line may set the worker's. */
        @Override
        public java.util.Set<String> settingKeys() {
            return Link.settingKeys(super.settingKeys(), ProcessMain.worker());
        }

        @Override
        public void run(Host host) {
            Daemons daemons = host.daemons();
            Daemons.Daemon asker = daemons.daemon("asker");
            daemons.mailbox(asker, "Asker#pong", LinkTest.Pong.TOPIC, (pong, s) -> pongs.add(pong), Daemons.CAPACITY);
            daemons.mailbox(asker, "Asker#exited", ChildExited.TOPIC, (exit, s) -> exits.add(exit), Daemons.CAPACITY);
            host.bus().subscribe(ChildReady.TOPIC, r -> ready.add(r.runtime()));
            Link.Spawn spawn = ProcessMain.worker().in(in).over(transport).required(required)
                    .restartOnFailure(restarts).entry(ProcessMain.class.getName()).args(args).outbox(outbox);
            child = (wrap == null ? spawn : spawn.wrapped(wrap)).spawn(host);
        }

        CompletableFuture<Integer> launch() {
            CompletableFuture<Integer> status = new CompletableFuture<>();
            Thread.ofPlatform().name("parent-main").start(() -> {
                try {
                    status.complete(Headless.host().spawned().at(Headless.Point.RUNNING, host::complete)
                            .launch(this, own));
                } catch (Throwable t) {
                    status.completeExceptionally(t);
                }
            });
            return status;
        }

        HeadlessHost running() throws Exception {
            return host.get(60, TimeUnit.SECONDS);
        }

        void ping(int n) throws Exception {
            running().bus().publish(LinkTest.Ping.TOPIC, new LinkTest.Ping("p" + n + "-" + System.nanoTime(), n));
        }
    }

    private static void await(String what, BooleanSupplier until) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!until.getAsBoolean()) {
            if (System.nanoTime() > end) {
                throw new AssertionError("timed out waiting for " + what);
            }
            Thread.sleep(20);
        }
    }

    private static boolean ended(long pid) {
        return ProcessHandle.of(pid).map(h -> !h.isAlive()).orElse(true);
    }

    @ParameterizedTest
    @EnumSource(value = Link.Transport.class, names = {"UDS", "TCP"})
    void aChildProcessAnswersAndClosesWhenItsParentDoes(Link.Transport transport) throws Exception {
        Parent parent = new Parent(transport, true, 0);
        CompletableFuture<Integer> status = parent.launch();
        HeadlessHost host = parent.running();
        assertTrue(parent.child.running(), "running once the parent's started returned");
        long pid = parent.child.pids().get(0);
        assertNotEquals(ProcessHandle.current().pid(), pid);

        for (int n = 1; n <= 3; n++) {
            parent.ping(n);
        }
        await("three pongs over " + transport, () -> parent.pongs.size() == 3);
        assertEquals(List.of(10, 20, 30), parent.pongs.stream().map(LinkTest.Pong::n).toList(), "in order");
        assertTrue(parent.pongs.stream().allMatch(p -> p.thread().equals("vexel-daemon-worker@" + pid)),
                "answered on the child's daemon, in its own process: " + parent.pongs);

        host.stop();
        assertEquals(0, status.get(60, TimeUnit.SECONDS), "an orderly close");
        assertEquals(1, parent.exits.size(), parent.exits.toString());
        assertEquals(0, parent.exits.get(0).status(), "asked to close, it closed in order");
        assertTrue(parent.exits.get(0).parent(), "ended by its parent's close");
        assertTrue(ended(pid), "the process is gone");
    }

    @Test
    void aFailedChildProcessIsStartedAgainWhileItHasRestartsLeft() throws Exception {
        Parent parent = new Parent(Link.Transport.UDS, true, 1);
        CompletableFuture<Integer> status = parent.launch();
        parent.running();
        long first = parent.child.pids().get(0);

        parent.ping(-2);
        await("a second ready", () -> parent.ready.size() == 2);
        long second = parent.child.pids().get(1);
        assertNotEquals(first, second, "a new process");
        assertTrue(ended(first));
        assertEquals(3, parent.exits.get(0).status());
        assertFalse(parent.exits.get(0).parent());
        assertFalse(status.isDone(), "restarted, so the parent goes on");

        parent.ping(4);
        await("the restarted child's pong", () -> parent.pongs.size() == 1);
        assertEquals("vexel-daemon-worker@" + second, parent.pongs.get(0).thread());

        parent.ping(-2);
        assertEquals(3, status.get(60, TimeUnit.SECONDS), "no restarts left, and required: closed with its status");
        assertEquals(List.of(3, 3), parent.exits.stream().map(ChildExited::status).toList());
    }

    /** A parent that ends without asking (its link dropped) is not waited on: the child closes by itself. */
    @Test
    void aChildProcessWhoseLinkIsLostClosesByItself() throws Exception {
        Parent parent = new Parent(Link.Transport.TCP, false, 0);
        CompletableFuture<Integer> status = parent.launch();
        HeadlessHost host = parent.running();
        long pid = parent.child.pids().get(0);
        parent.child.dropLink();
        assertEquals(Link.LOST, (int) parent.child.exited().toCompletableFuture().get(30, TimeUnit.SECONDS));
        assertTrue(ended(pid));
        assertFalse(status.isDone(), "not required: the parent goes on");
        host.stop();
        assertEquals(0, status.get(60, TimeUnit.SECONDS));
    }

    @Test
    void aRequiredChildProcessThatFailsToStartFailsItsParentsStart() throws Exception {
        Parent parent = new Parent(Link.Transport.UDS, true, 2, "--worker.fail=true");
        assertEquals(Headless.START_FAILED, parent.launch().get(60, TimeUnit.SECONDS));
        assertEquals(1, parent.child.pids().size(), "a start that fails is not restarted");
        assertEquals(Headless.START_FAILED, (int) parent.child.exited().toCompletableFuture().get(5, TimeUnit.SECONDS));
    }

    @Test
    void aChildProcessIsNotOnTheInVmTransportAndAnInJvmChildIsNotRestarted() {
        Host host = new Host(dev.vexelray.runtime.core.Launch.parse(new String[0], "p", java.util.Set.of()),
                new RuntimeInfo("p"), s -> { });
        IllegalArgumentException local = assertThrows(IllegalArgumentException.class,
                () -> ProcessMain.worker().in(Link.In.CHILD_PROCESS).spawn(host));
        assertTrue(local.getMessage().contains("the in-VM transport does not leave the JVM"), local.getMessage());
        IllegalArgumentException restarted = assertThrows(IllegalArgumentException.class,
                () -> ProcessMain.worker().restartOnFailure(1).spawn(host));
        assertTrue(restarted.getMessage().contains("an in-JVM runtime is not restarted"), restarted.getMessage());
        host.close();
    }

    /**
     * A child's settings come from its parent's command line (clean-slate plan R5): the parent accepts each key a child
     * declares, and passes each child the ones it does, in the JVM or as a process. What the spawn gives itself wins.
     */
    @ParameterizedTest
    @EnumSource(Link.In.class)
    void aChildIsPassedTheSettingsItDeclaresFromItsParentsCommandLine(Link.In in) throws Exception {
        Parent parent = new Parent(in == Link.In.CHILD_PROCESS ? Link.Transport.UDS : Link.Transport.LOCAL, true, 0);
        parent.in = in;
        parent.own = new String[]{"--worker.factor=7"};
        CompletableFuture<Integer> status = parent.launch();
        HeadlessHost host = parent.running();
        parent.ping(3);
        await("a pong " + in, () -> parent.pongs.size() == 1);
        assertEquals(21, parent.pongs.get(0).n(), "the parent's --worker.factor reached the worker");
        host.stop();
        assertEquals(0, status.get(60, TimeUnit.SECONDS));

        Parent given = new Parent(Link.Transport.UDS, true, 0, "--worker.factor=2");
        given.in = in;
        given.own = new String[]{"--worker.factor=7"};
        CompletableFuture<Integer> second = given.launch();
        given.ping(3);
        await("a pong with the spawn's own setting", () -> given.pongs.size() == 1);
        assertEquals(6, given.pongs.get(0).n(), "what the spawn gives wins over what the parent passes on");
        given.running().stop();
        assertEquals(0, second.get(60, TimeUnit.SECONDS));

        Parent typo = new Parent(Link.Transport.UDS, true, 0);
        typo.own = new String[]{"--worker.factr=7"};
        assertEquals(Headless.USAGE, typo.launch().get(60, TimeUnit.SECONDS), "a key no runtime declares is refused");
    }

    /**
     * The placement a spawn compiles with is a default: {@code spawn.<name>.in} on the parent's command line moves the
     * child out of the JVM, over a socket, or into it, over the in-VM transport (clean-slate plan Q12).
     */
    @Test
    void aChildIsMovedInOrOutOfItsParentsJvmByASetting() throws Exception {
        Parent out = new Parent(Link.Transport.LOCAL, true, 0);
        out.in = Link.In.SAME_PROCESS;
        out.own = new String[]{"--spawn.worker.in=child"};
        CompletableFuture<Integer> moved = out.launch();
        out.ping(1);
        await("a pong from the moved-out child", () -> out.pongs.size() == 1);
        assertEquals(Link.In.CHILD_PROCESS, out.child.in());
        assertEquals(Link.Transport.UDS, out.child.transport(), "out of the JVM, the in-VM transport becomes uds");
        assertEquals("vexel-daemon-worker@" + out.child.pids().get(0), out.pongs.get(0).thread());
        out.running().stop();
        assertEquals(0, moved.get(60, TimeUnit.SECONDS));

        Parent in = new Parent(Link.Transport.TCP, true, 2);
        in.own = new String[]{"--spawn.worker.in=same"};
        CompletableFuture<Integer> kept = in.launch();
        in.ping(1);
        await("a pong from the moved-in child", () -> in.pongs.size() == 1);
        assertEquals(Link.In.SAME_PROCESS, in.child.in());
        assertEquals(Link.Transport.LOCAL, in.child.transport());
        assertEquals(List.of(), in.child.pids(), "no process");
        assertEquals("vexel-daemon-worker@" + ProcessHandle.current().pid(), in.pongs.get(0).thread());
        in.running().stop();
        assertEquals(0, kept.get(60, TimeUnit.SECONDS));

        Parent wrong = new Parent(Link.Transport.UDS, true, 0);
        wrong.own = new String[]{"--spawn.worker.in=elsewhere"};
        java.util.concurrent.ExecutionException e = assertThrows(java.util.concurrent.ExecutionException.class,
                () -> wrong.launch().get(60, TimeUnit.SECONDS));
        assertTrue(e.getCause().getMessage().contains("spawn.worker.in is 'elsewhere': same, to run worker in this"
                + " JVM, or child"), e.getCause().getMessage());
    }
}

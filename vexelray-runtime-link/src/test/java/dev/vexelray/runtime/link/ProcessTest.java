package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.core.Wiring;
import dev.vexelray.runtime.host.Headless;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A child runtime as a process of its own (clean-slate plan R5b): launched from this JVM's {@code java} and class path
 * as {@link ProcessMain} {@code --runtime=worker}, linked over {@code uds} or {@code tcp}, restarted on failure when its
 * spawn says so, asked to close when its parent closes, and closing by itself when its link is lost. Run through the
 * two-runtime harness ({@link Runtimes}).
 */
final class ProcessTest {

    static final Duration WAIT = Duration.ofSeconds(30);

    /** The parent: it spawns the worker, as a process unless told otherwise, and has no part of its own. */
    static final class Parent extends Wiring {
        final Link.Transport transport;
        final boolean required;
        final int restarts;
        final String[] args;
        Link.In in = Link.In.CHILD_PROCESS;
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
            Link.Spawn spawn = ProcessMain.worker().in(in).over(transport).required(required)
                    .restartOnFailure(restarts).entry(ProcessMain.class.getName()).args(args).outbox(outbox);
            child = (wrap == null ? spawn : spawn.wrapped(wrap)).spawn(host);
        }

        /** Launched through the harness, hearing the worker's answers and its readiness. */
        Runtimes.Running launch(String... own) {
            return Runtimes.of(this).hearing(LinkTest.Pong.TOPIC, ChildReady.TOPIC).launch(own);
        }
    }

    static void ping(Runtimes.Running app, int n) {
        app.publish(LinkTest.Ping.TOPIC, new LinkTest.Ping("p" + n + "-" + System.nanoTime(), n));
    }

    static List<LinkTest.Pong> pongs(Runtimes.Running app, int count) {
        return app.await(LinkTest.Pong.TOPIC, count, WAIT);
    }

    private static boolean ended(long pid) {
        return ProcessHandle.of(pid).map(h -> !h.isAlive()).orElse(true);
    }

    @ParameterizedTest
    @EnumSource(value = Link.Transport.class, names = {"UDS", "TCP"})
    void aChildProcessAnswersAndClosesWhenItsParentDoes(Link.Transport transport) {
        Parent parent = new Parent(transport, true, 0);
        try (Runtimes.Running app = parent.launch()) {
            assertTrue(parent.child.running(), "running once the parent's started returned");
            long pid = parent.child.pids().get(0);
            assertNotEquals(ProcessHandle.current().pid(), pid);
            assertEquals(List.of(LinkState.CONNECTED), app.states("worker"));

            for (int n = 1; n <= 3; n++) {
                ping(app, n);
            }
            List<LinkTest.Pong> pongs = pongs(app, 3);
            assertEquals(List.of(10, 20, 30), pongs.stream().map(LinkTest.Pong::n).toList(), "in order");
            assertTrue(pongs.stream().allMatch(p -> p.thread().equals("vexel-daemon-worker@" + pid)),
                    "answered on the child's daemon, in its own process: " + pongs);

            assertEquals(0, app.stop(), "an orderly close");
            assertEquals(1, app.exits().size(), app.exits().toString());
            assertEquals(0, app.exits().get(0).status(), "asked to close, it closed in order");
            assertTrue(app.exits().get(0).parent(), "ended by its parent's close");
            assertTrue(ended(pid), "the process is gone");
        }
    }

    @Test
    void aFailedChildProcessIsStartedAgainWhileItHasRestartsLeft() {
        Parent parent = new Parent(Link.Transport.UDS, true, 1);
        try (Runtimes.Running app = parent.launch()) {
            long first = parent.child.pids().get(0);

            ping(app, -2);
            app.await(ChildReady.TOPIC, 2, WAIT);
            long second = parent.child.pids().get(1);
            assertNotEquals(first, second, "a new process");
            assertTrue(ended(first));
            assertEquals(3, app.exits().get(0).status());
            assertFalse(app.exits().get(0).parent());
            assertFalse(app.ended(), "restarted, so the parent goes on");

            ping(app, 4);
            assertEquals("vexel-daemon-worker@" + second, pongs(app, 1).get(0).thread());

            ping(app, -2);
            assertEquals(3, app.status(WAIT), "no restarts left, and required: closed with its status");
            assertEquals(List.of(3, 3), app.exits().stream().map(ChildExited::status).toList());
        }
    }

    /** A parent that ends without asking (its link dropped) is not waited on: the child closes by itself. */
    @Test
    void aChildProcessWhoseLinkIsLostClosesByItself() throws Exception {
        Parent parent = new Parent(Link.Transport.TCP, false, 0);
        try (Runtimes.Running app = parent.launch()) {
            long pid = parent.child.pids().get(0);
            parent.child.dropLink();
            assertEquals(Link.LOST, app.awaitExit("worker", WAIT).status());
            assertTrue(ended(pid), "it has ended: the parent heard of it from the process's own exit");
            assertFalse(app.ended(), "not required: the parent goes on");
            assertEquals(LinkState.LOST, app.states("worker").getLast());
            assertEquals(0, app.stop());
        }
    }

    @Test
    void aRequiredChildProcessThatFailsToStartFailsItsParentsStart() throws Exception {
        Parent parent = new Parent(Link.Transport.UDS, true, 2, "--worker.fail=true");
        try (Runtimes.Running app = parent.launch()) {
            assertFalse(app.started());
            assertEquals(Headless.START_FAILED, app.status(WAIT));
            assertEquals(1, parent.child.pids().size(), "a start that fails is not restarted");
            assertEquals(Headless.START_FAILED,
                    (int) parent.child.exited().toCompletableFuture().get(5, TimeUnit.SECONDS));
        }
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
    void aChildIsPassedTheSettingsItDeclaresFromItsParentsCommandLine(Link.In in) {
        Parent parent = new Parent(in == Link.In.CHILD_PROCESS ? Link.Transport.UDS : Link.Transport.LOCAL, true, 0);
        parent.in = in;
        try (Runtimes.Running app = parent.launch("--worker.factor=7")) {
            ping(app, 3);
            assertEquals(21, pongs(app, 1).get(0).n(), "the parent's --worker.factor reached the worker");
            assertEquals(0, app.stop());
        }

        Parent given = new Parent(Link.Transport.UDS, true, 0, "--worker.factor=2");
        given.in = in;
        try (Runtimes.Running app = given.launch("--worker.factor=7")) {
            ping(app, 3);
            assertEquals(6, pongs(app, 1).get(0).n(), "what the spawn gives wins over what the parent passes on");
            assertEquals(0, app.stop());
        }

        try (Runtimes.Running app = new Parent(Link.Transport.UDS, true, 0).launch("--worker.factr=7")) {
            assertEquals(Headless.USAGE, app.status(WAIT), "a key no runtime declares is refused");
        }
    }

    /**
     * The placement a spawn compiles with is a default: {@code spawn.<name>.in} on the parent's command line moves the
     * child out of the JVM, over a socket, or into it, over the in-VM transport (clean-slate plan Q12).
     */
    @Test
    void aChildIsMovedInOrOutOfItsParentsJvmByASetting() {
        Parent out = new Parent(Link.Transport.LOCAL, true, 0);
        out.in = Link.In.SAME_PROCESS;
        try (Runtimes.Running app = out.launch("--spawn.worker.in=child")) {
            ping(app, 1);
            LinkTest.Pong pong = pongs(app, 1).get(0);
            assertEquals(Link.In.CHILD_PROCESS, out.child.in());
            assertEquals(Link.Transport.UDS, out.child.transport(), "out of the JVM, the in-VM transport becomes uds");
            assertEquals("vexel-daemon-worker@" + out.child.pids().get(0), pong.thread());
            assertEquals(0, app.stop());
        }

        Parent in = new Parent(Link.Transport.TCP, true, 2);
        try (Runtimes.Running app = in.launch("--spawn.worker.in=same")) {
            ping(app, 1);
            LinkTest.Pong pong = pongs(app, 1).get(0);
            assertEquals(Link.In.SAME_PROCESS, in.child.in());
            assertEquals(Link.Transport.LOCAL, in.child.transport());
            assertEquals(List.of(), in.child.pids(), "no process");
            assertEquals("vexel-daemon-worker@" + ProcessHandle.current().pid(), pong.thread());
            assertEquals(0, app.stop());
        }

        AssertionError wrong = assertThrows(AssertionError.class,
                () -> new Parent(Link.Transport.UDS, true, 0).launch("--spawn.worker.in=elsewhere"));
        assertTrue(wrong.getCause().getMessage().contains("spawn.worker.in is 'elsewhere': same, to run worker in"
                + " this JVM, or child"), wrong.getCause().getMessage());
    }
}

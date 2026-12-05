package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.core.Wiring;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A counted spawn (clean-slate plan Q22, ruled 2026-11-30): {@code count(n)} runs n of a child, named {@code crew-0}
 * on, as many as {@code spawn.crew.count} says at launch; each instance is passed its name and number, and settings
 * with {@code {index}} or {@code {instance}} filled in for it; what is carried down reaches every instance; and each
 * has its own link and restarts. Run through the two-runtime harness, on {@link ProcessMain}'s crew.
 */
final class CountTest {

    static final Duration WAIT = Duration.ofSeconds(30);

    /** A parent that spawns the crew, in its JVM or as child processes, with what it is given. */
    static final class Captain extends Wiring {
        final Link.In in;
        final int restarts;
        final String[] args;
        List<Child> crew;

        Captain(Link.In in, int restarts, String... args) {
            this.in = in;
            this.restarts = restarts;
            this.args = args;
        }

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("captain");
        }

        @Override
        public java.util.Set<String> settingKeys() {
            return Link.settingKeys(super.settingKeys(), ProcessMain.crew());
        }

        @Override
        public void run(Host host) {
            crew = ProcessMain.crew().in(in).over(in == Link.In.CHILD_PROCESS ? Link.Transport.UDS : Link.Transport.LOCAL)
                    .restartOnFailure(restarts).entry(ProcessMain.class.getName()).args(args).spawnAll(host);
        }

        Runtimes.Running launch(String... own) {
            return Runtimes.of(this).hearing(LinkTest.Pong.TOPIC, ChildReady.TOPIC).launch(own);
        }
    }

    static List<LinkTest.Pong> answers(Runtimes.Running app, int n, int count) {
        app.publish(LinkTest.Ping.TOPIC, new LinkTest.Ping("p" + n + "-" + System.nanoTime(), n));
        return app.await(LinkTest.Pong.TOPIC, count, WAIT).stream()
                .sorted(Comparator.comparing(LinkTest.Pong::thread)).toList();
    }

    @Test
    void aCountedChildRunsAsManyNamedInstancesEachWithItsOwnSettings() {
        Captain captain = new Captain(Link.In.SAME_PROCESS, 0, "--crew.factor=1{index}");
        try (Runtimes.Running app = captain.launch()) {
            assertEquals(List.of("crew-0", "crew-1", "crew-2"), captain.crew.stream().map(Child::name).toList());
            List<LinkTest.Pong> pongs = answers(app, 1, 3);
            assertEquals(List.of(10, 11, 12), pongs.stream().map(LinkTest.Pong::n).toList(),
                    "a ping carried down reaches every instance, each with its factor filled in: " + pongs);
            assertTrue(pongs.get(0).thread().startsWith("crew-0#0@"), "each told its name and number: " + pongs);
            assertTrue(pongs.get(2).thread().startsWith("crew-2#2@"), pongs.toString());
            for (String name : List.of("crew-0", "crew-1", "crew-2")) {
                assertEquals(List.of(LinkState.CONNECTED), app.states(name), "a link of its own: " + name);
            }
            assertEquals(0, app.stop());
        }
    }

    @Test
    void theCountIsSetAtLaunchAndTheParentsSettingsAreFilledInForEach() {
        Captain captain = new Captain(Link.In.SAME_PROCESS, 0);
        try (Runtimes.Running app = captain.launch("--spawn.crew.count=2", "--crew.factor=2{index}")) {
            assertEquals(List.of("crew-0", "crew-1"), captain.crew.stream().map(Child::name).toList());
            assertEquals(List.of(20, 21), answers(app, 1, 2).stream().map(LinkTest.Pong::n).toList());
        }
    }

    /** A count setting is for a spawn declared counted: the checks of what crosses were made knowing it was single. */
    @Test
    void aCountSettingOnASingleChildIsRefused() {
        Wiring parent = new Wiring() {
            @Override
            public RuntimeInfo info() {
                return new RuntimeInfo("parent");
            }

            @Override
            public java.util.Set<String> settingKeys() {
                return Link.settingKeys(super.settingKeys(), ProcessMain.worker());
            }

            @Override
            public void run(Host host) {
                ProcessMain.worker().spawn(host);
            }
        };
        AssertionError e = assertThrows(AssertionError.class,
                () -> Runtimes.of(parent).launch("--spawn.worker.count=2").close());
        assertTrue(String.valueOf(e.getCause()).contains("spawn.worker.count is set, and worker is declared single"),
                String.valueOf(e.getCause()));
    }

    /** A counted spawn is spawned with spawnAll, every instance at once: spawn, for one child, refuses it. */
    @Test
    void aCountedSpawnIsSpawnedWhole() {
        Wiring parent = new Wiring() {
            @Override
            public RuntimeInfo info() {
                return new RuntimeInfo("parent");
            }

            @Override
            public void run(Host host) {
                ProcessMain.crew().spawn(host);
            }
        };
        AssertionError e = assertThrows(AssertionError.class, () -> Runtimes.of(parent).launch().close());
        assertTrue(String.valueOf(e.getCause()).contains("crew is counted (3): spawn its instances with spawnAll"),
                String.valueOf(e.getCause()));
    }

    /** Each instance fails and restarts on its own: one killed, the others run on, and it comes back as itself. */
    @Test
    void oneInstanceKilledIsRestartedWhileTheOthersRunOn() {
        Captain captain = new Captain(Link.In.CHILD_PROCESS, 1, "--crew.factor=1{index}");
        try (Runtimes.Running app = captain.launch()) {
            app.await(ChildReady.TOPIC, 3, WAIT);
            Child victim = captain.crew.get(1);
            long killed = victim.pids().get(0);
            long first = captain.crew.get(0).pids().get(0);
            long third = captain.crew.get(2).pids().get(0);
            ProcessHandle.of(killed).orElseThrow().destroyForcibly();

            List<ChildReady> ready = app.await(ChildReady.TOPIC, 4, WAIT);
            assertEquals("crew-1", ready.get(3).runtime(), "the one killed said it was ready again: " + ready);
            assertEquals(2, victim.pids().size(), "a new process for crew-1");
            assertNotEquals(killed, victim.pids().get(1));
            assertEquals(List.of(first), captain.crew.get(0).pids(), "crew-0 ran on");
            assertEquals(List.of(third), captain.crew.get(2).pids(), "crew-2 ran on");
            assertFalse(app.ended(), "restarted, so the captain goes on");

            List<LinkTest.Pong> pongs = answers(app, 1, 3);
            assertEquals(List.of(10, 11, 12), pongs.stream().map(LinkTest.Pong::n).toList(), pongs.toString());
            assertEquals("crew-1#1@" + victim.pids().get(1), pongs.get(1).thread(), "the new crew-1 is crew-1");
            assertEquals(0, app.stop());
        }
    }

    @Test
    void placeholdersAreFilledAndABraceIsWrittenDoubled() {
        assertEquals("data/crew-2/2", Link.fill("data/{instance}/{index}", 2, "crew-2"));
        assertEquals("a{b", Link.fill("a{{b", 0, "x"));
        assertEquals("plain", Link.fill("plain", 5, "x"));
    }
}

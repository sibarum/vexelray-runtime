package dev.vexelray.runtime.host;

import dev.vexelray.runtime.core.Daemons;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Lifecycle;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.core.Wiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sibarum.atchung.Sender;
import sibarum.atchung.Topic;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A headless runtime from a hand-written wiring: the calls the processor will generate, made by hand, which
 * {@code Wiring}'s javadoc allows. Shows the plan's §2.8 and §2.9 working for a kind of executable that does not
 * exist yet: a library's abstract daemon whose hooks a project's daemon inherits and overrides, and a made-up stage
 * fired at a named point.
 */
final class HeadlessTest {

    record Put(String line) {
        static final Topic<Put> TOPIC = Topic.edge(Put.class);
    }

    record Stored(String line) {
        static final Topic<Stored> TOPIC = Topic.edge(Stored.class);
    }

    /** A library's abstract daemon: a log it opens when started and flushes while stopping. */
    abstract static class LogDaemon {
        final Path file;
        final List<String> said;
        BufferedWriter out;

        LogDaemon(Path file, List<String> said) {
            this.file = file;
            this.said = said;
        }

        /** {@code @Started}: opens the log, on the daemon's own thread. */
        void open() {
            try {
                out = Files.newBufferedWriter(file);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            said.add("opened on " + Thread.currentThread().getName());
        }

        /** {@code @Stopping}: flushes and closes the log. */
        void flush() {
            try {
                out.close();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            said.add("flushed on " + Thread.currentThread().getName());
        }

        void write(String line) {
            try {
                out.write(line);
                out.newLine();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    /** A project's {@code @Daemon}: extends the library's, overrides its {@code @Stopping} and calls super. */
    static final class Store extends LogDaemon {
        private final Sender<Stored> stored;

        Store(Path file, List<String> said, Sender<Stored> stored) {
            super(file, said);
            this.stored = stored;
        }

        /** {@code @Subscribe} */
        void put(Put put) {
            write(put.line());
            stored.send(new Stored(put.line()));
        }

        /** {@code @Stopping}, overriding the library's: says goodbye in the log, then the library flushes. */
        @Override
        void flush() {
            write("bye");
            super.flush();
        }
    }

    /** What the processor would generate for a {@code @VexelRuntime(name = "store")} with the parts above. */
    static final class StoreWiring extends Wiring {
        final Path file;
        final List<String> said;
        final CompletableFuture<HeadlessHost> host = new CompletableFuture<>();
        final CountDownLatch stored = new CountDownLatch(2);

        StoreWiring(Path file, List<String> said) {
            this.file = file;
            this.said = said;
        }

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("store", Set.of("store.greeting"));
        }

        /** A part built in config (it takes only a setting) can hook a stage fired before run, as a built-in one. */
        @Override
        public void config(Host host) {
            host.lifecycle().on("args-parsed", "app.Greeter",
                    () -> said.add("greeting " + host.setting("store.greeting", "hello")));
        }

        @Override
        public void run(Host host) {
            Daemons daemons = host.daemons();
            Lifecycle lifecycle = host.lifecycle();

            Daemons.Daemon storeDaemon = daemons.daemon("store");
            Store store = new Store(file, said, daemons.sender(storeDaemon, Stored.TOPIC));
            daemons.mailbox(storeDaemon, "Store#put", Put.TOPIC, (put, superseded) -> store.put(put), Daemons.CAPACITY);
            daemons.hook(lifecycle, storeDaemon, "started", store::open);
            daemons.hook(lifecycle, storeDaemon, "stopping", store::flush);   // virtual: the override runs

            Daemons.Daemon auditDaemon = daemons.daemon("audit");
            daemons.mailbox(auditDaemon, "Audit#stored", Stored.TOPIC, (s, superseded) -> stored.countDown(), 64);

            this.host.complete((HeadlessHost) host);
        }
    }

    @Test
    void aHeadlessRuntimeStartsItsDaemonsAndClosesThemInOrder(@TempDir Path dir) throws Exception {
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        Path file = dir.resolve("store.log");
        StoreWiring wiring = new StoreWiring(file, said);
        Headless headless = Headless.host()
                .stage(new Lifecycle.Stage("args-parsed", Lifecycle.Order.FORWARD, Lifecycle.Failure.HALT),
                        Headless.Point.CONFIGURED)
                .halter(status -> { });

        CompletableFuture<Integer> exit = new CompletableFuture<>();
        Thread main = Thread.ofPlatform().name("main-for-test").start(
                () -> exit.complete(headless.launch(wiring, new String[]{"--store.greeting=hi"})));

        HeadlessHost host = wiring.host.get(5, TimeUnit.SECONDS);
        host.bus().publish(Put.TOPIC, new Put("one"));
        host.bus().publish(Put.TOPIC, new Put("two"));
        assertTrue(wiring.stored.await(5, TimeUnit.SECONDS));
        host.stop();

        assertEquals(0, exit.get(10, TimeUnit.SECONDS));
        main.join();
        assertEquals(List.of("greeting hi", "opened on vexel-daemon-store", "flushed on vexel-daemon-store"), said);
        assertEquals(List.of("one", "two", "bye"), Files.readAllLines(file));
    }

    @Test
    void aStartedHookThatFailsEndsTheStartWithItsStatus(@TempDir Path dir) {
        Wiring wiring = new Wiring() {
            @Override
            public RuntimeInfo info() {
                return new RuntimeInfo("broken");
            }

            @Override
            public void run(Host host) {
                Daemons.Daemon d = host.daemons().daemon("broken");
                host.daemons().hook(host.lifecycle(), d, "started", () -> {
                    throw new IllegalStateException("no disk at " + dir);
                });
            }
        };
        assertEquals(Headless.START_FAILED, Headless.host().halter(s -> { }).launch(wiring, new String[0]));
    }

    @Test
    void aMistakeOnTheCommandLineIsUsage() {
        Wiring wiring = new Wiring() {
            @Override
            public RuntimeInfo info() {
                return new RuntimeInfo("tool");
            }
        };
        assertEquals(Headless.USAGE, Headless.host().launch(wiring, new String[]{"--verbse"}));
    }

    /** Q6: {@code --version} says what the binary was built from, part by part, and builds nothing. */
    @Test
    void versionPrintsTheBuildAndItsStackAndRunsNothing() {
        List<String> ran = new java.util.ArrayList<>();
        Wiring wiring = new Wiring() {
            @Override
            public RuntimeInfo info() {
                return new RuntimeInfo("tool");
            }

            @Override
            public dev.vexelray.runtime.core.BuildInfo build() {
                return new dev.vexelray.runtime.core.BuildInfo("dev.app", "tool", "1", "abc+dirty.d1",
                        List.of("sibarum.atchung:atchung-core:1.5@def", "sibarum.intrabuf:intrabuf-runtime:0.1@123"));
            }

            @Override
            public void run(Host host) {
                ran.add("run");
            }
        };
        java.io.PrintStream out = System.out;
        java.io.ByteArrayOutputStream said = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(said, true, java.nio.charset.StandardCharsets.UTF_8));
        int status;
        try {
            status = Headless.host().launch(wiring, new String[]{"--version"});
        } finally {
            System.setOut(out);
        }
        assertEquals(0, status);
        assertEquals(List.of(), ran);
        String n = System.lineSeparator();
        assertEquals("dev.app:tool:1@abc+dirty.d1" + n + "  sibarum.atchung:atchung-core:1.5@def" + n
                + "  sibarum.intrabuf:intrabuf-runtime:0.1@123" + n, said.toString(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("-:-:-@unknown", Headless.version(dev.vexelray.runtime.core.BuildInfo.UNKNOWN),
                "a hand-written wiring, or a build without the plugin, says so");
    }

    /** A runtime that says it ran, and knows the one it may become: what a spawning wiring's dispatch is. */
    static final class Named extends Wiring {
        final String name;
        final List<String> ran;
        final Named other;

        Named(String name, List<String> ran, Named other) {
            this.name = name;
            this.ran = ran;
            this.other = other;
        }

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo(name, Set.of(name + ".greeting"));
        }

        @Override
        public Wiring runtime(String name) {
            Wiring own = super.runtime(name);
            return own != null || other == null ? own : other.runtime(name);
        }

        @Override
        public List<String> runtimes() {
            List<String> all = new ArrayList<>(super.runtimes());
            if (other != null) {
                all.addAll(other.runtimes());
            }
            return all;
        }

        @Override
        public void run(Host host) {
            ran.add(name + " " + host.setting(name + ".greeting", "-"));
        }
    }

    /** {@code --runtime=<name>} runs the runtime of that name, with the rest of the command line its own. */
    @Test
    void theRuntimeFlagPicksWhichRuntimeOfTheBinaryRuns() {
        List<String> ran = new ArrayList<>();
        Named parent = new Named("parent", ran, new Named("worker", ran, null));
        Headless run = Headless.host().spawned().at(Headless.Point.RUNNING, HeadlessHost::stop);
        assertEquals(0, run.launch(parent, new String[]{"--runtime=worker", "--worker.greeting=hi"}));
        assertEquals(0, Headless.host().spawned().at(Headless.Point.RUNNING, HeadlessHost::stop)
                .launch(parent, new String[0]));
        assertEquals(List.of("worker hi", "parent -"), ran);
        assertEquals(Headless.USAGE, Headless.host().spawned().launch(parent, new String[]{"--runtime=shard"}));
        assertEquals(List.of("parent", "worker"), parent.runtimes());
    }

    /**
     * What the application names to drive it (migration plan MQ5) is opened with the wiring that runs, before
     * {@code RUNNING}'s calls, and closed with the runtime's parts; one that throws leaves the runtime running undriven.
     */
    @Test
    void whatDrivesTheRuntimeIsOpenedWithTheWiringThatRunsAndClosedWithIt() {
        List<String> ran = new ArrayList<>();
        Named parent = new Named("parent", ran, new Named("worker", ran, null));
        List<String> driven = new ArrayList<>();
        Headless run = Headless.host().spawned()
                .driven((host, wiring) -> {
                    driven.add("open " + wiring.info().name());
                    return () -> driven.add("closed " + host.closed());
                })
                .at(Headless.Point.RUNNING, h -> driven.add("running"))
                .at(Headless.Point.RUNNING, HeadlessHost::stop);
        assertEquals(0, run.launch(parent, new String[]{"--runtime=worker"}));
        assertEquals(List.of("open worker", "running", "closed true"), driven);

        Headless broken = Headless.host().spawned()
                .driven((host, wiring) -> {
                    throw new IllegalStateException("port taken");
                })
                .at(Headless.Point.RUNNING, HeadlessHost::stop);
        assertEquals(0, broken.launch(parent, new String[0]), "a driver that throws is said, and the runtime runs");
    }

    /** What a {@code @VexelRuntime(name = "keeper", formerNames = "old-keeper")} reading one setting would generate. */
    static final class KeeperWiring extends Wiring {
        final List<String> said = Collections.synchronizedList(new ArrayList<>());
        final CompletableFuture<HeadlessHost> host = new CompletableFuture<>();

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("keeper", List.of("old-keeper"), Set.of("keeper.greeting"));
        }

        @Override
        public void config(Host host) {
            said.add(host.setting("keeper.greeting", "hello"));
            this.host.complete((HeadlessHost) host);
        }
    }

    /** Migration plan D14: the user's settings file is the third source, after a rename the former name's. */
    @Test
    void aStoredSettingIsReadFromTheFormerNamesFolderMovedToThisOnes(@TempDir Path dir) throws Exception {
        Path former = dir.resolve(".old-keeper");
        Files.createDirectories(former);
        Files.writeString(former.resolve("settings.properties"), "keeper.greeting=from the file\n");
        System.setProperty("old-keeper.home", former.toString());
        System.setProperty("keeper.home", dir.resolve(".keeper").toString());
        try {
            assertEquals(List.of("from the file"), keep(new String[0]));
            assertTrue(Files.isRegularFile(dir.resolve(".keeper").resolve("settings.properties")));
            assertTrue(Files.notExists(former), "moved, not copied");
            assertEquals(List.of("given"), keep(new String[]{"--keeper.greeting=given"}));
        } finally {
            System.clearProperty("old-keeper.home");
            System.clearProperty("keeper.home");
        }
    }

    private static List<String> keep(String[] args) throws Exception {
        KeeperWiring wiring = new KeeperWiring();
        CompletableFuture<Integer> exit = new CompletableFuture<>();
        Thread main = Thread.ofPlatform().name("main-for-test").start(
                () -> exit.complete(Headless.host().halter(s -> { }).launch(wiring, args)));
        HeadlessHost host = wiring.host.get(5, TimeUnit.SECONDS);
        assertTrue(host.settings() != null);
        host.stop();
        assertEquals(0, exit.get(10, TimeUnit.SECONDS));
        main.join();
        return wiring.said;
    }

    /**
     * Migration plan D17: a run that did not close leaves its marker, and the next start, with nobody to ask, writes the
     * bug report beside the log; this run's own marker goes when it closes.
     */
    @Test
    void anEarlierRunThatDidNotCloseGetsABugReportBesideTheLog() throws Exception {
        Path dir = Path.of("target", "bug-report-test").toAbsolutePath();
        Files.createDirectories(dir);
        try (var old = Files.list(dir)) {
            for (Path p : old.toList()) {
                Files.delete(p);
            }
        }
        Path gone = dir.resolve("reporter-running-999999999.marker");
        Files.writeString(gone, "1700000000000");
        sibarum.probe.LogConfig before = sibarum.probe.Logging.config();
        System.setProperty("log.dir", dir.toString());
        System.setProperty("log.file", "info");
        System.setProperty(Headless.BUG_REPORT, "write");
        try {
            Wiring wiring = new Wiring() {
                @Override
                public RuntimeInfo info() {
                    return new RuntimeInfo("reporter");
                }

                @Override
                public void run(Host host) {
                    host.lifecycle().on("started", "app.Stopper", ((HeadlessHost) host)::stop);
                }
            };
            assertEquals(0, Headless.host().halter(s -> { }).launch(wiring, new String[0]));
        } finally {
            System.clearProperty("log.dir");
            System.clearProperty("log.file");
            System.clearProperty(Headless.BUG_REPORT);
            sibarum.probe.Logging.configure(before);
        }
        assertTrue(Files.notExists(gone), "claimed");
        List<String> left;
        try (var files = Files.list(dir)) {
            left = files.map(p -> p.getFileName().toString()).sorted().toList();
        }
        assertTrue(left.stream().anyMatch(f -> f.startsWith("reporter-bug-report-") && f.endsWith(".zip")),
                left.toString());
        assertTrue(left.stream().noneMatch(f -> f.endsWith(".marker")), "this run closed: " + left);
    }

    @Test
    void aBugReportIsWrittenOutsideAnAutomationOrTestRunUnlessThePropertySays() {
        assertTrue(Headless.writesReport(sibarum.probe.Mode.DEV, null));
        assertTrue(Headless.writesReport(sibarum.probe.Mode.PACKAGED, null));
        assertFalse(Headless.writesReport(sibarum.probe.Mode.TEST, null));
        assertFalse(Headless.writesReport(sibarum.probe.Mode.AUTOMATION, null));
        assertTrue(Headless.writesReport(sibarum.probe.Mode.TEST, "write"));
        assertFalse(Headless.writesReport(sibarum.probe.Mode.DEV, "log"));
    }
}

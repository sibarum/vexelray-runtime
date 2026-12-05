package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Wiring;
import dev.vexelray.runtime.host.Headless;
import dev.vexelray.runtime.host.HeadlessHost;
import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code @Spawn} end to end (clean-slate plan R5, Q7): a child runtime compiled with the processors, then its parent
 * compiled against the child's classes, so the parent's processor reads what the link carries from the child's
 * generated {@code @Surface}; then the parent run, spawning the child in its JVM, and the two talking.
 */
final class SpawnTest {

    static final String API = "import dev.vexelray.runtime.api.*;\nimport sibarum.atchung.*;\n";

    /** The payloads, compiled with the child: the parent sees them as class files, as from another module. */
    static final String PING = """
            package app.wire;
            import dev.vexelray.runtime.api.*;
            import sibarum.atchung.*;
            import sibarum.intrabuf.annotation.IntrabufMessage;
            @IntrabufMessage(name = "spawn.Ping")
            public record Ping(@IdempotencyKey String id, int n) {
                public static final Topic<Ping> TOPIC = Topic.edge(Ping.class);
            }
            """;

    static final String PONG = """
            package app.wire;
            import dev.vexelray.runtime.api.*;
            import sibarum.atchung.*;
            import sibarum.intrabuf.annotation.IntrabufMessage;
            @IntrabufMessage(name = "spawn.Pong")
            public record Pong(@IdempotencyKey String id, int n, String thread) {
                public static final Topic<Pong> TOPIC = Topic.edge(Pong.class);
            }
            """;

    /** Each runtime's own traffic on one topic, kept home. */
    static final String BEAT = """
            package app.wire;
            import dev.vexelray.runtime.api.*;
            import sibarum.atchung.*;
            import sibarum.intrabuf.annotation.IntrabufMessage;
            @IntrabufMessage(name = "spawn.Beat")
            public record Beat(@IdempotencyKey String id) {
                @Local public static final Topic<Beat> TOPIC = Topic.edge(Beat.class);
            }
            """;

    static final String ANSWERER = """
            package app.worker;
            import app.wire.*;
            import dev.vexelray.runtime.api.*;
            import sibarum.atchung.*;
            @Daemon
            public final class Answerer {
                private final Sender<Pong> pongs;
                private final Sender<Beat> beats;
                public Answerer(Sender<Pong> pongs, Sender<Beat> beats) {
                    this.pongs = pongs;
                    this.beats = beats;
                }
                @Subscribe
                public void ping(Ping ping) {
                    pongs.send(new Pong(ping.id(), ping.n() * 10,
                            Thread.currentThread().getName() + "@" + ProcessHandle.current().pid()));
                    beats.send(new Beat(ping.id()));
                }
                @Subscribe
                public void beat(Beat beat) {
                    dev.vexelray.runtime.link.Heard.say("worker beat " + beat.id());
                }
            }
            """;

    static final String WORKER = """
            package app.worker;
            import dev.vexelray.runtime.api.*;
            @VexelRuntime(name = "worker")
            public final class Worker {
            }
            """;

    static final String ASKER = """
            package app;
            import app.wire.*;
            import dev.vexelray.runtime.api.*;
            import sibarum.atchung.*;
            @Daemon
            public final class Asker {
                private final Sender<Ping> pings;
                private final Sender<Beat> beats;
                public Asker(Sender<Ping> pings, Sender<Beat> beats) {
                    this.pings = pings;
                    this.beats = beats;
                }
                @Started
                public void ask() {
                    for (int n = 1; n <= 3; n++) {
                        pings.send(new Ping("p" + n, n));
                    }
                }
                @Subscribe
                public void pong(Pong pong) {
                    dev.vexelray.runtime.link.Heard.say("pong " + pong.n() + " on " + pong.thread());
                    System.out.println("pong " + pong.n() + " on " + pong.thread());
                    beats.send(new Beat("parent-" + pong.id()));
                }
                @Subscribe
                public void beat(Beat beat) {
                    dev.vexelray.runtime.link.Heard.say("parent beat " + beat.id());
                }
            }
            """;

    static final String PARENT = """
            package app;
            import dev.vexelray.runtime.api.*;
            @VexelRuntime(name = "parent")
            @Spawn(runtime = app.worker.Worker.class)
            public final class Parent {
            }
            """;

    @TempDir
    Path dir;

    @BeforeEach
    void clear() {
        Heard.LINES.clear();
    }

    private Compiled child() {
        Compiled child = Compilation.of(PING, PONG, BEAT, ANSWERER, WORKER).in(dir.resolve("child")).run();
        assertTrue(child.ok(), child.toString());
        return child;
    }

    private Compiled parent(Compiled child, String... sources) {
        return Compilation.of(sources).in(dir.resolve("parent")).classpath(child.classes()).run();
    }

    @Test
    void theChildsWiringCarriesItsSurfaceAndTheParentsSpawnsItWithWhatTheLinkCarries() {
        Compiled child = child();
        String worker = child.generated("app/worker/WorkerWiring.java");
        assertTrue(worker.contains("public final class WorkerWiring"), worker);
        assertTrue(worker.contains("@dev.vexelray.runtime.api.Surface(\n        sends = {\n                app.wire.Pong.class},\n"
                + "        hears = {\n                app.wire.Ping.class})"), worker);

        Compiled parent = parent(child, ASKER, PARENT);
        assertTrue(parent.ok(), parent.toString());
        assertTrue(parent.notes().stream().anyMatch(n -> n.getMessage(null)
                .equals("@Spawn worker carries down Ping, and up Pong")), parent.toString());
        String wiring = parent.generated("app/ParentWiring.java");
        assertTrue(wiring.contains("        link0().spawn(host);\n"), wiring);
        assertTrue(wiring.contains("""
                    private static dev.vexelray.runtime.link.Link.Spawn link0() {
                        return dev.vexelray.runtime.link.Link.child("worker", new app.worker.WorkerWiring())
                                .over(dev.vexelray.runtime.link.Link.Transport.LOCAL)
                                .entry("app.Parent")
                                .required(true)
                                .down(app.wire.Ping.TOPIC, app.wire.PingIntrabuf.CODEC)
                                .up(app.wire.Pong.TOPIC, app.wire.PongIntrabuf.CODEC);
                    }
                """), wiring);
        assertTrue(wiring.contains("return own != null ? own : dev.vexelray.runtime.link.Link.runtime(name, link0());"),
                wiring);
        assertTrue(wiring.contains("return dev.vexelray.runtime.link.Link.settingKeys(super.settingKeys(), link0());"),
                wiring);
        assertTrue(wiring.contains("spawns = {\n                app.worker.Worker.class}"), wiring);
    }

    /** The generated parent, run: it spawns the child, asks it three times, hears three answers, and closes it first. */
    @Test
    void theGeneratedParentSpawnsItsChildAndTheyTalk() throws Exception {
        Compiled child = child();
        Compiled parent = parent(child, ASKER, PARENT);
        assertTrue(parent.ok(), parent.toString());
        try (URLClassLoader loader = new URLClassLoader(new URL[]{parent.classes().toUri().toURL(),
                child.classes().toUri().toURL()}, SpawnTest.class.getClassLoader())) {
            Wiring wiring = (Wiring) loader.loadClass("app.ParentWiring").getConstructor().newInstance();
            CompletableFuture<HeadlessHost> running = new CompletableFuture<>();
            CompletableFuture<Integer> status = new CompletableFuture<>();
            Thread.ofPlatform().name("parent-main").start(() -> {
                try {
                    status.complete(Headless.host().spawned().at(Headless.Point.RUNNING, running::complete)
                            .launch(wiring, new String[0]));
                } catch (Throwable t) {
                    status.completeExceptionally(t);
                }
            });
            HeadlessHost host = running.get(30, TimeUnit.SECONDS);
            List<String> pongs = new ArrayList<>();
            List<String> beats = new ArrayList<>();
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while ((pongs.size() < 3 || beats.size() < 6) && System.nanoTime() < until) {
                String line = Heard.LINES.poll(100, TimeUnit.MILLISECONDS);
                if (line != null) {
                    (line.startsWith("pong") ? pongs : beats).add(line);
                }
            }
            String on = " on vexel-daemon-answerer@" + ProcessHandle.current().pid();
            assertEquals(List.of("pong 10" + on, "pong 20" + on, "pong 30" + on), pongs,
                    "answered across the link, in order, on the child, in this JVM");
            assertEquals(3, beats.stream().filter(t -> t.startsWith("worker beat p")).count(), beats.toString());
            assertEquals(3, beats.stream().filter(t -> t.startsWith("parent beat parent-")).count(),
                    "a @Local topic stays in its runtime: " + beats);
            host.stop();
            assertEquals(0, status.get(30, TimeUnit.SECONDS));
        }
    }

    @Test
    void aSpawnNamesARuntimesEntry() {
        Compiled child = child();
        Compiled parent = parent(child, ASKER, PARENT.replace("app.worker.Worker.class", "app.worker.Answerer.class"));
        parent.errorAt("names a class that is not a runtime's entry", "public final class Parent");
    }

    /** The parent as an application: its own main, spawning its worker as a process of its own. */
    static final String PARENT_PROCESS = """
            package app;
            import dev.vexelray.runtime.api.*;
            @VexelRuntime(name = "parent")
            @Spawn(runtime = app.worker.Worker.class, in = Spawn.In.CHILD_PROCESS, over = Spawn.Over.UDS, restarts = 1)
            public final class Parent {
                public static void main(String[] args) {
                    dev.vexelray.runtime.host.Headless.run(new ParentWiring(), args);
                }
            }
            """;

    /**
     * The generated parent run as an application, from its own main: it starts its worker from its own binary with
     * {@code --runtime=worker}, the two talk across processes, and when the parent is killed without a close, its
     * worker, losing its link, closes by itself.
     */
    @Test
    void aGeneratedParentRunsItsChildAsAProcessFromItsOwnBinary() throws Exception {
        Compiled child = child();
        Compiled parent = parent(child, ASKER, PARENT_PROCESS);
        assertTrue(parent.ok(), parent.toString());
        String wiring = parent.generated("app/ParentWiring.java");
        assertTrue(wiring.contains(".in(dev.vexelray.runtime.link.Link.In.CHILD_PROCESS)\n"
                + "                .entry(\"app.Parent\")\n"), wiring);
        assertTrue(wiring.contains(".restartOnFailure(1)\n"), wiring);

        String cp = System.getProperty("java.class.path") + java.io.File.pathSeparator + parent.classes()
                + java.io.File.pathSeparator + child.classes();
        String javaExe = Path.of(System.getProperty("java.home"), "bin", "java").toString();

        Process unknown = new ProcessBuilder(javaExe, "-cp", cp, "app.Parent", "--runtime=shard")
                .redirectErrorStream(true).start();
        String said = new String(unknown.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(Headless.USAGE, unknown.waitFor());
        assertTrue(said.contains("no runtime 'shard' in this binary; it runs [parent, worker]"), said);

        Process app = new ProcessBuilder(javaExe, "-cp", cp, "app.Parent").redirectErrorStream(true).start();
        java.util.concurrent.BlockingQueue<String> lines = new java.util.concurrent.LinkedBlockingQueue<>();
        Thread.ofVirtual().start(() -> {
            try (var in = new java.io.BufferedReader(new java.io.InputStreamReader(app.getInputStream(),
                    java.nio.charset.StandardCharsets.UTF_8))) {
                for (String line; (line = in.readLine()) != null; ) {
                    lines.add(line);
                }
            } catch (java.io.IOException e) {
                // the process is gone
            }
        });
        try {
            List<String> pongs = new ArrayList<>();
            List<String> all = new ArrayList<>();
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            while (pongs.size() < 3 && System.nanoTime() < until) {
                String line = lines.poll(100, TimeUnit.MILLISECONDS);
                if (line != null) {
                    all.add(line);
                    if (line.startsWith("pong ")) {
                        pongs.add(line);
                    }
                }
            }
            assertEquals(3, pongs.size(), String.join("\n", all));
            long worker = Long.parseLong(pongs.get(0).substring(pongs.get(0).lastIndexOf('@') + 1));
            assertTrue(worker != app.pid() && worker != ProcessHandle.current().pid(), pongs.toString());
            assertEquals(List.of("pong 10 on vexel-daemon-answerer@" + worker, "pong 20 on vexel-daemon-answerer@"
                    + worker, "pong 30 on vexel-daemon-answerer@" + worker), pongs, "answered in the worker's process");

            app.destroyForcibly();      // no close: the worker only sees its link drop
            assertTrue(app.waitFor(30, TimeUnit.SECONDS));
            ProcessHandle w = ProcessHandle.of(worker).orElse(null);
            assertTrue(w == null || w.onExit().get(30, TimeUnit.SECONDS) != null, "the worker closed by itself");
        } finally {
            app.destroyForcibly();
        }
    }

    /** A child compiled without the intrabuf processor has no codecs, and its parent is told where to add it. */
    @Test
    void aCrossingRecordNeedsItsCodec() {
        Compiled noCodecs = Compilation.of(PING, PONG, BEAT, ANSWERER, WORKER).in(dir.resolve("no-codecs"))
                .processors(new dev.vexelray.runtime.processor.RuntimeProcessor()).run();
        assertTrue(noCodecs.ok(), noCodecs.toString());
        Compiled parent = parent(noCodecs, ASKER, PARENT);
        parent.errorAt("Ping crosses @Spawn worker, and its intrabuf codec is not on the class path",
                "public final class Parent");
    }

    /** A state the parent owns and its spawned-only child reads: the child's half of Q7. */
    static final String MODE = """
            package app.wire;
            import dev.vexelray.runtime.api.*;
            import sibarum.atchung.*;
            import sibarum.intrabuf.annotation.IntrabufMessage;
            @Bindable
            @IntrabufMessage(name = "spawn.Mode")
            public record Mode(String name) {
                public static final Topic<Mode> TOPIC = Topic.state(Mode.class);
                public static final Mode INITIAL = new Mode("idle");
            }
            """;

    static final String WATCHER = """
            package app.watch;
            import app.wire.*;
            import dev.vexelray.runtime.api.*;
            @Daemon
            public final class Watcher {
                private final Live<Mode> mode;
                public Watcher(Live<Mode> mode) {
                    this.mode = mode;
                }
                @Changed
                void changed(Mode now) {
                    dev.vexelray.runtime.link.Heard.say("watcher saw " + now.name() + " on "
                            + Thread.currentThread().getName());
                }
            }
            """;

    static final String WATCH = """
            package app.watch;
            import dev.vexelray.runtime.api.*;
            @VexelRuntime(name = "watcher", spawned = true)
            public final class Watch {
            }
            """;

    static final String SETTER = """
            package app;
            import app.wire.*;
            import dev.vexelray.runtime.api.*;
            @Daemon
            public final class Setter {
                private final Owned<Mode> mode;
                public Setter(Owned<Mode> mode) {
                    this.mode = mode;
                }
                @Started
                public void set() {
                    mode.update(m -> new Mode("busy"));
                }
            }
            """;

    static final String HOME = """
            package app;
            import dev.vexelray.runtime.api.*;
            @VexelRuntime(name = "home")
            @Spawn(runtime = app.watch.Watch.class)
            public final class Home {
            }
            """;

    /**
     * The child's half of Q7: a runtime that runs only as a spawned one reads a state nothing in it owns. Its own
     * compilation notes it and carries it on its surface; the compilation that spawns it is refused without an owner,
     * and with one, the two run, the parent's write reaching the child.
     */
    @Test
    void aSpawnedOnlyChildReadsWhatItsParentOwns() throws Exception {
        Compiled refused = Compilation.of(MODE, WATCHER, WATCH.replace(", spawned = true", ""))
                .in(dir.resolve("standalone")).run();
        refused.errorAt("Watcher reads Mode, and nothing in this runtime owns it", "public Watcher(Live<Mode> mode)");

        Compiled child = Compilation.of(MODE, WATCHER, WATCH).in(dir.resolve("watch")).run();
        assertTrue(child.ok(), child.toString());
        assertTrue(child.notes().stream().anyMatch(n -> n.getMessage(null).startsWith("Watcher reads Mode, and nothing"
                + " in this runtime owns it. It runs only as a spawned runtime")), child.toString());
        assertTrue(child.generated("app/watch/WatchWiring.java").contains("fromParent = {\n"
                + "                app.wire.Mode.class}"), child.generated("app/watch/WatchWiring.java"));

        Compiled orphan = parent(child, HOME);
        orphan.errorAt("watcher reads Mode, and nothing in it owns it: it runs only as a spawned runtime, so the runtime"
                + " that spawns it must, and nothing here writes Mode", "public final class Home");

        Compiled parent = Compilation.of(SETTER, HOME).in(dir.resolve("home")).classpath(child.classes()).run();
        assertTrue(parent.ok(), parent.toString());
        try (URLClassLoader loader = new URLClassLoader(new URL[]{parent.classes().toUri().toURL(),
                child.classes().toUri().toURL()}, SpawnTest.class.getClassLoader());
             Runtimes.Running app = Runtimes.of((Wiring) loader.loadClass("app.HomeWiring").getConstructor()
                     .newInstance()).launch()) {
            String saw = Heard.LINES.poll(30, TimeUnit.SECONDS);
            assertEquals("watcher saw busy on vexel-daemon-watcher", saw, "the parent's write reached the child");
            assertEquals(0, app.stop());
        }
    }

    /** A child compiled without the runtime processor has no wiring, so no surface, for its parent to read. */
    @Test
    void aSpawnedRuntimeIsCompiledFirstWithTheProcessor() {
        Compiled bare = Compilation.of(PING, PONG, BEAT, ANSWERER, WORKER).in(dir.resolve("bare")).processors().run();
        assertTrue(bare.ok(), bare.toString());
        Compiled parent = parent(bare, ASKER, PARENT);
        parent.errorAt("its generated wiring, app.worker.WorkerWiring, is not on the class path",
                "public final class Parent");
    }

    // --- a counted spawn (Q22) -------------------------------------------------------------------------------------

    /** One instance of a counted child: it answers each ping with its number times its factor, and says who it is. */
    static final String HAND = """
            package app.hand;
            import app.wire.*;
            import dev.vexelray.runtime.api.*;
            import sibarum.atchung.*;
            @Daemon
            public final class Hand {
                private final Sender<Pong> pongs;
                private final String instance;
                private final int factor;
                public Hand(Sender<Pong> pongs, @Setting(value = "spawn.instance", def = "none") String instance,
                            @Setting(value = "hand.factor", def = "1") int factor) {
                    this.pongs = pongs;
                    this.instance = instance;
                    this.factor = factor;
                }
                @Subscribe
                public void ping(Ping ping) {
                    pongs.send(new Pong(ping.id(), ping.n() * factor, instance));
                }
            }
            """;

    static final String HANDS = """
            package app.hand;
            import dev.vexelray.runtime.api.*;
            @VexelRuntime(name = "hands")
            public final class Hands {
            }
            """;

    static final String CREW = """
            package app;
            import dev.vexelray.runtime.api.*;
            @VexelRuntime(name = "parent")
            @Spawn(runtime = app.hand.Hands.class, count = 3)
            public final class Parent {
            }
            """;

    /**
     * Q22: a parent declared {@code @Spawn(count = 3)} runs three instances, each named and given its own factor by a
     * placeholder on the parent's command line; every ping reaches every instance, and every answer comes back.
     */
    @Test
    void aCountedSpawnRunsEachInstanceWithItsOwnSettings() throws Exception {
        Compiled child = Compilation.of(PING, PONG, HAND, HANDS).in(dir.resolve("hands")).run();
        assertTrue(child.ok(), child.toString());
        Compiled parent = Compilation.of(ASKER, BEAT, CREW).in(dir.resolve("crew")).classpath(child.classes()).run();
        assertTrue(parent.ok(), parent.toString());
        String wiring = parent.generated("app/ParentWiring.java");
        assertTrue(wiring.contains("        link0().spawnAll(host);\n"), wiring);
        assertTrue(wiring.contains("                .count(3)\n"), wiring);
        assertTrue(parent.notes().stream().anyMatch(n -> n.getMessage(null)
                .equals("@Spawn hands carries down Ping to every instance, and up Pong")), parent.toString());

        try (URLClassLoader loader = new URLClassLoader(new URL[]{parent.classes().toUri().toURL(),
                child.classes().toUri().toURL()}, SpawnTest.class.getClassLoader());
             Runtimes.Running app = Runtimes.of((Wiring) loader.loadClass("app.ParentWiring").getConstructor()
                     .newInstance()).launch("--hand.factor=1{index}")) {
            java.util.Set<String> pongs = new java.util.TreeSet<>();
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (pongs.size() < 9 && System.nanoTime() < until) {
                String line = Heard.LINES.poll(100, TimeUnit.MILLISECONDS);
                if (line != null && line.startsWith("pong")) {
                    pongs.add(line);
                }
            }
            java.util.Set<String> expected = new java.util.TreeSet<>();
            for (int i = 0; i < 3; i++) {
                for (int n = 1; n <= 3; n++) {
                    expected.add("pong " + n * (10 + i) + " on hands-" + i);
                }
            }
            assertEquals(expected, pongs, "three pings to each of three instances, each with its factor");
            assertEquals(0, app.stop());
        }
    }

    static final String LOAD = """
            package app.wire;
            import dev.vexelray.runtime.api.*;
            import sibarum.atchung.*;
            import sibarum.intrabuf.annotation.IntrabufMessage;
            @Bindable
            @IntrabufMessage(name = "spawn.Load")
            public record Load(int n) {
                public static final Topic<Load> TOPIC = Topic.state(Load.class);
                public static final Load INITIAL = new Load(0);
            }
            """;

    /** Q22: a state carried up from a counted spawn is refused unkeyed: the parent would hold whichever spoke last. */
    @Test
    void aCountedSpawnCarryingAnUnkeyedStateUpIsRefused() {
        Compiled child = Compilation.of(LOAD,
                "package app.load;\nimport app.wire.*;\nimport dev.vexelray.runtime.api.*;\n@Daemon\n"
                        + "public final class Meter {\n    public Meter(Owned<Load> load) {}\n}\n",
                "package app.load;\nimport dev.vexelray.runtime.api.*;\n@VexelRuntime(name = \"meters\")\n"
                        + "public final class Meters {}\n").in(dir.resolve("meters")).run();
        assertTrue(child.ok(), child.toString());
        String reader = "package app;\nimport app.wire.*;\nimport dev.vexelray.runtime.api.*;\n@Daemon\n"
                + "public final class Gauge {\n    public Gauge(Live<Load> load) {}\n}\n";
        String spawns = "package app;\nimport dev.vexelray.runtime.api.*;\n@VexelRuntime(name = \"board\")\n"
                + "@Spawn(runtime = app.load.Meters.class%s)\npublic final class Board {}\n";
        Compiled counted = Compilation.of(reader, spawns.formatted(", count = 2")).in(dir.resolve("board"))
                .classpath(child.classes()).run();
        counted.errorAt("Load is a state @Spawn meters carries up, and the spawn is counted, so each instance writes"
                + " it and it holds whichever spoke last", "public final class Board");
        Compiled single = Compilation.of(reader, spawns.formatted("")).in(dir.resolve("board-one"))
                .classpath(child.classes()).run();
        assertTrue(single.ok(), "one child writes it once: " + single);
    }
}

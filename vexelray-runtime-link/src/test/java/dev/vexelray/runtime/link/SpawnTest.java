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

    /** A child compiled without the runtime processor has no wiring, so no surface, for its parent to read. */
    @Test
    void aSpawnedRuntimeIsCompiledFirstWithTheProcessor() {
        Compiled bare = Compilation.of(PING, PONG, BEAT, ANSWERER, WORKER).in(dir.resolve("bare")).processors().run();
        assertTrue(bare.ok(), bare.toString());
        Compiled parent = parent(bare, ASKER, PARENT);
        parent.errorAt("its generated wiring, app.worker.WorkerWiring, is not on the class path",
                "public final class Parent");
    }
}

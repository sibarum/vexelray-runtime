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
                    pongs.send(new Pong(ping.id(), ping.n() * 10, Thread.currentThread().getName()));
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
        assertTrue(wiring.contains("""
                        dev.vexelray.runtime.link.Link.child(host, "worker", new app.worker.WorkerWiring())
                                .over(dev.vexelray.runtime.link.Link.Transport.LOCAL)
                                .required(true)
                                .down(app.wire.Ping.TOPIC, app.wire.PingIntrabuf.CODEC)
                                .up(app.wire.Pong.TOPIC, app.wire.PongIntrabuf.CODEC)
                                .spawn();
                """), wiring);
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
            assertEquals(List.of("pong 10 on vexel-daemon-answerer", "pong 20 on vexel-daemon-answerer",
                    "pong 30 on vexel-daemon-answerer"), pongs, "answered across the link, in order, on the child");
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

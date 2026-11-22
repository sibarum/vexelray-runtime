package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Launch;
import dev.vexelray.runtime.core.Wiring;
import dev.vexelray.runtime.model.Channel;
import dev.vexelray.runtime.model.Environment;
import dev.vexelray.runtime.model.Generator;
import dev.vexelray.runtime.model.Hook;
import dev.vexelray.runtime.model.Mailbox;
import dev.vexelray.runtime.model.Model;
import dev.vexelray.runtime.model.Param;
import dev.vexelray.runtime.model.Part;
import dev.vexelray.runtime.model.Type;
import dev.vexelray.runtime.model.Value;
import dev.vexelray.runtime.model.Where;
import dev.vexelray.runtime.processor.HeadlessProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The sample runtime built through a hand-written model, with no annotations and no javac front end: its wiring is
 * generated, held to a golden file, compiled, and run on a real host (clean-slate plan R3: "the model is the contract").
 * When the annotation processor exists, the same sample read from annotations must generate the same golden wiring.
 */
final class GeneratedWiringTest {

    static final String PKG = "dev.vexelray.runtime.host.sample.";
    static final String WIRING = PKG + "SampleWiring";
    static final String GOLDEN = "SampleWiring.java.golden";

    static Type t(String simple) {
        return Type.of(PKG + simple);
    }

    static Type sender(Type payload) {
        return Type.of(Environment.SENDER, payload);
    }

    static Part.Provider recipe(String method, Type returns, Set<String> modes, Param... params) {
        return new Part.Provider(PKG + "SampleConfig", method, returns, List.of(params), false, false, modes,
                Where.named("SampleConfig." + method + "()"));
    }

    /** What a front end would build from the sample's declarations. */
    static Model sample() {
        Type put = t("Put");
        Type stored = t("Stored");
        Type shout = t("Shout");
        Type shouted = t("Shouted");
        Type counted = t("Counted");
        Type greeting = t("Greeting");
        Type piece = t("Piece");
        Type journal = t("Journal");
        return Model.in(new HeadlessProfile().environment())
                .channel(Channel.edge(put, PKG + "Put.TOPIC"))
                .channel(Channel.edge(stored, PKG + "Stored.TOPIC"))
                .channel(Channel.edge(shout, PKG + "Shout.TOPIC"))
                .channel(Channel.edge(shouted, PKG + "Shouted.TOPIC"))
                .channel(Channel.state(counted, PKG + "Counted.TOPIC"))
                .value(Value.wire(put, false, true))
                .value(Value.wire(stored, false, false))
                .value(Value.closeable(journal))
                .part(new Part.Daemon(t("Store"), false,
                        List.of(Param.of("journal", journal).asLocal(), Param.of("stored", sender(stored))),
                        List.of(Mailbox.of("put", put)), List.of(),
                        List.of(Hook.of("started", "open"), Hook.of("stopping", "flush")), Set.of(), Where.named("Store")))
                .part(new Part.Component(t("Counter"), Part.Component.DEFAULT_LANE, false, List.of(),
                        List.of(Param.of("counted", sender(counted))),
                        List.of(Mailbox.of("stored", stored), Mailbox.of("shouted", shouted)), List.of(), List.of(),
                        Set.of(), Where.named("Counter")))
                .part(new Part.Job(t("Shouter"), Part.Job.Kind.JOB, shout, shouted, List.of(), List.of(), List.of(),
                        Set.of(), Where.named("Shouter")))
                .part(recipe("greeting", greeting, Set.of(),
                        Param.of("text", Type.of("java.lang.String")).setting("sample.greeting", "hello")))
                .part(recipe("left", piece, Set.of()))
                .part(recipe("right", piece, Set.of()))
                .part(recipe("shelf", t("Shelf"), Set.of(), Param.of("pieces", Type.of(Environment.ALL, piece))))
                .part(recipe("journal", journal, Set.of()))
                .part(recipe("banner", t("Banner"), Set.of("session"), Param.of("greeting", greeting)))
                .part(recipe("announce", Type.VOID, Set.of(), Param.of("journal", journal),
                        Param.of("greeting", greeting)))
                .build();
    }

    static String generate() {
        Model model = sample();
        Model.Outcome outcome = model.check();
        assertTrue(outcome.errors().isEmpty(), outcome.problems().toString());
        Generator.Result result = Generator.write(model, outcome.plan(),
                new HeadlessProfile().target(WIRING, "sample"));
        assertTrue(!result.failed(), result.problems().toString());
        return result.source();
    }

    @Test
    void theGeneratedWiringIsTheGoldenOne() throws IOException {
        String actual = generate();
        String golden;
        try (InputStream in = GeneratedWiringTest.class.getResourceAsStream(GOLDEN)) {
            golden = in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
        if (!actual.equals(golden)) {
            Path out = Paths.get("target", GOLDEN + ".actual");
            Files.writeString(out, actual);
            fail("the generated wiring differs from " + GOLDEN + " (or it is missing); what was generated is in "
                    + out.toAbsolutePath() + ". If the change is meant, copy it over the golden file");
        }
    }

    @Test
    void theGeneratedWiringCompilesAndRuns(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("src/dev/vexelray/runtime/host/sample/SampleWiring.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, generate());
        Path classes = Files.createDirectories(dir.resolve("classes"));
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        int status = javac.run(null, null, errors, "-classpath", System.getProperty("java.class.path"),
                "-d", classes.toString(), "-Xlint:all", "-Werror", source.toString());
        assertEquals(0, status, errors.toString(StandardCharsets.UTF_8));

        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()},
                GeneratedWiringTest.class.getClassLoader())) {
            Class<?> type = loader.loadClass(WIRING);
            var constructor = type.getDeclaredConstructor();
            constructor.setAccessible(true);
            Wiring wiring = (Wiring) constructor.newInstance();
            assertEquals(Set.of("sample.greeting"), wiring.info().settingKeys());

            Host host = new Host(Launch.parse(new String[] {"--sample.greeting=hi"}, "sample",
                    wiring.info().settingKeys()), wiring.info());
            CountDownLatch counted = new CountDownLatch(1);
            CountDownLatch shouted = new CountDownLatch(1);
            host.bus().subscribe(Counted.TOPIC, c -> counted.countDown());
            host.bus().subscribe(Shouted.TOPIC, s -> shouted.countDown());
            Journal journal;
            Counter counter;
            try {
                wiring.config(host);
                wiring.run(host);
                host.start();
                journal = (Journal) accessor(type, "journal").invoke(wiring);
                counter = (Counter) accessor(type, "counter").invoke(wiring);
                assertEquals(new Shelf(List.of("left", "right")), accessor(type, "shelf").invoke(wiring));
                assertEquals(new Banner("HI"), accessor(type, "banner").invoke(wiring));

                host.senders().to(Put.TOPIC).send(new Put("k1", "first line"));
                host.senders().to(Shout.TOPIC).send(new Shout("hey"));
                assertTrue(counted.await(5, TimeUnit.SECONDS), "the counter heard what the store stored");
                assertTrue(shouted.await(5, TimeUnit.SECONDS), "the job answered");
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (counter.lastShout() == null && System.nanoTime() < deadline) {
                    Thread.onSpinWait();
                }
            } finally {
                host.close();
            }
            assertNotNull(counter);
            assertEquals("HEY!", counter.lastShout());
            List<String> lines = journal.lines();
            assertEquals("announce hi", lines.get(0));
            assertTrue(lines.get(1).startsWith("open on "), lines.toString());
            assertEquals(List.of("first line", "flush"), lines.subList(2, lines.size()));
            assertTrue(journal.closed(), "the disposer closed the journal");
        }
    }

    private static Method accessor(Class<?> type, String name) throws NoSuchMethodException {
        Method m = type.getDeclaredMethod(name);
        m.setAccessible(true);
        return m;
    }
}

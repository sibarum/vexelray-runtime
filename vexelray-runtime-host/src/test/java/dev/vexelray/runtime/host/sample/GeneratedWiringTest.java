package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Launch;
import dev.vexelray.runtime.model.Bound;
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
import dev.vexelray.runtime.testing.Golden;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        Type total = t("Total");
        Type level = t("Level");
        Type mark = t("Mark");
        return Model.in(new HeadlessProfile().environment())
                .channel(Channel.state(total, PKG + "Total.TOPIC"))
                .channel(Channel.state(level, PKG + "Level.TOPIC"))
                .channel(Channel.state(mark, PKG + "Mark.TOPIC"))
                .value(Value.wire(level, false, false))
                .value(Value.wire(mark, false, false))
                // The binding chain (bindings plan B2), bound as the processor reads it: a part's Owned, then its
                // derivations, then its Live, then what a derivation or a @Changed hook reads for it. Parts in name
                // order, as the processor reads them.
                .part(new Part.Daemon(t("Board"), false, List.of(), List.of(),
                        List.of(Bound.derives("mark", mark, level).onChanged(Bound.OnChanged.of("show")),
                                Bound.reads(level)),
                        List.of(), Set.of(), Where.named("Board")))
                .channel(Channel.edge(put, PKG + "Put.TOPIC"))
                .channel(Channel.edge(stored, PKG + "Stored.TOPIC"))
                .channel(Channel.edge(shout, PKG + "Shout.TOPIC"))
                .channel(Channel.edge(shouted, PKG + "Shouted.TOPIC"))
                .channel(Channel.state(counted, PKG + "Counted.TOPIC"))
                .channel(Channel.state(t("Heard"), PKG + "Heard.TOPIC"))
                .value(Value.wire(put, false, true))
                .value(Value.wire(stored, false, false))
                .value(Value.closeable(journal))
                .part(new Part.Component(t("Counter"), Part.Component.DEFAULT_LANE, false, List.of(),
                        List.of(Param.of("counted", sender(counted)), Param.of("heard", sender(t("Heard"))),
                                Param.of("total", Type.of(Environment.OWNED, total))),
                        List.of(Mailbox.of("stored", stored), Mailbox.of("shouted", shouted)),
                        List.of(Bound.owns(total)), List.of(), Set.of(), Where.named("Counter")))
                .part(new Part.Component(t("Gauge"), Part.Component.DEFAULT_LANE, false, List.of(), List.of(),
                        List.of(), List.of(Bound.derives("level", level, total), Bound.reads(total)), List.of(),
                        Set.of(), Where.named("Gauge")))
                .part(new Part.Job(t("Ledger"), Part.Job.Kind.DESTINATION, null, null,
                        List.of(Param.of("journal", journal)), List.of(), List.of(), Set.of(), Where.named("Ledger"),
                        Part.Job.SHARED_LANE, null, false,
                        new Part.Job.Connection(t("Tape"), List.of(Mailbox.of("write", stored)), false)))
                .part(new Part.Job(t("Shouter"), Part.Job.Kind.JOB, shout, shouted, List.of(), List.of(), List.of(),
                        Set.of(), Where.named("Shouter")))
                .part(new Part.Daemon(t("Store"), false,
                        List.of(Param.of("journal", journal).asLocal(), Param.of("stored", sender(stored))),
                        List.of(Mailbox.of("put", put)), List.of(),
                        List.of(Hook.of("started", "open"), Hook.of("stopping", "flush")), Set.of(), Where.named("Store")))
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

    static void matchesGolden(String actual, String what) {
        Golden.assertMatches(GeneratedWiringTest.class, GOLDEN, actual, what);
    }

    /** The hand-written model generates the golden wiring: the model is the contract. */
    @Test
    void theModelGeneratesTheGoldenWiring() throws IOException {
        matchesGolden(generate(), "from-model");
    }

    /** The annotated sample, compiled by the build with the processor, generates the same golden wiring. */
    @Test
    void theAnnotationProcessorGeneratesTheGoldenWiring() throws IOException {
        Path generated = Paths.get("target", "generated-test-sources", "test-annotations", "dev", "vexelray", "runtime",
                "host", "sample", "SampleWiring.java");
        assertTrue(Files.exists(generated), "the build did not run the processor over the sample: " + generated);
        matchesGolden(Files.readString(generated), "from-processor");
    }

    /** The golden wiring is clean under every lint, so an application's -Werror build takes it. */
    @Test
    void theGeneratedWiringCompilesWithoutAWarning(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("src/dev/vexelray/runtime/host/sample/SampleWiring.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, generate());
        Path classes = Files.createDirectories(dir.resolve("classes"));
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        int status = javac.run(null, null, errors, "-classpath", System.getProperty("java.class.path"),
                "-proc:none", "-d", classes.toString(), "-Xlint:all", "-Werror", source.toString());
        assertEquals(0, status, errors.toString(StandardCharsets.UTF_8));
    }

    /** The wiring the build generated runs the sample on a real host. */
    @Test
    void theGeneratedWiringRuns() throws Exception {
        SampleWiring wiring = new SampleWiring();
        assertEquals(Set.of("sample.greeting"), wiring.info().settingKeys());
        Host host = new Host(Launch.parse(new String[] {"--sample.greeting=hi"}, "sample",
                wiring.info().settingKeys()), wiring.info());
        CountDownLatch counted = new CountDownLatch(1);
        CountDownLatch shouted = new CountDownLatch(1);
        host.bus().subscribe(Counted.TOPIC, c -> counted.countDown());
        host.bus().subscribe(Shouted.TOPIC, s -> shouted.countDown());
        java.util.concurrent.CompletableFuture<String> heard = new java.util.concurrent.CompletableFuture<>();
        host.bus().subscribe(Heard.TOPIC, h -> heard.complete(h.text()));
        Journal journal;
        Board board;
        try {
            wiring.config(host);
            wiring.run(host);
            host.start();
            journal = wiring.journal();
            assertEquals(new Shelf(List.of("left", "right")), wiring.shelf());
            assertEquals(new Banner("HI"), wiring.banner());

            host.senders().to(Put.TOPIC).send(new Put("k1", "first line"));
            host.senders().to(Shout.TOPIC).send(new Shout("hey"));
            assertTrue(counted.await(5, TimeUnit.SECONDS), "the counter heard what the store stored");
            assertTrue(shouted.await(5, TimeUnit.SECONDS), "the job answered");
            board = wiring.board();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (board.marks().isEmpty() && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
        } finally {
            host.close();
        }
        assertEquals("HEY!", heard.get(5, TimeUnit.SECONDS), "the counter said the shout it heard");
        // The binding chain: the counter's Total, the gauge's derived Level, the board's derived Mark, shown on the
        // board daemon's own thread, and not for the initial value (bindings plan BQ9).
        assertEquals(List.of("[1 line] on vexel-daemon-board"), board.marks());
        List<String> lines = journal.lines();
        assertEquals("announce hi", lines.get(0));
        assertEquals("open on vexel-daemon-store", lines.get(1));
        assertEquals(List.of("first line", "flush"), lines.subList(2, lines.size()).stream()
                .filter(l -> !l.startsWith("ledger")).toList());
        assertTrue(lines.contains("ledger first line"), "the destination wrote what was stored: " + lines);
        assertTrue(lines.indexOf("ledger closed") > lines.indexOf("ledger first line"), lines.toString());
        assertTrue(journal.closed(), "the disposer closed the journal");
    }
}

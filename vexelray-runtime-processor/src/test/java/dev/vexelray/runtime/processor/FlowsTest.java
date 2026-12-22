package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code @Flows} (flows plan F2): a flow read from its method's source, never run, and written into the wiring as a
 * coordinator, a topic per step that runs away from it, and that step's mailbox beside its owner or job. What the
 * reader cannot read is refused at the method, naming what it met.
 */
final class FlowsTest {

    @TempDir
    Path out;

    static final String IMPORTS = "package app;\nimport dev.vexelray.runtime.api.*;\nimport sibarum.atchung.*;\n"
            + "import java.time.Duration;\n";

    static final String ENTRY = IMPORTS + "@VexelRuntime(name = \"app\")\npublic final class App {}\n";

    static final String PRESS = IMPORTS + "public record Press(String text) {\n"
            + "    public static final Topic<Press> TOPIC = Topic.edge(Press.class);\n}\n";
    static final String SAVE = IMPORTS + "public record Save(String text) {\n"
            + "    public static final Topic<Save> TOPIC = Topic.edge(Save.class);\n}\n";
    static final String SAVED = IMPORTS + "public record Saved(int bytes) {\n"
            + "    public static final Topic<Saved> TOPIC = Topic.edge(Saved.class);\n}\n";
    static final String COUNT = IMPORTS + "@Bindable\npublic record Count(int n) {\n"
            + "    public static final Topic<Count> TOPIC = Topic.state(Count.class);\n"
            + "    public static final Count INITIAL = new Count(0);\n}\n";

    /** Presses: what starts the flow. */
    static final String BUTTON = IMPORTS + "@Component\npublic final class Button {\n"
            + "    private final Sender<Press> press;\n"
            + "    public Button(Sender<Press> press) { this.press = press; }\n}\n";
    /** Owns the count the flow writes. */
    static final String TALLY = IMPORTS + "@Component\npublic final class Tally {\n"
            + "    private final Owned<Count> count;\n"
            + "    public Tally(Owned<Count> count) { this.count = count; }\n}\n";
    static final String WRITER = IMPORTS + "@Job\npublic final class Writer {\n    public Writer() {}\n"
            + "    public Saved run(Save s) { return new Saved(s.text().length()); }\n}\n";

    Compiled compile(String... classes) {
        return Compilation.of(classes).processors(new RuntimeProcessor()).in(out).run();
    }

    static String flows(String body) {
        return IMPORTS + "@Flows\npublic final class Saving {\n"
                + "    static Flow save() {\n        " + body + "\n    }\n"
                + "    static Save ask(Press p) { return new Save(p.text()); }\n"
                + "    static Count count(Count c, Saved s) { return new Count(c.n() + s.bytes()); }\n"
                + "    static String wrong(Count c, Saved s) { return \"\"; }\n"
                + "    static Save twice(Press p) { return null; }\n"
                + "    static Save twice(Press p, int n) { return null; }\n"
                + "}\n";
    }

    static final String SAVE_FLOW = "return Flow.on(Press.class)\n"
            + "            .then(Press.class, Flow.decide(Saving::ask))\n"
            + "            .then(Save.class, Flow.work(Writer.class)).within(Duration.ofSeconds(2))\n"
            + "            .then(Saved.class, Flow.mutate(Count.class, Saving::count))\n"
            + "            .retrigger(Retrigger.RESTART);";

    @Test
    void aFlowIsWrittenAsACoordinatorWithAMailboxBesideEachStepThatRunsAway() {
        Compiled c = compile(ENTRY, PRESS, SAVE, SAVED, COUNT, BUTTON, TALLY, WRITER, flows(SAVE_FLOW));
        assertTrue(c.ok(), c.toString());
        String wiring = c.generated("app/AppWiring.java");
        assertTrue(wiring.contains("FLOW_0 = dev.vexelray.runtime.flow.Flow.asked(\"app.Saving.save\", \"writer\")"),
                wiring);
        assertTrue(wiring.contains("FLOW_1 = dev.vexelray.runtime.flow.Flow.asked(\"app.Saving.save\", \"count\")"),
                wiring);
        assertTrue(wiring.contains("dev.vexelray.runtime.core.Jobs.effect(host, \"app.Writer\", FLOW_0,"), wiring);
        assertTrue(wiring.contains("dev.vexelray.runtime.core.Inboxes.step(host, \"app.Tally\", \"<default>\","
                + " \"app.Tally#app.Saving.save.count\", FLOW_1, asked -> { tallyCount.update(s -> app.Saving.count(s,"
                + " (app.Saved) asked.request()));"), wiring);
        assertTrue(wiring.contains("dev.vexelray.runtime.flow.Flow.on(\"app.Saving.save\", app.Press.TOPIC)"), wiring);
        assertTrue(wiring.contains(".then(app.Press.class, dev.vexelray.runtime.flow.Flow.decide(\"ask\", app.Saving::ask))"),
                wiring);
        assertTrue(wiring.contains(".within(java.time.Duration.ofMillis(2000L))"), wiring);
        assertTrue(wiring.contains(".retrigger(dev.vexelray.runtime.api.Retrigger.RESTART)"), wiring);
        assertTrue(wiring.contains(".build(dev.vexelray.runtime.core.Inboxes.coordinator(host, \"app.Saving\","), wiring);
        assertTrue(wiring.contains("dev.vexelray.runtime.core.Jobs.reply(host, \"app.Writer\", app.Save.TOPIC,"),
                "the flow starts on a press, so whoever sends a Save is still answered by the job itself: " + wiring);
    }

    /** Sends the job's request itself: a view asking a job, as the text editor's do. */
    static final String SAVER = IMPORTS + "@Component\npublic final class Saver {\n"
            + "    private final Sender<Save> save;\n"
            + "    public Saver(Sender<Save> save) { this.save = save; }\n}\n";

    /**
     * A flow that starts on a job's request and works that job (flows plan F5): the flow hands the job each request,
     * so the job hears no topic of its own, or it would run each twice and answer on a topic nobody hears.
     */
    @Test
    void aJobWhoseRequestStartsAFlowThatWorksItIsWorkedOnlyByTheFlow() {
        Compiled c = compile(ENTRY, PRESS, SAVE, SAVED, COUNT, SAVER, TALLY, WRITER, flows("return Flow.on(Save.class)\n"
                + "            .then(Save.class, Flow.work(Writer.class)).forever()\n"
                + "            .then(Saved.class, Flow.mutate(Count.class, Saving::count))\n"
                + "            .retrigger(Retrigger.MANY);"));
        assertTrue(c.ok(), c.toString());
        String wiring = c.generated("app/AppWiring.java");
        assertTrue(wiring.contains("dev.vexelray.runtime.core.Jobs.effect(host, \"app.Writer\", FLOW_0,"), wiring);
        assertTrue(wiring.contains("dev.vexelray.runtime.flow.Flow.on(\"app.Saving.save\", app.Save.TOPIC)"), wiring);
        assertFalse(wiring.contains("Jobs.reply(host, \"app.Writer\""), wiring);
    }

    @Test
    void aStepHandedALambdaIsRefusedAtItsFlow() {
        compile(ENTRY, PRESS, SAVE, SAVED, COUNT, BUTTON, TALLY, WRITER,
                flows("return Flow.on(Press.class).then(Press.class, Flow.decide(p -> new Save(\"x\")));"))
                .errorAt("Flow 'app.Saving.save': decide(...) is handed a lambda: write the step as a static method and"
                        + " name it, Type::method", "static Flow save()");
    }

    @Test
    void aMutationThatDoesNotGiveTheStateIsRefused() {
        compile(ENTRY, PRESS, SAVE, SAVED, COUNT, BUTTON, TALLY, WRITER,
                flows("return Flow.on(Press.class).then(Saved.class, Flow.mutate(Count.class, Saving::wrong));"))
                .errorAt("mutate(Count.class, ...) runs wrong, which gives java.lang.String: a mutation gives the"
                        + " state after", "static Flow save()");
    }

    @Test
    void anOverloadedStepIsRefused() {
        compile(ENTRY, PRESS, SAVE, SAVED, COUNT, BUTTON, TALLY, WRITER,
                flows("return Flow.on(Press.class).then(Press.class, Flow.decide(Saving::twice));"))
                .errorAt("Saving::twice names 2 methods: a step names one", "static Flow save()");
    }

    @Test
    void aFlowThatIsNotOneReturnOfTheBuilderIsRefused() {
        compile(ENTRY, PRESS, SAVE, SAVED, COUNT, BUTTON, TALLY, WRITER,
                flows("Flow f = Flow.on(Press.class);\n        return f;"))
                .errorAt("Flow 'app.Saving.save'", "static Flow save()");
    }

    @Test
    void aFlowsClassWithNoFlowIsRefused() {
        compile(ENTRY, IMPORTS + "@Flows\npublic final class Empty {\n    private Empty() {}\n}\n")
                .errorAt("@Flows Empty declares no flow: a flow is a static method returning Flow",
                        "public final class Empty");
    }
}

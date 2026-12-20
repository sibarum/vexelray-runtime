package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A flow's steps on a component's ledger (flows plan F6): {@code Flow.step(S.class, X::m)} runs a ledger's step,
 * {@code (state, in, out) -> state}, on the ledger of {@code S}. The component that takes a {@code Ledger.Builder<S>}
 * owns that ledger: the wiring makes the builder from {@code S.INITIAL}, declares the flows' steps on it, and hands it
 * over, and the component declares its own and builds it. Each case is compiled whole, the generated wiring included,
 * so the handles' types are javac's to check.
 */
final class LedgerFlowsTest {

    @TempDir
    Path out;

    static final String IMPORTS = FlowsTest.IMPORTS;
    static final String ENTRY = FlowsTest.ENTRY;

    static final String CLOSE = IMPORTS + "public record Close(int tabs) {\n"
            + "    public static final Topic<Close> TOPIC = Topic.edge(Close.class);\n}\n";
    static final String DOC = IMPORTS + "public record Doc(int open) {\n"
            + "    public static final Doc INITIAL = new Doc(3);\n}\n";
    /** Sends what starts the flow. */
    static final String TABS = IMPORTS + "@Component\npublic final class Tabs {\n"
            + "    private final Sender<Close> close;\n"
            + "    public Tabs(Sender<Close> close) { this.close = close; }\n}\n";

    /** Owns the ledger of Doc: declares a step of its own on the builder it is handed, and builds it. */
    static String keeper(String extra) {
        return IMPORTS + "@Component\npublic final class Keeper {\n"
                + "    public record Unsaved() {}\n"
                + "    public interface Stop {}\n"
                + "    public record Cancelled() implements Stop {}\n"
                + "    public record Failed() implements Stop {}\n"
                + "    private final Ledger<Doc> ledger;\n"
                + "    public Keeper(Inbox inbox, Ledger.Builder<Doc> b) {\n"
                + "        b.step(\"own\", Keeper::own);\n"
                + "        ledger = b.build(inbox, \"keeper\", 16);\n    }\n"
                + "    static Doc own(Doc d, Object o, Out out) { return d; }\n"
                + "    public static Doc asked(Doc d, Close c, Out out) {\n"
                + "        out.result(new Unsaved());\n        return d;\n    }\n"
                + "    public static Doc ask(Doc d, Unsaved u, Out out) {\n"
                + "        out.result(new Cancelled());\n        return d;\n    }\n"
                + "    public static Doc stop(Doc d, Stop s, Out out) { return d; }\n"
                + extra
                + "}\n";
    }

    static String flows(String body) {
        return IMPORTS + "@Flows\npublic final class Closing {\n"
                + "    static Flow close() {\n        " + body + "\n    }\n}\n";
    }

    static final String CLOSE_FLOW = "return Flow.on(Close.class)\n"
            + "            .then(Close.class, Flow.step(Doc.class, Keeper::asked))\n"
            + "            .then(Keeper.Unsaved.class, Flow.step(Doc.class, Keeper::ask))\n"
            + "            .then(Keeper.Cancelled.class, Flow.step(Doc.class, Keeper::stop))\n"
            + "            .or(Keeper.Failed.class, Flow.step(Doc.class, Keeper::stop))\n"
            + "            .retrigger(Retrigger.IGNORE);";

    Compiled compile(String... classes) {
        return Compilation.of(classes).processors(new RuntimeProcessor()).in(out).run();
    }

    @Test
    void aLedgerStepIsDeclaredOnTheBuilderTheWiringHandsItsOwnerAndRunOnTheLedgerItBuilt() {
        Compiled c = compile(ENTRY, CLOSE, DOC, TABS, keeper(""), flows(CLOSE_FLOW));
        assertTrue(c.ok(), c.toString());
        String wiring = c.generated("app/AppWiring.java");
        assertTrue(wiring.contains("private sibarum.atchung.Ledger.Builder<app.Doc> FLOW_LEDGER_0;"), wiring);
        assertTrue(wiring.contains("private sibarum.atchung.Step<app.Doc, app.Close> FLOW_STEP_0;"), wiring);
        assertTrue(wiring.contains("FLOW_LEDGER_0 = sibarum.atchung.Ledger.of(app.Doc.INITIAL);"), wiring);
        assertTrue(wiring.contains("FLOW_STEP_0 = FLOW_LEDGER_0.step(\"app.Closing.close.asked\", app.Keeper::asked);"),
                wiring);
        assertTrue(wiring.contains("keeper = new app.Keeper(") && wiring.contains(", FLOW_LEDGER_0);"), wiring);
        assertTrue(wiring.indexOf("FLOW_STEP_0 = ") < wiring.indexOf("keeper = new app.Keeper("),
                "declared before the owner builds the ledger: " + wiring);
        assertTrue(wiring.contains(".then(app.Close.class, dev.vexelray.runtime.flow.Flow.mutate(FLOW_LEDGER_0.built(),"
                + " FLOW_STEP_0))"), wiring);
        // One step of the ledger taking two outcomes: declared twice, each typed by what it takes there.
        assertTrue(wiring.contains("FLOW_STEP_3 = FLOW_LEDGER_0.step(\"app.Closing.close.stop#2\", app.Keeper::stop);"),
                wiring);
        assertTrue(wiring.contains("private sibarum.atchung.Step<app.Doc, app.Keeper.Failed> FLOW_STEP_3;"), wiring);
        assertTrue(!wiring.contains("Flow.asked(\"app.Closing.close\""), "a ledger's step is no ask: " + wiring);
    }

    @Test
    void aLedgerStepWithNoOwnerIsRefused() {
        // Keeper builds a ledger of Doc of its own: the wiring has none to declare the flow's step on.
        compile(ENTRY, CLOSE, DOC, TABS, keeper("").replace("Inbox inbox, Ledger.Builder<Doc> b) {\n",
                        "Inbox inbox) {\n        Ledger.Builder<Doc> b = Ledger.of(Doc.INITIAL);\n"),
                flows("return Flow.on(Close.class).then(Close.class, Flow.step(Doc.class, Keeper::asked))"
                        + ".retrigger(Retrigger.IGNORE);"))
                .errorAt("no component in this runtime takes a Ledger.Builder<Doc>", "static Flow close()");
    }

    @Test
    void aLedgerWhoseStateHasNoInitialIsRefused() {
        compile(ENTRY, CLOSE, DOC.replace("    public static final Doc INITIAL = new Doc(3);\n", ""), TABS,
                keeper(""), flows(CLOSE_FLOW))
                .errorAt("the ledger of Doc is made by the wiring, which starts it at Doc.INITIAL, and it has none",
                        "Ledger.Builder<Doc> b");
    }

    @Test
    void aStepThatTakesNoOutIsRefused() {
        compile(ENTRY, CLOSE, DOC, TABS, keeper("    public static Doc plain(Doc d, Close c, String out) { return d; }\n"),
                flows("return Flow.on(Close.class).then(Close.class, Flow.step(Doc.class, Keeper::plain))"
                        + ".retrigger(Retrigger.IGNORE);"))
                .errorAt("whose third parameter is java.lang.String: a ledger's step takes atchung's"
                        + " sibarum.atchung.Out", "static Flow close()");
    }

    @Test
    void aBuilderWithNoInboxToBuildItOnIsRefused() {
        compile(ENTRY, CLOSE, DOC, TABS, keeper("").replace("Inbox inbox, ", "")
                        .replace("ledger = b.build(inbox, \"keeper\", 16);", "ledger = null;"),
                flows(CLOSE_FLOW))
                .errorAt("Keeper takes a ledger's builder and no Inbox to build it on", "Ledger.Builder<Doc> b");
    }
}

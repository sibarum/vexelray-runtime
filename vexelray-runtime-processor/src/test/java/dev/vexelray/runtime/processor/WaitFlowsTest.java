package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import dev.vexelray.runtime.testing.KioskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A flow's waits, and a flow keyed by the addresses of a family (vexelray-framework's
 * {@code docs/plans/flows-first.md}, P1), on the made-up {@link KioskProfile}, whose {@code Tap} names the key tapped.
 * Each case is compiled whole, the generated wiring included.
 */
final class WaitFlowsTest {

    @TempDir
    Path out;

    static final String IMPORTS = ViewFlowsTest.IMPORTS + "import java.time.Duration;\n";

    static final String OUTCOMES = IMPORTS + "public final class Outcomes {\n"
            + "    public record Confirmed(Tap by) {}\n"
            + "    public record Declined(Tap by) {}\n"
            + "    public record Both(Tap first, Tap second) {}\n"
            + "    private Outcomes() {}\n}\n";

    Compiled compile(String... classes) {
        return Compilation.of(KioskProfile.with(classes)).processors(new RuntimeProcessor(new KioskProfile()))
                .in(out).run();
    }

    static String flows(String body) {
        return IMPORTS + "import app.Outcomes.*;\n@Flows\npublic final class Asking {\n"
                + "    static Flow ask() {\n        " + body + "\n    }\n"
                + "    static void light(Lamp lamp, Object o) { lamp.lit = true; }\n"
                + "    static void dim(Lamp lamp, Declined d) { lamp.lit = false; }\n"
                + "    static void glow(Lamp lamp, Object o) { lamp.lit = true; }\n"
                + "}\n";
    }

    String wiring(String body) {
        Compiled c = compile(ViewFlowsTest.ENTRY, ViewFlowsTest.NOTE, ViewFlowsTest.LAMP, ViewFlowsTest.RECIPES,
                ViewFlowsTest.BOARD, OUTCOMES, flows(body));
        assertTrue(c.ok(), c.toString());
        return c.generated("app/LobbyWiring.java");
    }

    @Test
    void aConfirmOrCancelIsAnAnyOverTwoAddressesEachArrivingAsItsRecord() {
        String w = wiring("return Flow.on(Tap.class, \"lobby.delete\")\n"
                + "            .any(Flow.heard(Tap.class, \"lobby.ok\", Confirmed::new),\n"
                + "                 Flow.heard(Tap.class, \"lobby.cancel\", Declined::new))\n"
                + "            .within(Duration.ofMinutes(5))\n"
                + "            .then(Confirmed.class, Flow.tell(Lamp.class, Asking::light))\n"
                + "            .or(Declined.class, Flow.tell(Lamp.class, Asking::dim))\n"
                + "            .retrigger(Retrigger.IGNORE);");
        assertTrue(w.contains(".any(sibarum.atchung.Branch.of(example.kiosk.Tap.TOPIC, (in, m) ->"
                + " java.util.Objects.equals(m.address(), \"lobby.ok\"), app.Outcomes.Confirmed::new),"
                + " sibarum.atchung.Branch.of(example.kiosk.Tap.TOPIC, (in, m) ->"
                + " java.util.Objects.equals(m.address(), \"lobby.cancel\"), app.Outcomes.Declined::new))\n"
                + "                .within(java.time.Duration.ofMillis(300000L))\n"
                + "                .then(app.Outcomes.Confirmed.class,"), w);
    }

    @Test
    void anAllJoinsItsArrivalsAndANoneIsClosedByAMessage() {
        String w = wiring("return Flow.on(Tap.class, \"lobby.go\")\n"
                + "            .all(Flow.heard(Tap.class, \"lobby.a\"), Flow.heard(Tap.class, \"lobby.b\"),"
                + " Both::new)\n"
                + "            .forever()\n"
                + "            .none(Flow.heard(Note.class)).before(Tap.class).within(Duration.ofSeconds(30))\n"
                + "            .then(Tap.class, Flow.tell(Lamp.class, Asking::light))\n"
                + "            .retrigger(Retrigger.IGNORE);");
        assertTrue(w.contains(", app.Outcomes.Both::new)\n                .forever()\n"
                + "                .none(sibarum.atchung.Branch.of(app.Note.TOPIC)).before(example.kiosk.Tap.TOPIC)\n"
                + "                .within(java.time.Duration.ofMillis(30000L))"),
                w);
    }

    @Test
    void aFamilyKeyedByAddressStartsOnEveryAddressUnderItsStemAndKeysEachRunByIt() {
        String w = wiring("return Flow.on(Tap.class, \"lobby.row.*\")\n"
                + "            .keyedByAddress()\n"
                + "            .then(Tap.class, Flow.tell(Lamp.class, Asking::light))\n"
                + "            .retrigger(Retrigger.IGNORE);");
        assertTrue(w.contains(".where(t -> String.valueOf(t.address()).startsWith(\"lobby.row.\"))\n"
                + "                .keyed(t -> t.address())"), w);
    }

    @Test
    void aWaitWithNoBoundInARunWithNoneIsRefused() {
        compile(ViewFlowsTest.ENTRY, ViewFlowsTest.NOTE, ViewFlowsTest.LAMP, ViewFlowsTest.RECIPES,
                ViewFlowsTest.BOARD, OUTCOMES,
                flows("return Flow.on(Tap.class).any(Flow.heard(Note.class))"
                        + ".then(Note.class, Flow.tell(Lamp.class, Asking::light)).retrigger(Retrigger.IGNORE);"))
                .errorAt("is a wait with no bound, in a flow with none on its run", "");
    }

    @Test
    void aFlowKeyedOnOneAddressIsRefused() {
        compile(ViewFlowsTest.ENTRY, ViewFlowsTest.NOTE, ViewFlowsTest.LAMP, ViewFlowsTest.RECIPES,
                ViewFlowsTest.BOARD, OUTCOMES,
                flows("return Flow.on(Tap.class, \"lobby.row\").keyedByAddress()"
                        + ".then(Tap.class, Flow.tell(Lamp.class, Asking::light)).retrigger(Retrigger.IGNORE);"))
                .errorAt("starts on one address, 'lobby.row', so it has one key", "");
    }

    @Test
    void aKeyedManyFlowIsRefused() {
        compile(ViewFlowsTest.ENTRY, ViewFlowsTest.NOTE, ViewFlowsTest.LAMP, ViewFlowsTest.RECIPES,
                ViewFlowsTest.BOARD, OUTCOMES,
                flows("return Flow.on(Tap.class, \"lobby.row.*\").keyedByAddress()"
                        + ".then(Tap.class, Flow.tell(Lamp.class, Asking::light)).retrigger(Retrigger.MANY);"))
                .errorAt("is keyed by its address and MANY", "");
    }

    @Test
    void aBranchOnAPayloadWithNoAddressCannotNameOne() {
        compile(ViewFlowsTest.ENTRY, ViewFlowsTest.NOTE, ViewFlowsTest.LAMP, ViewFlowsTest.RECIPES,
                ViewFlowsTest.BOARD, OUTCOMES,
                flows("return Flow.on(Tap.class).any(Flow.heard(Note.class, \"x\")).forever()"
                        + ".then(Note.class, Flow.tell(Lamp.class, Asking::light)).retrigger(Retrigger.IGNORE);"))
                .errorAt("Note carries no address this profile names", "static Flow ask()");
    }

    @Test
    void anAllWhoseRecordTakesTheWrongNumberIsRefused() {
        compile(ViewFlowsTest.ENTRY, ViewFlowsTest.NOTE, ViewFlowsTest.LAMP, ViewFlowsTest.RECIPES,
                ViewFlowsTest.BOARD, OUTCOMES,
                flows("return Flow.on(Tap.class).all(Flow.heard(Note.class), Flow.heard(Tap.class, \"lobby.a\"),"
                        + " Confirmed::new).forever()"
                        + ".then(Confirmed.class, Flow.tell(Lamp.class, Asking::light)).retrigger(Retrigger.IGNORE);"))
                .errorAt("has no constructor of 2 parameters, and all(...) hands it 2", "static Flow ask()");
    }

    // ------------------------------------------------------------------------------- during (flows-first P3)

    Compiled compileFlows(String flows) {
        return compile(ViewFlowsTest.ENTRY, ViewFlowsTest.NOTE, ViewFlowsTest.LAMP, ViewFlowsTest.RECIPES,
                ViewFlowsTest.BOARD, OUTCOMES, flows);
    }

    @Test
    void aDuringTellsEachItemOfItsStreamAtItsTriggersAddressUntilItsEnd() {
        String w = wiring("return Flow.on(Tap.class, \"lobby.row.*\")\n"
                + "            .keyedByAddress()\n"
                + "            .during(Flow.heardAtTrigger(Tap.class), Flow.tell(Lamp.class, Asking::light))\n"
                + "            .until(Flow.heard(Note.class))\n"
                + "            .within(Duration.ofMinutes(1))\n"
                + "            .then(Note.class, Flow.tell(Lamp.class, Asking::glow))\n"
                + "            .retrigger(Retrigger.IGNORE);");
        assertTrue(w.contains(".during(sibarum.atchung.Branch.ofRun(example.kiosk.Tap.TOPIC, (first, m) ->"
                + " java.util.Objects.equals(m.address(), ((example.kiosk.Tap) first).address())),"
                + " dev.vexelray.runtime.flow.Flow.tell("), w);
        assertTrue(w.contains(".until(sibarum.atchung.Branch.of(app.Note.TOPIC))\n"
                + "                .within(java.time.Duration.ofMillis(60000L))\n"
                + "                .then(app.Note.class,"), w);
        // Every place a view's, so the coordinator is the view's own queue: a move is told in its own frame.
        assertTrue(w.contains(".build(example.kiosk.Screens.coordinator(host), host.bus());"), w);
    }

    @Test
    void aDuringWhoseStepDecidesIsRefused() {
        compileFlows(flows("return Flow.on(Tap.class, \"lobby.go\")"
                + ".during(Flow.heardAtTrigger(Tap.class), Flow.decide(Asking::pick)).until(Flow.heard(Note.class))"
                + ".forever().retrigger(Retrigger.IGNORE);")
                .replace("    static void dim", "    static Object pick(Tap t) { return t; }\n    static void dim"))
                .errorAt("for each item, which is a decision. A during's step is told on a view", "");
    }

    @Test
    void aDuringWithNoUntilIsRefused() {
        compileFlows(flows("return Flow.on(Tap.class, \"lobby.go\")"
                + ".during(Flow.heard(Tap.class), Flow.tell(Lamp.class, Asking::light))"
                + ".forever().retrigger(Retrigger.IGNORE);"))
                .errorAt("names nothing that ends it, so only its bound would", "");
    }

    @Test
    void aBranchAtTheTriggersAddressInAFlowThatStartsOnNoneIsRefused() {
        compileFlows(flows("return Flow.on(Tap.class)"
                + ".during(Flow.heardAtTrigger(Tap.class), Flow.tell(Lamp.class, Asking::light))"
                + ".until(Flow.heard(Note.class)).forever().retrigger(Retrigger.IGNORE);"))
                .errorAt("at its trigger's address, and", "");
    }

    /** A state, as the GUI's slider publishes the value as it moves: the last in a frame. */
    static final String LEVEL = IMPORTS + "public record Level(double value) {\n"
            + "    public static final Topic<Level> TOPIC = Topic.state(Level.class);\n}\n";

    @Test
    void aFlowMayStartOnAStateToFollowItAsAStreamOrUnderRestart() {
        Compiled follows = compile(ViewFlowsTest.ENTRY, ViewFlowsTest.NOTE, ViewFlowsTest.LAMP, ViewFlowsTest.RECIPES,
                ViewFlowsTest.BOARD, OUTCOMES, LEVEL,
                flows("return Flow.on(Level.class)"
                        + ".during(Flow.heard(Level.class), Flow.tell(Lamp.class, Asking::light))"
                        + ".until(Flow.heard(Note.class)).within(Duration.ofMinutes(1)).retrigger(Retrigger.IGNORE);"));
        assertTrue(follows.ok(), follows.toString());
        compile(ViewFlowsTest.ENTRY, ViewFlowsTest.NOTE, ViewFlowsTest.LAMP, ViewFlowsTest.RECIPES,
                ViewFlowsTest.BOARD, OUTCOMES, LEVEL,
                flows("return Flow.on(Level.class).then(Level.class, Flow.tell(Lamp.class, Asking::light))"
                        + ".retrigger(Retrigger.IGNORE);"))
                .errorAt("starts on Level, a state, and says IGNORE. A state is folded to its latest", "");
        Compiled latest = compile(ViewFlowsTest.ENTRY, ViewFlowsTest.NOTE, ViewFlowsTest.LAMP, ViewFlowsTest.RECIPES,
                ViewFlowsTest.BOARD, OUTCOMES, LEVEL,
                flows("return Flow.on(Level.class).then(Level.class, Flow.tell(Lamp.class, Asking::light))"
                        + ".retrigger(Retrigger.RESTART);"));
        assertTrue(latest.ok(), latest.toString());
    }
}

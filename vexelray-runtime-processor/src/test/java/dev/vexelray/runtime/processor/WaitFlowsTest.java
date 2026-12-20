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
}

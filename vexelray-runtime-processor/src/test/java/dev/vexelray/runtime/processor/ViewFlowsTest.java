package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import dev.vexelray.runtime.testing.KioskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A flow's step told on a view, and a flow started by one address (flows plan F3). The made-up {@link KioskProfile}
 * is the profile: it drives views through its {@code Screens} drainer, and its {@code Tap} names the key tapped. Each
 * case is compiled whole, the generated wiring included.
 */
final class ViewFlowsTest {

    @TempDir
    Path out;

    static final String IMPORTS = "package app;\nimport dev.vexelray.runtime.api.*;\nimport sibarum.atchung.*;\n"
            + "import example.kiosk.Tap;\n";

    static final String ENTRY = IMPORTS + "@example.kiosk.Kiosk(name = \"lobby\")\npublic final class Lobby {}\n";

    static final String NOTE = IMPORTS + "public record Note(String text) {\n"
            + "    public static final Topic<Note> TOPIC = Topic.edge(Note.class);\n}\n";
    /** A view-side value a recipe builds, and the view takes. */
    static final String LAMP = IMPORTS + "public final class Lamp {\n    public boolean lit;\n}\n";
    static final String RECIPES = IMPORTS + "@Configuration\npublic final class Recipes {\n"
            + "    @Provides public Lamp lamp() { return new Lamp(); }\n}\n";
    static final String BOARD = IMPORTS + "@View\npublic final class Board {\n"
            + "    public Board(example.kiosk.Screen screen, Lamp lamp) {}\n"
            + "    @Subscribe public void shown(Note note) {}\n}\n";
    static final String KEYS = IMPORTS + "public final class Keys {\n"
            + "    public static final String LIFT = \"lobby.lift\";\n    private Keys() {}\n}\n";

    Compiled compile(String... classes) {
        return Compilation.of(KioskProfile.with(classes)).processors(new RuntimeProcessor(new KioskProfile()))
                .in(out).run();
    }

    static String flows(String body) {
        return IMPORTS + "@Flows\npublic final class Lifting {\n"
                + "    static Flow lift() {\n        " + body + "\n    }\n"
                + "    static void light(Lamp lamp, Tap tap) { lamp.lit = true; }\n"
                + "    static void flash(Board board, Tap tap) {}\n"
                + "    static String answer(Lamp lamp, Tap tap) { return \"\"; }\n"
                + "    static void shine(Lamp lamp, String said) {}\n"
                + "}\n";
    }

    @Test
    void aStepToldOnAViewsValueIsGivenItsMailThroughTheDrainerAndOnlyItsAddressStartsARun() {
        Compiled c = compile(ENTRY, NOTE, LAMP, RECIPES, BOARD, KEYS,
                flows("return Flow.on(Tap.class, Keys.LIFT)\n"
                        + "            .then(Tap.class, Flow.tell(Lamp.class, Lifting::light))\n"
                        + "            .retrigger(Retrigger.MANY);"));
        assertTrue(c.ok(), c.toString());
        String wiring = c.generated("app/LobbyWiring.java");
        assertTrue(wiring.contains("FLOW_0 = dev.vexelray.runtime.flow.Flow.asked(\"app.Lifting.lift\", \"light\")"),
                wiring);
        assertTrue(wiring.contains("example.kiosk.Screens.mailbox(host, \"app.Board#app.Lifting.lift.light\", FLOW_0,"
                + " asked -> app.Lifting.light(lamp, (example.kiosk.Tap) asked.request()), 64);"), wiring);
        assertTrue(wiring.contains("dev.vexelray.runtime.flow.Flow.on(\"app.Lifting.lift\", example.kiosk.Tap.TOPIC)\n"
                + "                .where(t -> java.util.Objects.equals(t.address(), \"lobby.lift\"))\n"
                + "                .then(example.kiosk.Tap.class, dev.vexelray.runtime.flow.Flow.tell(FLOW_0))"),
                wiring);
    }

    @Test
    void aStepMayBeToldOnTheViewItself() {
        Compiled c = compile(ENTRY, NOTE, LAMP, RECIPES, BOARD,
                flows("return Flow.on(Tap.class, \"lobby.lift\").then(Tap.class, Flow.tell(Board.class,"
                        + " Lifting::flash)).retrigger(Retrigger.IGNORE);"));
        assertTrue(c.ok(), c.toString());
        assertTrue(c.generated("app/LobbyWiring.java").contains("asked -> app.Lifting.flash(board,"), c.toString());
    }

    @Test
    void aToldStepThatGivesSomethingIsRefused() {
        compile(ENTRY, NOTE, LAMP, RECIPES, BOARD,
                flows("return Flow.on(Tap.class).then(Tap.class, Flow.tell(Lamp.class, Lifting::answer))"
                        + ".retrigger(Retrigger.MANY);"))
                .errorAt("Lifting::answer gives java.lang.String: a told step gives nothing", "static Flow lift()");
    }

    /**
     * flows-first FFQ5: a step read on a view answers in its tick, through the drainer, with what it gives, and the run
     * goes on with that; read and told, every place is a view, so the coordinator is the view's own queue.
     */
    @Test
    void aStepReadOnAViewAnswersThroughTheDrainerAndTheRunGoesOnWithWhatItGave() {
        Compiled c = compile(ENTRY, NOTE, LAMP, RECIPES, BOARD, KEYS,
                flows("return Flow.on(Tap.class, Keys.LIFT)\n"
                        + "            .then(Tap.class, Flow.read(Lamp.class, Lifting::answer))\n"
                        + "            .then(String.class, Flow.tell(Lamp.class, Lifting::shine))\n"
                        + "            .retrigger(Retrigger.MANY);"));
        assertTrue(c.ok(), c.toString());
        String wiring = c.generated("app/LobbyWiring.java");
        assertTrue(wiring.contains("example.kiosk.Screens.mailbox(host, \"app.Board#app.Lifting.lift.answer\", FLOW_0,"
                + " asked -> dev.vexelray.runtime.flow.Flow.answerOrStop(host.bus(), \"app.Lifting.lift\", \"answer\","
                + " asked, app.Lifting.answer(lamp, (example.kiosk.Tap) asked.request())), 64);"), wiring);
        assertTrue(wiring.contains(".then(example.kiosk.Tap.class, dev.vexelray.runtime.flow.Flow.ask(FLOW_0))"), wiring);
        assertTrue(wiring.contains(".build(example.kiosk.Screens.coordinator(host)"), wiring);
    }

    @Test
    void aReadStepThatGivesNothingIsRefused() {
        compile(ENTRY, NOTE, LAMP, RECIPES, BOARD,
                flows("return Flow.on(Tap.class).then(Tap.class, Flow.read(Lamp.class, Lifting::light))"
                        + ".retrigger(Retrigger.MANY);"))
                .errorAt("Lifting::light gives nothing: a step gives the outcome the next link takes",
                        "static Flow lift()");
    }

    @Test
    void aTriggerTheProfileGivesNoAddressCannotNameOne() {
        compile(ENTRY, NOTE, LAMP, RECIPES, BOARD,
                flows("return Flow.on(Note.class, \"x\").then(Note.class, Flow.decide(Lifting::light))"
                        + ".retrigger(Retrigger.MANY);"))
                .errorAt("Note carries no address this profile names: it names [example.kiosk.Addressed]",
                        "static Flow lift()");
    }

    @Test
    void anAddressThatIsNotAConstantIsRefused() {
        compile(ENTRY, NOTE, LAMP, RECIPES, BOARD,
                flows("return Flow.on(Tap.class, String.valueOf(1)).then(Tap.class, Flow.tell(Lamp.class,"
                        + " Lifting::light)).retrigger(Retrigger.MANY);"))
                .errorAt("an address is a string literal or a static final String constant", "static Flow lift()");
    }

    @Test
    void aStepToldOnWhatNoViewTakesIsRefused() {
        compile(ENTRY, NOTE, LAMP, RECIPES, IMPORTS + "@View\npublic final class Board {\n"
                        + "    public Board(example.kiosk.Screen screen) {}\n"
                        + "    @Subscribe public void shown(Note note) {}\n}\n",
                flows("return Flow.on(Tap.class).then(Tap.class, Flow.tell(Lamp.class, Lifting::light))"
                        + ".retrigger(Retrigger.MANY);"))
                .errorAt("is told on Lamp, which is no view, nor a value one takes that this runtime builds", "");
    }
}

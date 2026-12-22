package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import dev.vexelray.runtime.testing.KioskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What writing an application's flows asked for (flows plan §7.11): a method run by two links of one flow, a step that
 * says what it gives, and a flow several things start. Each case is compiled whole, the generated wiring included.
 */
final class FlowWritingTest {

    @TempDir
    Path out;

    // ------------------------------------------------------------------------------------------- one method, twice

    static String saving(String body) {
        return FlowsTest.flows(body).replace("    static String wrong", "    static Press again(Count c) { return"
                + " new Press(\"\"); }\n    static String wrong");
    }

    Compiled saves(String body) {
        return Compilation.of(FlowsTest.ENTRY, FlowsTest.PRESS, FlowsTest.SAVE, FlowsTest.SAVED, FlowsTest.COUNT,
                FlowsTest.BUTTON, FlowsTest.TALLY, FlowsTest.WRITER, saving(body))
                .processors(new RuntimeProcessor()).in(out).run();
    }

    @Test
    void aMethodAndAJobRunByTwoLinksAreTwoStepsEachWithATopicOfItsOwn() {
        Compiled c = saves("return Flow.on(Press.class)\n"
                + "            .then(Press.class, Flow.decide(Saving::ask))\n"
                + "            .then(Save.class, Flow.work(Writer.class))\n"
                + "            .then(Saved.class, Flow.mutate(Count.class, Saving::count))\n"
                + "            .then(Count.class, Flow.decide(Saving::again))\n"
                + "            .then(Press.class, Flow.decide(Saving::ask))\n"
                + "            .then(Save.class, Flow.work(Writer.class))\n"
                + "            .then(Saved.class, Flow.mutate(Count.class, Saving::count))\n"
                + "            .retrigger(Retrigger.MANY);");
        assertTrue(c.ok(), c.toString());
        String wiring = c.generated("app/AppWiring.java");
        for (String step : new String[] {"writer", "count", "writer#2", "count#2"}) {
            assertTrue(wiring.contains("Flow.asked(\"app.Saving.save\", \"" + step + "\")"), step + ": " + wiring);
        }
        assertTrue(wiring.contains("\"app.Tally#app.Saving.save.count#2\""), wiring);
    }

    // ------------------------------------------------------------------------------------------- what a step gives

    static final String GIVES_ASK = "@Gives({Cancelled.class, Failed.class})\n    public static Doc ask(";

    static String keeper(String annotated) {
        return LedgerFlowsTest.keeper("").replace("public static Doc ask(", annotated);
    }

    Compiled closes(String keeper, String flow) {
        return Compilation.of(LedgerFlowsTest.ENTRY, LedgerFlowsTest.CLOSE, LedgerFlowsTest.DOC, LedgerFlowsTest.TABS,
                keeper, LedgerFlowsTest.flows(flow)).processors(new RuntimeProcessor()).in(out).run();
    }

    static String closing(String then) {
        return "return Flow.on(Close.class)\n"
                + "            .then(Close.class, Flow.step(Doc.class, Keeper::asked))\n"
                + "            .then(Keeper.Unsaved.class, Flow.step(Doc.class, Keeper::ask))\n            "
                + then + "\n            .retrigger(Retrigger.IGNORE);";
    }

    static final String STOPPED = ".then(Keeper.Cancelled.class, Flow.step(Doc.class, Keeper::stop))\n"
            + "            .or(Keeper.Failed.class, Flow.step(Doc.class, Keeper::stop))";

    @Test
    void aLedgerStepThatSaysWhatItGivesIsCheckedAgainstTheNextLink() {
        Compiled c = closes(keeper(GIVES_ASK), closing(STOPPED));
        assertTrue(c.ok(), c.toString());
        closes(keeper(GIVES_ASK), closing(".then(Keeper.Unsaved.class, Flow.step(Doc.class, Keeper::stop))"))
                .errorAt("takes Unsaved, and no step before it gives one (they give [Cancelled, Failed]), so it never"
                        + " runs", "static Flow close()");
    }

    @Test
    void aFlowWithALedgerStepMaySayWhatItEndsWith() {
        String stop = keeper(GIVES_ASK).replace("public static Doc stop(", "@Gives({})\n    public static Doc stop(")
                .replace("public static Doc asked(", "@Gives(Unsaved.class)\n    public static Doc asked(");
        Compiled c = closes(stop, closing(STOPPED + "\n            .ends(Keeper.Failed.class)"));
        assertTrue(c.ok(), c.toString());
        closes(stop, closing(".then(Keeper.Cancelled.class, Flow.step(Doc.class, Keeper::stop))"
                + "\n            .ends(Keeper.Unsaved.class)"))
                .errorAt("may give Failed, which is taken by no step of the next link", "static Flow close()");
    }

    @Test
    void aStepsBodyIsHeldToWhatItSaysItGives() {
        closes(keeper("@Gives(Failed.class)\n    public static Doc ask("),
                closing(".then(Keeper.Failed.class, Flow.step(Doc.class, Keeper::stop))"))
                .errorAt("step 'ask' gives Cancelled, and its @Gives does not list it", "out.result(new Cancelled())");
    }

    static String answering(String gives, String returns, String body) {
        return FlowsTest.IMPORTS + "@Flows\npublic final class Saving {\n    static Flow save() {\n"
                + "        return Flow.on(Press.class)\n            .then(Press.class, Flow.decide(Saving::ask))\n"
                + "            .then(Save.class, Flow.decide(Saving::end))\n            .retrigger(Retrigger.MANY);\n"
                + "    }\n    record Bad() {}\n    " + gives + "\n    static " + returns
                + " ask(Press p) {\n        return " + body + ";\n    }\n"
                + "    static Bad end(Save s) { return new Bad(); }\n}\n";
    }

    Compiled answers(String gives, String returns, String body) {
        return Compilation.of(FlowsTest.ENTRY, FlowsTest.PRESS, FlowsTest.SAVE, FlowsTest.BUTTON,
                answering(gives, returns, body)).processors(new RuntimeProcessor()).in(out).run();
    }

    @Test
    void aStepThatReturnsObjectMaySayWhatItGivesAndOneWhoseTypeSaysItMayNot() {
        Compiled c = answers("@Gives(Save.class)", "Object", "p.text().isEmpty() ? null : new Save(\"\")");
        assertTrue(c.ok(), c.toString());
        answers("@Gives(Bad.class)", "Object", "null")
                .errorAt("takes Save, and no step before it gives one (they give [Bad])", "static Flow save()");
        answers("@Gives(Save.class)", "Object", "p.text().isEmpty() ? new Bad() : new Save(\"\")")
                .errorAt("step 'ask' gives Bad, and its @Gives does not list it", "return p.text()");
        answers("@Gives(Save.class)", "Save", "new Save(\"\")")
                .errorAt("@Gives on ask says what its return type, app.Save, already does", "static Flow save()");
    }

    // ------------------------------------------------------------------------------------------- several triggers

    static final String NOTED = ViewFlowsTest.IMPORTS + "@Component\npublic final class Noter {\n"
            + "    public Noter(Sender<Note> notes) {}\n}\n";

    Compiled lifts(String body) {
        String flows = ViewFlowsTest.flows(body).replace("    static void shine", "    static String said(Note n) {"
                + " return n.text(); }\n    static String at(Tap t) { return t.key(); }\n    static void shine");
        return Compilation.of(KioskProfile.with(ViewFlowsTest.ENTRY, ViewFlowsTest.NOTE, ViewFlowsTest.LAMP,
                        ViewFlowsTest.RECIPES, ViewFlowsTest.BOARD, NOTED, flows))
                .processors(new RuntimeProcessor(new KioskProfile())).in(out).run();
    }

    static final String SHARED = "            .then(Tap.class, Flow.decide(Lifting::at))\n"
            + "            .or(Note.class, Flow.decide(Lifting::said))\n"
            + "            .then(String.class, Flow.tell(Lamp.class, Lifting::shine))\n";

    @Test
    void aFlowTwoThingsStartHearsBothAndItsFirstLinkTakesEach() {
        Compiled c = lifts("return Flow.on(Tap.class, \"lobby.lift\").orOn(Note.class)\n" + SHARED
                + "            .retrigger(Retrigger.MANY);");
        assertTrue(c.ok(), c.toString());
        String wiring = c.generated("app/LobbyWiring.java");
        assertTrue(wiring.contains(".where(t -> java.util.Objects.equals(t.address(), \"lobby.lift\"))\n"
                + "                .orOn(app.Note.TOPIC)\n"
                + "                .then(example.kiosk.Tap.class,"), wiring);
    }

    @Test
    void aFlowKeyedByAddressReadsTheAddressOfWhicheverStartedIt() {
        Compiled c = lifts("return Flow.on(Tap.class, \"lobby.row.*\").orOn(Tap.class, \"lobby.key.*\")"
                + ".keyedByAddress()\n"
                + "            .during(Flow.heardAtTrigger(Tap.class), Flow.tell(Lamp.class, Lifting::light))\n"
                + "            .until(Flow.heard(Note.class)).forever()\n"
                + "            .retrigger(Retrigger.IGNORE);");
        assertTrue(c.ok(), c.toString());
        String wiring = c.generated("app/LobbyWiring.java");
        assertTrue(wiring.contains(".orOn(example.kiosk.Tap.TOPIC, t -> String.valueOf(t.address())"
                + ".startsWith(\"lobby.key.\"))\n"
                + "                .keyed(t -> ((example.kiosk.Tap) t).address())"), wiring);
    }

    @Test
    void aTriggerTheFirstLinkDoesNotTakeIsRefused() {
        lifts("return Flow.on(Tap.class).orOn(Note.class)\n"
                + "            .then(Tap.class, Flow.tell(Lamp.class, Lifting::light)).retrigger(Retrigger.MANY);")
                .errorAt("starts on every Note, and its first link does not take one, so such a run would end as it"
                        + " begins: add .or(Note.class, ...)", "static Flow lift()");
    }

    @Test
    void twoTriggersOneMessageWouldMatchAreRefused() {
        lifts("return Flow.on(Tap.class, \"lobby.row.*\").orOn(Tap.class, \"lobby.row.a\")\n"
                + "            .then(Tap.class, Flow.tell(Lamp.class, Lifting::light)).retrigger(Retrigger.MANY);")
                .errorAt("starts on Tap at 'lobby.row.a' and on Tap at 'lobby.row.*', and one message may be both",
                        "static Flow lift()");
    }

    @Test
    void anotherTriggerIsNamedBeforeTheFirstLinkAndEachIsKeyedOrNone() {
        lifts("return Flow.on(Tap.class)\n            .then(Tap.class, Flow.tell(Lamp.class, Lifting::light))"
                + ".orOn(Note.class).retrigger(Retrigger.MANY);")
                .errorAt("orOn(...) names what else starts the flow, right after Flow.on(...)", "static Flow lift()");
        lifts("return Flow.on(Tap.class, \"lobby.row.*\").orOn(Note.class).keyedByAddress()\n" + SHARED
                + "            .retrigger(Retrigger.RESTART);")
                .errorAt("and so does each orOn(...)", "static Flow lift()");
    }

    @Test
    void aWaitAtTheTriggersAddressNeedsEveryTriggerToHaveOne() {
        lifts("return Flow.on(Tap.class, \"lobby.lift\").orOn(Note.class)\n"
                + "            .any(Flow.heardAtTrigger(Tap.class)).forever()\n"
                + "            .then(Tap.class, Flow.tell(Lamp.class, Lifting::light)).retrigger(Retrigger.MANY);")
                .errorAt("starts on every Note, at none", "static Flow lift()");
    }
}

package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a flow names, the generated wiring names from the entry's package. A step or a type it cannot reach there is
 * refused where it is declared, with the fix, rather than by javac in the generated file, or by the JVM when the wiring
 * runs. The entry is in {@code app}, and the flows are in {@code lib}.
 */
final class FlowReachTest {

    @TempDir
    Path out;

    static final String IMPORTS = "package lib;\nimport dev.vexelray.runtime.api.*;\nimport sibarum.atchung.*;\n";
    static final String PRESS = IMPORTS + "public record Press(String text) {\n"
            + "    public static final Topic<Press> TOPIC = Topic.edge(Press.class);\n}\n";
    static final String BUTTON = IMPORTS + "@Component\npublic final class Button {\n"
            + "    private final Sender<Press> press;\n"
            + "    public Button(Sender<Press> press) { this.press = press; }\n}\n";

    static final String FLOW = "return Flow.on(Press.class)\n"
            + "            .then(Press.class, Flow.decide(Steps::ask))\n"
            + "            .then(Asked.class, Flow.decide(Steps::done))\n"
            + "            .retrigger(Retrigger.IGNORE);";

    static final String STEPS = IMPORTS + "@Flows\npublic final class Steps {\n"
            + "    public interface Any {}\n"
            + "    public record Asked(String text) implements Any {}\n"
            + "    public record Done() {}\n"
            + "    static Flow save() {\n        " + FLOW + "\n    }\n"
            + "    public static Asked ask(Press p) { return new Asked(p.text()); }\n"
            + "    public static Done done(Any a) { return new Done(); }\n"
            + "}\n";

    Compiled compile(String steps) {
        return Compilation.of(FlowsTest.ENTRY, PRESS, BUTTON, steps).processors(new RuntimeProcessor()).in(out).run();
    }

    static String with(String was, String now) {
        assertTrue(STEPS.contains(was), was);
        return STEPS.replace(was, now);
    }

    @Test
    void aFlowInAnotherPackageWhoseStepsArePublicIsWritten() {
        Compiled c = compile(STEPS);
        assertTrue(c.ok(), c.toString());
        assertTrue(c.generated("app/AppWiring.java").contains("Flow.decide(\"ask\", lib.Steps::ask)"), c.toString());
    }

    @Test
    void aPackagePrivateStepInAnotherPackageIsRefusedAtTheStep() {
        Compiled c = compile(with("public static Asked ask", "static Asked ask"));
        c.errorAt("Flow 'lib.Steps.save' uses Steps.ask, and it is package-private: the generated wiring names it from"
                + " package app. Make Steps.ask public", "static Asked ask(Press p)");
        assertEquals(1, c.errors().size(), c.toString());
    }

    @Test
    void aProtectedStepIsRefused() {
        compile(with("public static Asked ask", "protected static Asked ask"))
                .errorAt("uses Steps.ask, and it is protected", "static Asked ask(Press p)");
    }

    @Test
    void aPackagePrivateOutcomeIsRefusedAtTheRecordOnce() {
        Compiled c = compile(with("public record Asked", "record Asked"));
        c.errorAt("uses Steps.Asked, and it is package-private", "record Asked(String text)");
        assertEquals(1, c.errors().size(), c.toString());
    }

    @Test
    void aPackagePrivateFlowsClassIsRefusedAtTheClassOnce() {
        Compiled c = compile(with("public final class Steps", "final class Steps"));
        c.errorAt("uses Steps.ask, and Steps is package-private: the generated wiring names it from package app."
                + " Make Steps public", "final class Steps");
        assertEquals(1, c.errors().size(), c.toString());
    }

    /** It would compile, and the wiring would fail with an IllegalAccessError linking the method reference. */
    @Test
    void aStepWhoseSignatureNamesAPackagePrivateTypeIsRefusedAtTheType() {
        compile(with("public interface Any", "interface Any"))
                .errorAt("uses Steps.Any, and it is package-private", "interface Any {}");
    }

    @Test
    void everyStepOutOfReachIsSaidAtOnce() {
        Compiled c = compile(with("public static ", "static "));
        c.errorAt("Make Steps.ask public", "static Asked ask");
        c.errorAt("Make Steps.done public", "static Done done");
    }

    @Test
    void aPrivateStepBesideTheWiringIsRefusedAndAPackagePrivateOneIsNot() {
        String here = with("public static ", "static ").replace("package lib;", "package app;");
        String press = PRESS.replace("package lib;", "package app;");
        String button = BUTTON.replace("package lib;", "package app;");
        Compiled ok = Compilation.of(FlowsTest.ENTRY, press, button, here).processors(new RuntimeProcessor())
                .in(out.resolve("ok")).run();
        assertTrue(ok.ok(), ok.toString());
        Compilation.of(FlowsTest.ENTRY, press, button, here.replace("static Asked ask", "private static Asked ask"))
                .processors(new RuntimeProcessor()).in(out.resolve("private")).run()
                .errorAt("uses Steps.ask, and it is private", "private static Asked ask");
    }

    /** A library has no wiring to reach from: its flows are not held to a package nobody knows yet. */
    @Test
    void aLibrarysStepsAreNotHeldToAWiring() {
        Compiled c = Compilation.of(PRESS, BUTTON, with("public static ", "static "))
                .processors(new RuntimeProcessor()).in(out).run();
        assertTrue(c.errors().stream().noneMatch(d -> d.getMessage(null).contains("the generated wiring")),
                c.toString());
    }
}

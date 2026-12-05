package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code @TopicKind}: a state topic compiled in a library reaches a runtime in another module as a class file, which
 * keeps no initializer, so the topic says its kind where the class file keeps it (found by the knowledge engine's
 * slice R, whose step daemons hear a keyed state from their own module).
 */
final class TopicKindTest {

    @TempDir
    Path dir;

    static final String LIB = "package lib;\nimport dev.vexelray.runtime.api.*;\nimport sibarum.atchung.*;\n";

    static String wake(String mark) {
        return LIB + "public record Wake(String step) {\n"
                + "    " + mark + "\n"
                + "    public static final Topic<Wake> TOPIC = Topic.state(Wake.class, Wake::step);\n}\n";
    }

    static final String STEPPER = LIB + "@Component\npublic final class Stepper {\n    public Stepper() {}\n"
            + "    @Subscribe(key = \"a\") public void wake(Wake wake) {}\n}\n";

    static final String WAKER = LIB + "@Component\npublic final class Waker {\n"
            + "    public Waker(Sender<Wake> wakes) {}\n}\n";

    static final String STARTER = LIB + "@Configuration(components = {Stepper.class, Waker.class})\n"
            + "public final class Starter {\n    public Starter() {}\n}\n";

    static final String APP = "package app;\nimport dev.vexelray.runtime.api.*;\n"
            + "@VexelRuntime(name = \"app\", starters = lib.Starter.class)\npublic final class App {}\n";

    Compiled library(String mark) {
        Compiled lib = Compilation.of(wake(mark), STEPPER, WAKER, STARTER).processors(new RuntimeProcessor())
                .in(dir.resolve("lib")).run();
        assertTrue(lib.ok(), lib.toString());
        return lib;
    }

    Compiled app(Compiled lib) {
        return Compilation.of(APP).processors(new RuntimeProcessor()).in(dir.resolve("app")).classpath(lib.classes())
                .run();
    }

    @Test
    void aKeyedStateFromALibraryIsHeardByKeyWhenItSaysSo() {
        Compiled app = app(library("@TopicKind(TopicKind.Kind.KEYED_STATE)"));
        assertTrue(app.ok(), app.toString());
        assertTrue(app.generated("app/AppWiring.java").contains("lib.Wake.TOPIC"), app.toString());
    }

    @Test
    void unsaidItIsTakenForAnEdgeAndTheKeyFilterIsRefused() {
        Compiled app = app(library(""));
        assertFalse(app.ok(), app.toString());
        assertTrue(app.errors().stream().anyMatch(e -> e.getMessage(null).contains("is an edge channel")),
                app.toString());
    }

    @Test
    void whereTheInitializerIsSeenTheTwoMustAgree() {
        Compiled lib = Compilation.of(wake("@TopicKind(TopicKind.Kind.EDGE)"), STEPPER, WAKER, STARTER, APP
                .replace("lib.Starter", "Starter").replace("package app;", "package lib;"))
                .processors(new RuntimeProcessor()).in(dir.resolve("one")).run();
        assertFalse(lib.ok(), lib.toString());
        assertTrue(lib.errors().stream().anyMatch(e -> e.getMessage(null).contains(
                "is marked @TopicKind(EDGE), but its initializer makes it a keyed state")), lib.toString());
    }
}

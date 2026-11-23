package dev.vexelray.runtime.processor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The processor surfaces each of the model's refusals at the Java element it is about (clean-slate plan R3: "the
 * annotation processor's tests show it surfaces each one at the right Java element"), and writes the wiring of a
 * runtime that passes. Every refusal itself is shown on a hand-built model in {@code -model}'s {@code ModelTest}; here
 * only that it lands on the right line.
 */
final class RuntimeProcessorTest {

    @TempDir
    Path out;

    /** One compilation: what it said, and the sources by name, to read a diagnostic's line from. */
    record Compiled(boolean ok, List<Diagnostic<? extends JavaFileObject>> diagnostics, Map<String, String> sources,
                    Path out) {

        List<Diagnostic<? extends JavaFileObject>> errors() {
            return diagnostics.stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR).toList();
        }

        /** The one error containing {@code fragment}, asserted to sit on the line containing {@code line}. */
        void errorAt(String fragment, String line) {
            List<Diagnostic<? extends JavaFileObject>> found = errors().stream()
                    .filter(d -> d.getMessage(null).contains(fragment)).toList();
            if (found.size() != 1) {
                fail("expected one error with '" + fragment + "', got " + found.size() + ":\n" + this);
            }
            Diagnostic<? extends JavaFileObject> d = found.get(0);
            String file = d.getSource().getName();
            String source = sources.get(file.substring(file.lastIndexOf('/') + 1).replace(".java", ""));
            String at = source.lines().toList().get((int) d.getLineNumber() - 1);
            assertTrue(at.contains(line), "'" + fragment + "' was reported at '" + at.strip() + "', not at '" + line
                    + "'");
        }

        @Override
        public String toString() {
            StringBuilder s = new StringBuilder();
            for (Diagnostic<? extends JavaFileObject> d : diagnostics) {
                s.append(d.getKind()).append(' ').append(d.getLineNumber()).append(": ").append(d.getMessage(null))
                        .append('\n');
            }
            return s.toString();
        }
    }

    Compiled compile(String... classes) throws IOException {
        Map<String, String> sources = new LinkedHashMap<>();
        List<JavaFileObject> files = new ArrayList<>();
        for (String source : classes) {
            String name = source.replaceAll("(?s).*?(?:class|record|@interface) (\\w+).*", "$1");
            sources.put(name, source);
            files.add(new SimpleJavaFileObject(URI.create("string:///app/" + name + ".java"),
                    JavaFileObject.Kind.SOURCE) {
                @Override
                public CharSequence getCharContent(boolean ignore) {
                    return source;
                }
            });
        }
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        Path classesOut = Files.createDirectories(out.resolve("classes"));
        Path generated = Files.createDirectories(out.resolve("generated"));
        try (StandardJavaFileManager fm = javac.getStandardFileManager(diagnostics, null, null)) {
            JavaCompiler.CompilationTask task = javac.getTask(null, fm, diagnostics,
                    List.of("-classpath", System.getProperty("java.class.path"), "-d", classesOut.toString(),
                            "-s", generated.toString()), null, files);
            task.setProcessors(List.of(new RuntimeProcessor()));
            boolean ok = task.call();
            return new Compiled(ok, diagnostics.getDiagnostics(), sources, generated);
        }
    }

    static final String IMPORTS = "package app;\nimport dev.vexelray.runtime.api.*;\nimport sibarum.atchung.*;\n";

    static final String ENTRY = IMPORTS + "@VexelRuntime(name = \"app\")\npublic final class App {}\n";

    // --- a runtime that passes -------------------------------------------------------------------------------------

    @Test
    void aRuntimeThatPassesGetsItsWiringBesideItsEntry() throws IOException {
        Compiled c = compile(ENTRY,
                IMPORTS + "public record Name(String text) {}\n",
                IMPORTS + "@Configuration\npublic final class Config {\n"
                        + "    @Provides public Name name(@Setting(value = \"app.name\", def = \"x\") String text) {"
                        + " return new Name(text); }\n}\n",
                IMPORTS + "@Component\npublic final class Greeter {\n    public Greeter(Name name) {}\n}\n");
        assertTrue(c.ok(), c.toString());
        Path wiring = c.out().resolve("app/AppWiring.java");
        assertTrue(Files.exists(wiring), c.toString());
        String src = Files.readString(wiring);
        assertTrue(src.contains("name = config.name(host.setting(\"app.name\", \"x\"));"), src);
        assertTrue(src.contains("greeter = new app.Greeter(name);"), src);
    }

    @Test
    void aLibraryMayNeedWhatAnotherModuleProvidesAndGetsNoWiring() throws IOException {
        Compiled c = compile(IMPORTS + "public record Name(String text) {}\n",
                IMPORTS + "@Component\npublic final class Greeter {\n    public Greeter(Name name) {}\n}\n");
        assertTrue(c.ok(), c.toString());
        assertFalse(Files.exists(c.out().resolve("app/AppWiring.java")));
    }

    // --- the model's refusals, at their elements ------------------------------------------------------------------

    @Test
    void twoProvidersAreReportedAtTheSecond() throws IOException {
        Compiled c = compile(ENTRY, IMPORTS + "public record Name(String text) {}\n",
                IMPORTS + "@Configuration\npublic final class Config {\n"
                        + "    @Provides public Name one() { return new Name(\"1\"); }\n"
                        + "    @Provides public Name two() { return new Name(\"2\"); }\n}\n");
        assertFalse(c.ok());
        c.errorAt("Two providers, and neither is a @Default", "two()");
    }

    @Test
    void whatNothingProvidesIsReportedAtTheParameter() throws IOException {
        Compiled c = compile(ENTRY, IMPORTS + "public record Name(String text) {}\n",
                IMPORTS + "@Component\npublic final class Greeter {\n    public Greeter(\n        Name name) {}\n}\n");
        c.errorAt("nothing provides one", "Name name");
    }

    @Test
    void aDaemonsUnportableParameterIsReportedThereAndLocalMakesItFine() throws IOException {
        String daemon = IMPORTS + "@Daemon\npublic final class Store {\n    public Store(\n        Cache cache,\n"
                + "        @Local Cache local) {}\n}\n";
        Compiled c = compile(ENTRY, IMPORTS + "public final class Cache {}\n",
                IMPORTS + "@Configuration\npublic final class Config {\n"
                        + "    @Provides public Cache cache() { return new Cache(); }\n}\n", daemon);
        c.errorAt("which is not portable", "Cache cache,");
        assertEquals(1, c.errors().size(), c.toString());
    }

    @Test
    void aDaemonHearingAnEdgeWithNoKeyIsReportedAtItsMailbox() throws IOException {
        Compiled c = compile(ENTRY,
                IMPORTS + "@sibarum.intrabuf.annotation.IntrabufMessage(name = \"app.Ping\")\n"
                        + "public record Ping(String text) {\n"
                        + "    public static final Topic<Ping> TOPIC = Topic.edge(Ping.class);\n}\n",
                IMPORTS + "@Daemon\npublic final class Pong {\n    @Subscribe\n    public void ping(Ping p) {}\n}\n");
        c.errorAt("which carries no idempotency key", "public void ping");
    }

    @Test
    void aKeyFilterOnAnEdgeIsReportedAtTheMailboxAndAStateIsReadAsOne() throws IOException {
        Compiled c = compile(ENTRY,
                IMPORTS + "public record Doc(String path) {\n"
                        + "    public static final Topic<Doc> TOPIC = Topic.state(Doc.class);\n}\n",
                IMPORTS + "public record Save(String path) {\n"
                        + "    public static final Topic<Save> TOPIC = Topic.edge(Save.class);\n}\n",
                IMPORTS + "@Component\npublic final class Editor {\n"
                        + "    @Subscribe(key = \"a\") public void doc(Doc d) {}\n"
                        + "    @Subscribe(key = \"a\") public void save(Save s) {}\n}\n");
        c.errorAt("T4.8", "void save");
        assertEquals(1, c.errors().size(), c.toString());
    }

    @Test
    void aPayloadWithNoChannelIsReportedAtTheMailbox() throws IOException {
        Compiled c = compile(ENTRY, IMPORTS + "public record Bare(String text) {}\n",
                IMPORTS + "@Component\npublic final class Editor {\n    @Subscribe\n    public void bare(Bare b) {}\n}\n");
        c.errorAt("no channel of it is declared", "public void bare");
    }

    @Test
    void aHookOnAStageNeverFiredIsReportedAtTheMethod() throws IOException {
        Compiled c = compile(ENTRY,
                IMPORTS + "@Hook(\"window-opened\")\n@java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)\n"
                        + "public @interface WindowOpened {}\n",
                IMPORTS + "@Daemon\npublic final class Store {\n    @WindowOpened\n    public void opened() {}\n"
                        + "    @Started\n    public void open() {}\n}\n");
        c.errorAt("hooks the stage 'window-opened'", "public void opened");
        assertEquals(1, c.errors().size(), c.toString());
    }

    @Test
    void aMisspeltModeIsReportedAtThePart() throws IOException {
        Compiled c = compile(ENTRY,
                IMPORTS + "@Component\n@OnMode(\"windowed\")\npublic final class Panel {\n    public Panel() {}\n}\n");
        c.errorAt("names the mode 'windowed'", "public final class Panel");
    }

    // --- the reader's own refusals ---------------------------------------------------------------------------------

    @Test
    void aPartWithTwoConstructorsIsReportedAtItsClass() throws IOException {
        Compiled c = compile(ENTRY,
                IMPORTS + "@Component\npublic final class Panel {\n    public Panel() {}\n    public Panel(int x) {}\n}\n");
        c.errorAt("2 non-private constructors", "public final class Panel");
    }

    @Test
    void aMailboxOfTwoParametersIsReportedAtTheMethod() throws IOException {
        Compiled c = compile(ENTRY,
                IMPORTS + "@Component\npublic final class Panel {\n    @Subscribe\n    public void two(String a, String b) {}\n}\n");
        c.errorAt("takes 2 parameters", "public void two");
    }

    @Test
    void twoEntriesAreRefused() throws IOException {
        Compiled c = compile(ENTRY, IMPORTS + "@VexelRuntime(name = \"other\")\npublic final class Other {}\n");
        assertFalse(c.ok());
        assertTrue(c.errors().stream().allMatch(d -> d.getMessage(null).contains("one runtime entry")), c.toString());
    }

    @Test
    void aStaticRecipeIsCalledOnItsClass() throws IOException {
        Compiled c = compile(ENTRY, IMPORTS + "public record Name(String text) {}\n",
                IMPORTS + "@Configuration\npublic final class Config {\n    private Config() {}\n"
                        + "    @Provides public static Name name() { return new Name(\"n\"); }\n}\n");
        assertTrue(c.ok(), c.toString());
        String src = Files.readString(c.out().resolve("app/AppWiring.java"));
        assertTrue(src.contains("name = app.Config.name();"), src);
        assertFalse(src.contains("new app.Config()"), src);
    }
}

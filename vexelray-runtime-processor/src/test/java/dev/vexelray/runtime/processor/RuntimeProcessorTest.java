package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The processor surfaces each of the model's refusals at the Java element it is about (clean-slate plan R3: "the
 * annotation processor's tests show it surfaces each one at the right Java element"), and writes the wiring of a
 * runtime that passes. Every refusal itself is shown on a hand-built model in {@code -model}'s {@code ModelTest}; here
 * only that it lands on the right line.
 */
final class RuntimeProcessorTest {

    @TempDir
    Path out;

    Compiled compile(String... classes) {
        return Compilation.of(classes).processors(new RuntimeProcessor()).in(out).run();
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
        Path wiring = c.generated().resolve("app/AppWiring.java");
        assertTrue(Files.exists(wiring), c.toString());
        String src = Files.readString(wiring);
        assertTrue(src.contains("name = config.name(host.setting(\"app.name\", \"x\"));"), src);
        assertTrue(src.contains("greeter = new app.Greeter(name);"), src);
    }

    // --- what it was built from (Q6) ------------------------------------------------------------------------------

    /** A bill in the class output, where {@code vexelray-build-maven-plugin}'s {@code identify} writes it first. */
    void bill(String... lines) throws IOException {
        Path bill = out.resolve("classes").resolve(BuildBill.RESOURCE);
        Files.createDirectories(bill.getParent());
        Files.writeString(bill, String.join("\n", lines) + "\n");
    }

    @Test
    void aBillInTheClassOutputIsBakedIntoTheWiring() throws IOException {
        bill("group=dev.app", "artifact=app", "version=1", "source=abc123", "name=App", "built=2026-11-30T00:00:00Z",
                "issues=https://x/app", "stack.count=1", "stack.1=sibarum.atchung:atchung-core:1.5@def",
                "stack.1.issues=https://x/atchung");
        Compiled c = compile(ENTRY);
        assertTrue(c.ok(), c.toString());
        String src = c.generated("app/AppWiring.java");
        assertTrue(src.contains("\"dev.app\", \"app\", \"1\",\n                \"abc123\","), src);
        assertTrue(src.contains("\"sibarum.atchung:atchung-core:1.5@def\""), src);
        assertTrue(src.contains("java.util.Map.entry(\"dev.app:app\", \"https://x/app\"),\n"
                + "                        java.util.Map.entry(\"sibarum.atchung:atchung-core\", \"https://x/atchung\")"), src);
        assertTrue(c.notes().stream().noneMatch(n -> n.getMessage(null).contains("build identity")), c.toString());
    }

    @Test
    void withNoBillTheWiringIsWrittenAndTheBuildIsUnknownWithANote() throws IOException {
        Compiled c = compile(ENTRY);
        assertTrue(c.ok(), c.toString());
        assertFalse(c.generated("app/AppWiring.java").contains("build()"));
        assertTrue(c.notes().stream().anyMatch(n -> n.getMessage(null).startsWith("the build identity of app.App is"
                + " unknown: its pom does not run vexelray-build-maven-plugin's identify goal")), c.toString());
    }

    @Test
    void anInstallerWhoseIdIsNotTheRuntimesNameIsRefusedAtTheEntry() throws IOException {
        bill("group=dev.app", "artifact=app", "version=1", "source=abc", "installer.id=other");
        Compiled c = compile(ENTRY);
        assertFalse(c.ok());
        c.errorAt("@VexelRuntime App is named \"app\", but its installer.json has the id \"other\"",
                "public final class App");
    }

    @Test
    void aNameTheInstallerReplacesMustBeAFormerName() throws IOException {
        bill("group=dev.app", "artifact=app", "version=1", "source=abc", "installer.id=app",
                "installer.replaces=old,older");
        Compiled refused = compile(IMPORTS + "@VexelRuntime(name = \"app\", formerNames = \"old\")\n"
                + "public final class App {}\n");
        assertFalse(refused.ok());
        refused.errorAt("@VexelRuntime App does not list [older] among its formerNames, but its installer.json"
                + " replaces it", "public final class App");

        Compiled met = compile(IMPORTS + "@VexelRuntime(name = \"app\", formerNames = {\"old\", \"older\"})\n"
                + "public final class App {}\n");
        assertTrue(met.ok(), met.toString());
    }

    @Test
    void theWiringsInfoCarriesTheFormerNamesSoTheHostFindsTheOldHome() throws IOException {
        Compiled c = compile(IMPORTS + "@VexelRuntime(name = \"app\", formerNames = {\"old\", \"older\"})\n"
                + "public final class App {}\n");
        assertTrue(c.ok(), c.toString());
        String wiring = Files.readString(c.generated().resolve("app/AppWiring.java"));
        assertTrue(wiring.contains("new dev.vexelray.runtime.core.RuntimeInfo(\"app\", java.util.List.of(\"old\","
                + " \"older\"), java.util.Set.of());"), wiring);
    }

    @Test
    void aLibraryMayNeedWhatAnotherModuleProvidesAndGetsNoWiring() throws IOException {
        Compiled c = compile(IMPORTS + "public record Name(String text) {}\n",
                IMPORTS + "@Component\npublic final class Greeter {\n    public Greeter(Name name) {}\n}\n");
        assertTrue(c.ok(), c.toString());
        assertFalse(Files.exists(c.generated().resolve("app/AppWiring.java")));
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

    /** Plan §2.9.1, A2: a hook's parameter is read as the payload it takes, and a built-in stage hands none. */
    @Test
    void aHookTakingAPayloadItsStageDoesNotHandIsReportedAtTheMethod() throws IOException {
        Compiled c = compile(ENTRY, IMPORTS + "public record Args(String file) {}\n",
                IMPORTS + "@Daemon\npublic final class Store {\n    @Started\n    public void open(Args args) {}\n}\n");
        c.errorAt("takes Args, and the stage 'started' hands nothing", "public void open");
        assertEquals(1, c.errors().size(), c.toString());
    }

    @Test
    void aHookOfTwoParametersIsReportedAtTheMethod() throws IOException {
        Compiled c = compile(ENTRY,
                IMPORTS + "@Daemon\npublic final class Store {\n    @Started\n    public void open(int a, int b) {}\n}\n");
        c.errorAt("a hook takes its stage's payload or nothing", "public void open");
    }

    /** Plan §2.9.1, B1–B4: after is read by class and written by the daemons' names; a class not a daemon is refused. */
    @Test
    void afterIsReadByClassAndWrittenByName() throws IOException {
        Compiled c = compile(ENTRY,
                IMPORTS + "@Daemon\npublic final class Journal {\n    @Started public void open() {}\n}\n",
                IMPORTS + "@Daemon(after = Journal.class)\npublic final class Listener {\n"
                        + "    @Started public void bind() {}\n}\n");
        assertTrue(c.ok(), c.toString());
        String src = Files.readString(c.generated().resolve("app/AppWiring.java"));
        assertTrue(src.contains("host.daemons().after(host.lifecycle(), listenerDaemon, \"journal\");"), src);
    }

    @Test
    void afterAClassThatIsNotADaemonIsReportedAtTheDaemon() throws IOException {
        Compiled c = compile(ENTRY, IMPORTS + "public final class Cache {}\n",
                IMPORTS + "@Daemon(after = Cache.class)\npublic final class Listener {}\n");
        c.errorAt("comes after Cache, which is not a @Daemon of this runtime", "public final class Listener");
    }

    // --- a type that does not resolve (Unresolved, FN-30) --------------------------------------------------------

    /** Said once at the signature, with the usual fix, and nothing else checked or written for the build. */
    @Test
    void aTypeThatDoesNotResolveIsSaidOnceAndNothingIsWritten() throws IOException {
        Compiled c = compile(ENTRY,
                IMPORTS + "@Component\npublic final class Greeter {\n    public Greeter(Gone gone) {}\n}\n");
        c.errorAt("Greeter's constructor names Gone, which does not resolve, so the wiring is neither checked nor"
                + " written in this build", "public Greeter(Gone gone)");
        assertFalse(c.wasGenerated("app/AppWiring.java"), c.toString());
    }

    // --- deep immutability (Shareable, T2.4 and T2.6) -----------------------------------------------------------

    /** A component hearing {@code Note}, declared by {@code note}. */
    static final String LISTENER = IMPORTS + "@Component\npublic final class Listener {\n    public Listener() {}\n"
            + "    @Subscribe\n    public void heard(Note n) {}\n}\n";

    @Test
    void aPayloadHoldingAListOfValuesCrosses() throws IOException {
        Compiled c = compile(IMPORTS + "public record Note(java.util.List<String> lines) {\n"
                + "    public static final Topic<Note> TOPIC = Topic.edge(Note.class);\n}\n", LISTENER);
        assertTrue(c.ok(), c.toString());
    }

    /** A widget declares the channels of its messages on itself: Button.PRESSED for Button.Pressed. */
    @Test
    void aChannelDeclaredByThePayloadsEnclosingTypeIsItsChannel() throws IOException {
        Compiled c = compile(ENTRY, IMPORTS + "public final class Button {\n"
                        + "    public record Pressed(String id) {}\n"
                        + "    public static final Topic<Pressed> PRESSED = Topic.edge(Pressed.class);\n}\n",
                IMPORTS + "@Component\npublic final class Listener {\n    public Listener() {}\n"
                        + "    @Subscribe\n    public void heard(Button.Pressed p) {}\n}\n");
        assertTrue(c.ok(), c.toString());
        String wiring = Files.readString(c.generated().resolve("app/AppWiring.java"));
        assertTrue(wiring.contains("app.Button.PRESSED"), wiring);
    }

    @Test
    void aPayloadHoldingSomethingMutableDeepDownIsRefusedWithItsPath() throws IOException {
        Compiled c = compile(IMPORTS + "public record Note(Inner inner) {\n"
                        + "    public static final Topic<Note> TOPIC = Topic.edge(Note.class);\n}\n",
                IMPORTS + "public record Inner(Box box) {}\n",
                IMPORTS + "public final class Box {\n    private int n;\n}\n", LISTENER);
        c.errorAt("Note.inner -> Inner.box -> Box.n: is not final", "public void heard");
    }

    @Test
    void aProvidedValueHoldingAListIsNotShareable() throws IOException {
        Compiled c = compile(ENTRY,
                IMPORTS + "public record Names(java.util.List<String> all) {}\n",
                IMPORTS + "@Configuration\npublic final class Config {\n"
                        + "    @Provides public Names names() { return new Names(java.util.List.of()); }\n}\n",
                IMPORTS + "@Component\npublic final class Greeter {\n    public Greeter(\n        Names names) {}\n}\n");
        c.errorAt("T2.6: Greeter takes names, which Config.names() provides, and it is not shareable: Names.all:"
                + " java.util.List<java.lang.String> has type arguments", "Names names");
    }

    // --- bound state (bindings plan B2) ---------------------------------------------------------------------------

    static final String PREFS = IMPORTS + "@Bindable public record Prefs(boolean showPath) {\n"
            + "    public static final Topic<Prefs> TOPIC = Topic.state(Prefs.class);\n"
            + "    public static final Prefs INITIAL = new Prefs(false);\n}\n";

    static final String STATUS = IMPORTS + "@Bindable public record Status(String text) {\n"
            + "    public static final Topic<Status> TOPIC = Topic.state(Status.class);\n"
            + "    public static final Status INITIAL = new Status(\"\");\n}\n";

    @Test
    void boundStateIsReadAndWrittenAsBindingsCalls() throws IOException {
        Compiled c = compile(ENTRY, PREFS, STATUS,
                IMPORTS + "@Component\npublic final class Settings {\n"
                        + "    public Settings(Owned<Prefs> prefs) {}\n}\n",
                IMPORTS + "@Component\npublic final class Bar {\n"
                        + "    public Bar(Live<Status> status) {}\n"
                        + "    @Derive static Status status(Prefs prefs) { return new Status(\"\" + prefs.showPath()); }\n"
                        + "    @Changed void show(Status now) {}\n"
                        + "    @Changed void diff(Status before, Status now) {}\n}\n");
        assertTrue(c.ok(), c.toString());
        String src = Files.readString(c.generated().resolve("app/AppWiring.java"));
        assertTrue(src.contains("var settingsPrefs = settingsBindings.owned(app.Prefs.TOPIC, app.Prefs.INITIAL);"), src);
        assertTrue(src.contains("settings = new app.Settings(settingsPrefs);"), src);
        assertTrue(src.contains("var barPrefs = barBindings.live(app.Prefs.TOPIC, app.Prefs.INITIAL);"), src);
        assertTrue(src.contains("var barStatus = barBindings.derive(app.Status.TOPIC, app.Status.INITIAL,"
                + " () -> app.Bar.status(barPrefs.get()), barPrefs);"), src);
        assertTrue(src.contains("bar = new app.Bar(barStatus);"), src);
        assertTrue(src.contains("barBindings.onChanged(barStatus, now -> bar.show(now));"), src);
        assertTrue(src.contains("barBindings.onChanged(barStatus, (before, now) -> bar.diff(before, now));"), src);
    }

    /** BQ6: a state declared {@code @Bindable(identity = true)} is compared by {@code ==} by its writer and readers. */
    @Test
    void aStateComparedByIdentityIsWrittenSoAtEveryEnd() throws IOException {
        Compiled c = compile(ENTRY, STATUS,
                IMPORTS + "@Bindable(identity = true) public record Prefs(boolean showPath) {\n"
                        + "    public static final Topic<Prefs> TOPIC = Topic.state(Prefs.class);\n"
                        + "    public static final Prefs INITIAL = new Prefs(false);\n}\n",
                IMPORTS + "@Component\npublic final class Settings {\n"
                        + "    public Settings(Owned<Prefs> prefs) {}\n}\n",
                IMPORTS + "@Component\npublic final class Bar {\n"
                        + "    public Bar(Live<Status> status) {}\n"
                        + "    @Derive static Status status(Prefs prefs) { return new Status(\"\" + prefs.showPath()); }\n"
                        + "}\n");
        assertTrue(c.ok(), c.toString());
        String src = Files.readString(c.generated().resolve("app/AppWiring.java"));
        String identity = "dev.vexelray.runtime.core.Bindings.Change.IDENTITY";
        assertTrue(src.contains("var settingsPrefs = settingsBindings.owned(app.Prefs.TOPIC, app.Prefs.INITIAL, "
                + identity + ");"), src);
        assertTrue(src.contains("var barPrefs = barBindings.live(app.Prefs.TOPIC, app.Prefs.INITIAL, " + identity
                + ");"), src);
        assertTrue(src.contains("var barStatus = barBindings.derive(app.Status.TOPIC, app.Status.INITIAL,"
                + " () -> app.Bar.status(barPrefs.get()), barPrefs);"), "Status compares by equals:\n" + src);
    }

    @Test
    void aBoundStateWithNoInitialValueIsReportedAtTheParameter() throws IOException {
        Compiled c = compile(ENTRY,
                IMPORTS + "@Bindable public record Prefs(boolean showPath) {\n"
                        + "    public static final Topic<Prefs> TOPIC = Topic.state(Prefs.class);\n}\n",
                IMPORTS + "@Component\npublic final class Settings {\n    public Settings(\n"
                        + "        Owned<Prefs> prefs) {}\n}\n");
        c.errorAt("Prefs is bound here and has no initial value", "Owned<Prefs> prefs");
    }

    @Test
    void aKeyedStateIsRefusedAsBoundStateInV1() throws IOException {
        Compiled c = compile(ENTRY,
                IMPORTS + "@Bindable public record Doc(String path) {\n"
                        + "    public static final Topic<Doc> TOPIC = Topic.state(Doc.class, Doc::path);\n"
                        + "    public static final Doc INITIAL = new Doc(\"\");\n}\n",
                IMPORTS + "@Component\npublic final class Editor {\n    public Editor(\n"
                        + "        Owned<Doc> doc) {}\n}\n");
        c.errorAt("is keyed, so it holds one value per key", "Owned<Doc> doc");
    }

    @Test
    void aDerivationThatIsNotStaticIsReportedAtTheMethod() throws IOException {
        Compiled c = compile(ENTRY, PREFS, STATUS,
                IMPORTS + "@Component\npublic final class Settings {\n    public Settings(Owned<Prefs> prefs) {}\n}\n",
                IMPORTS + "@Component\npublic final class Bar {\n    public Bar() {}\n"
                        + "    @Derive Status status(Prefs prefs) { return Status.INITIAL; }\n}\n");
        c.errorAt("is not static", "Status status(Prefs prefs)");
    }

    // --- @Derive purity (bindings plan §2.4, B2) --------------------------------------------------------------------

    static final String SETTINGS = IMPORTS + "@Component\npublic final class Settings {\n"
            + "    public Settings(Owned<Prefs> prefs) {}\n}\n";

    /** A derivation's body, compiled into Bar with Prefs and Status, which Settings owns the input of. */
    Compiled derivation(String body, String... more) {
        String bar = IMPORTS + "@Component\npublic final class Bar {\n    public Bar() {}\n"
                + "    @Derive static Status status(Prefs prefs) {\n" + body + "    }\n" + String.join("", more) + "}\n";
        return compile(ENTRY, PREFS, STATUS, SETTINGS, bar);
    }

    @Test
    void aPureDerivationAndItsHelperPass() throws IOException {
        Compiled c = derivation("        return new Status(label(prefs) + java.util.List.of(1, 2));\n",
                "    private static String label(Prefs prefs) { StringBuilder b = new StringBuilder();"
                        + " b.append(prefs.showPath()); return b.toString(); }\n");
        assertTrue(c.ok(), c.toString());
    }

    @Test
    void aDerivationThatDoesIoIsReportedAtTheCall() throws IOException {
        Compiled c = derivation("        try {\n"
                + "            return new Status(java.nio.file.Files.readString(java.nio.file.Path.of(\"x\")));\n"
                + "        } catch (java.io.IOException e) { return Status.INITIAL; }\n");
        c.errorAt("@Derive Bar.status() calls Files.readString, which does I/O", "Files.readString");
    }

    @Test
    void aDerivationThatPrintsIsReportedAtTheStream() throws IOException {
        Compiled c = derivation("        System.out.println(prefs);\n        return Status.INITIAL;\n");
        c.errorAt("uses java.lang.System.out, the process's own stream", "System.out.println");
    }

    @Test
    void aDerivationReadingMutableStaticStateIsReported() throws IOException {
        Compiled c = derivation("        return new Status(\"\" + count);\n", "    static int count;\n");
        c.errorAt("reads the static field app.Bar.count, which is not final", "\"\" + count");
    }

    @Test
    void aDerivationThatLocksIsReported() throws IOException {
        Compiled c = derivation("        synchronized (Bar.class) {\n            return Status.INITIAL;\n        }\n");
        c.errorAt("takes a lock (synchronized)", "synchronized (Bar.class)");
    }

    @Test
    void aHelperThatSleepsIsReportedInTheHelper() throws IOException {
        Compiled c = derivation("        return pause(prefs);\n",
                "    private static Status pause(Prefs prefs) {\n"
                        + "        try { Thread.sleep(1); } catch (InterruptedException e) { }\n"
                        + "        return Status.INITIAL;\n    }\n");
        c.errorAt("calls Thread.sleep, which blocks its thread", "Thread.sleep(1)");
    }

    @Test
    void aDerivationThatSendsIsReported() throws IOException {
        Compiled c = compile(ENTRY, PREFS, STATUS, SETTINGS, PING,
                IMPORTS + "@Component\npublic final class Bar {\n    static final Sender<Ping> OUT = null;\n"
                        + "    public Bar() {}\n"
                        + "    @Derive static Status status(Prefs prefs) {\n"
                        + "        OUT.send(new Ping(\"x\"));\n        return Status.INITIAL;\n    }\n}\n");
        c.errorAt("calls Sender.send, which sends a message", "OUT.send");
    }

    /** BQ5: a @Changed hook writing a state its own part derives from is allowed, and said as a note. */
    @Test
    void aChangedHookWritingWhatItsPartDerivesFromIsANote() throws IOException {
        Compiled c = compile(ENTRY, PREFS, STATUS,
                IMPORTS + "@Component\npublic final class Bar {\n    private final Owned<Prefs> prefs;\n"
                        + "    public Bar(Owned<Prefs> prefs) { this.prefs = prefs; }\n"
                        + "    @Derive static Status status(Prefs prefs) { return new Status(\"\" + prefs.showPath()); }\n"
                        + "    @Changed void flip(Status now) {\n        prefs.set(new Prefs(true));\n    }\n}\n");
        assertTrue(c.ok(), c.toString());
        assertTrue(c.notes().stream().anyMatch(n -> n.getMessage(null).contains("@Changed Bar.flip() writes Prefs,"
                + " which Bar derives from") && c.line(n).contains("prefs.set")), c.toString());
    }

    @Test
    void aJobTakingBoundStateIsRefused() throws IOException {
        Compiled c = compile(ENTRY, PREFS, PING,
                IMPORTS + "@Job\npublic final class Read {\n    public Read(\n        Live<Prefs> prefs) {}\n"
                        + "    public void run(Ping p) {}\n}\n");
        c.errorAt("Bound state is a @Component's or a @Daemon's", "Live<Prefs> prefs");
    }

    @Test
    void aMisspeltModeIsReportedAtThePart() throws IOException {
        Compiled c = compile(ENTRY,
                IMPORTS + "@Component\n@OnMode(\"windowed\")\npublic final class Panel {\n    public Panel() {}\n}\n");
        c.errorAt("names the mode 'windowed'", "public final class Panel");
    }

    static final String PING = IMPORTS + "@sibarum.intrabuf.annotation.IntrabufMessage(name = \"app.Ping\")\n"
            + "public record Ping(@IdempotencyKey String id) {\n"
            + "    public static final Topic<Ping> TOPIC = Topic.edge(Ping.class);\n}\n";

    static final String PONG = IMPORTS + "@sibarum.intrabuf.annotation.IntrabufMessage(name = \"app.Pong\")\n"
            + "public record Pong(@IdempotencyKey String id) {\n"
            + "    public static final Topic<Pong> TOPIC = Topic.edge(Pong.class);\n}\n";

    @Test
    void aDaemonsPaceIsReadAndWrittenIntoItsDeclaration() throws IOException {
        Compiled c = compile(ENTRY, PING,
                IMPORTS + "@Daemon(frame = \"5ms\", batch = 256, busy = \"2s\")\npublic final class Fast {\n"
                        + "    @Subscribe(capacity = 512) public void ping(Ping p) {}\n}\n");
        assertTrue(c.ok(), c.toString());
        String src = Files.readString(c.generated().resolve("app/AppWiring.java"));
        assertTrue(src.contains("host.daemons().daemon(\"fast\", false,"
                + " host.daemons().pacing().frame(\"5ms\").batch(256).busy(\"2s\"));"), src);
    }

    @Test
    void aMisspeltPaceIsReportedAtTheDaemon() throws IOException {
        Compiled c = compile(ENTRY, IMPORTS + "@Daemon(frame = \"5 ms\")\npublic final class Fast {}\n");
        c.errorAt("frame is '5 ms', which is not a duration", "public final class Fast");
    }

    @Test
    void anUnboundedMailboxOnADaemonIsReportedAtIt() throws IOException {
        Compiled c = compile(ENTRY, PING, IMPORTS + "@Daemon\npublic final class Sink {\n"
                + "    @Subscribe(capacity = Integer.MAX_VALUE)\n    public void ping(Ping p) {}\n}\n");
        c.errorAt("mailbox ping has no bound", "public void ping");
    }

    @Test
    void aLoopBetweenDaemonsIsANoteAndRefusedWhenEveryOneRunsBackToBack() throws IOException {
        String a = "@Daemon%s\npublic final class A {\n    private final Sender<Pong> pong;\n"
                + "    public A(Sender<Pong> pong) { this.pong = pong; }\n"
                + "    @Subscribe public void ping(Ping p) { pong.send(new Pong(p.id())); }\n}\n";
        String b = "@Daemon%s\npublic final class B {\n    private final Sender<Ping> ping;\n"
                + "    public B(Sender<Ping> ping) { this.ping = ping; }\n"
                + "    @Subscribe public void pong(Pong p) { ping.send(new Ping(p.id())); }\n}\n";
        Compiled paced = compile(ENTRY, PING, PONG, IMPORTS + a.formatted(""), IMPORTS + b.formatted(""));
        assertTrue(paced.ok(), paced.toString());
        assertTrue(paced.notes().stream().anyMatch(d -> d.getMessage(null).contains("A -Pong-> B -Ping-> A")),
                paced.toString());

        String fast = "(frame = Daemon.BACK_TO_BACK)";
        Compiled spun = Compilation.of(ENTRY, PING, PONG, IMPORTS + a.formatted(fast), IMPORTS + b.formatted(fast))
                .processors(new RuntimeProcessor()).in(out.resolve("spun")).run();
        spun.errorAt("every one runs back to back", "public final class A");
    }

    /** Q20, item 5: an unkeyed state two daemons send is a race, reported at the second writer's class. */
    @Test
    void aStateTwoDaemonsSendIsReportedAtTheSecond() throws IOException {
        String status = IMPORTS + "@sibarum.intrabuf.annotation.IntrabufMessage(name = \"app.Status\")\n"
                + "public record Status(String text) {\n"
                + "    public static final Topic<Status> TOPIC = Topic.state(Status.class);\n}\n";
        String writer = "@Daemon\npublic final class %s {\n    public %s(Sender<Status> status) {}\n}\n";
        Compiled c = compile(ENTRY, status, IMPORTS + writer.formatted("Journal", "Journal"),
                IMPORTS + writer.formatted("Printer", "Printer"));
        c.errorAt("Status is written by Journal (its own thread) and by Printer (its own thread)",
                "public final class Printer");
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
    void aSourceWhoseRunTakesACloserIsReadWithItsStop() throws IOException {
        Compiled c = compile(ENTRY,
                IMPORTS + "public record Dial(String host) {\n"
                        + "    public static final Topic<Dial> TOPIC = Topic.edge(Dial.class);\n}\n",
                IMPORTS + "public record Hangup(String host) {\n"
                        + "    public static final Topic<Hangup> TOPIC = Topic.edge(Hangup.class);\n}\n",
                IMPORTS + "public record Heard(String line) {\n"
                        + "    public static final Topic<Heard> TOPIC = Topic.edge(Heard.class);\n}\n",
                IMPORTS + "@Source(stop = Hangup.class)\npublic final class Line {\n"
                        + "    public Heard run(Dial d, Closer closer) { return new Heard(d.host()); }\n}\n",
                IMPORTS + "@Component\npublic final class Ear {\n    @Subscribe public void heard(Heard h) {}\n}\n");
        assertTrue(c.ok(), c.toString());
        String src = Files.readString(c.generated().resolve("app/AppWiring.java"));
        assertTrue(src.contains("Sources.run(host, \"app.Line\", \"line\", app.Dial.TOPIC, line::run, app.Heard.TOPIC,"
                + " app.Hangup.TOPIC);"), src);
    }

    @Test
    void aStaticRecipeIsCalledOnItsClass() throws IOException {
        Compiled c = compile(ENTRY, IMPORTS + "public record Name(String text) {}\n",
                IMPORTS + "@Configuration\npublic final class Config {\n    private Config() {}\n"
                        + "    @Provides public static Name name() { return new Name(\"n\"); }\n}\n");
        assertTrue(c.ok(), c.toString());
        String src = Files.readString(c.generated().resolve("app/AppWiring.java"));
        assertTrue(src.contains("name = app.Config.name();"), src);
        assertFalse(src.contains("new app.Config()"), src);
    }

    /** A part that holds a resource implements AutoCloseable and the wiring closes it, with its lane, though nothing
     * takes it. */
    @Test
    void aCloseableComponentNothingTakesIsClosedByTheWiring() throws IOException {
        Compiled c = compile(ENTRY, IMPORTS + "@Component\npublic final class Holder implements AutoCloseable {\n"
                + "    public Holder() {}\n    @Override public void close() {}\n}\n");
        assertTrue(c.ok(), c.toString());
        String wiring = Files.readString(c.generated().resolve("app/AppWiring.java"));
        assertTrue(wiring.contains("host.disposer().register(holder, \"<default>\");"), wiring);
    }
}

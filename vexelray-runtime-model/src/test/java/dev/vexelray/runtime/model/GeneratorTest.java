package dev.vexelray.runtime.model;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static dev.vexelray.runtime.model.ModelTest.CACHE;
import static dev.vexelray.runtime.model.ModelTest.DOC;
import static dev.vexelray.runtime.model.ModelTest.EDITOR;
import static dev.vexelray.runtime.model.ModelTest.SAVE;
import static dev.vexelray.runtime.model.ModelTest.STORE;
import static dev.vexelray.runtime.model.ModelTest.binding;
import static dev.vexelray.runtime.model.ModelTest.component;
import static dev.vexelray.runtime.model.ModelTest.daemon;
import static dev.vexelray.runtime.model.ModelTest.guarded;
import static dev.vexelray.runtime.model.ModelTest.model;
import static dev.vexelray.runtime.model.ModelTest.p;
import static dev.vexelray.runtime.model.ModelTest.provider;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the generator writes for each kind of argument and part, and what it refuses rather than write half. The whole
 * output, compiled and run, is held to a golden file by the host module's {@code GeneratedWiringTest}.
 */
final class GeneratorTest {

    static final Generator.Target TARGET = new Generator.Target("app.AppWiring", "app",
            "dev.vexelray.runtime.core.Wiring", "dev.vexelray.runtime.core.Host", Map.of("config", "config", "run",
            "run"));

    static Generator.Result write(Model model) {
        Model.Outcome outcome = model.check();
        assertTrue(outcome.errors().isEmpty(), outcome.problems().toString());
        return Generator.write(model, outcome.plan(), TARGET);
    }

    static String source(Model model) {
        Generator.Result r = write(model);
        assertFalse(r.failed(), r.problems().toString());
        return r.source();
    }

    @Test
    void eachPhaseIsAMethodAndEachPartAFieldWithAnAccessor() {
        String src = source(model()
                .part(provider("store", STORE, p("launch", Type.of(ModelTest.CORE + "Launch"))))
                .part(component(EDITOR, p("store", STORE), p("host", ModelTest.HOST_T)))
                .build());
        assertTrue(src.startsWith("package app;\n"), src);
        assertTrue(src.contains("final class AppWiring extends dev.vexelray.runtime.core.Wiring {"), src);
        assertTrue(src.contains("    public void config(dev.vexelray.runtime.core.Host host) {\n"
                + "        store = appConfig.store(host.launch());\n"), src);
        assertTrue(src.contains("    public void run(dev.vexelray.runtime.core.Host host) {\n"
                + "        editor = new app.Editor(store, host);\n"), src);
        assertTrue(src.contains("    app.Store store() {\n        return store;\n    }"), src);
    }

    /** Q6: what the runtime was built from is a constant in its wiring, and only when the front end read it. */
    @Test
    void theBuildIsBakedInWhenTheModelHasOneAndLeftUnknownWhenNot() {
        Build build = new Build("dev.app", "app", "1", "abc123+dirty.d1", java.util.List.of("sibarum.x:x-core:2@def"),
                "App", "2026-11-30T00:00:00Z", "", Map.of("dev.app:app", "https://x/issues"));
        String src = source(model().part(component(EDITOR)).build(build).build());
        assertTrue(src.contains("    public dev.vexelray.runtime.core.BuildInfo build() {\n"
                + "        return new dev.vexelray.runtime.core.BuildInfo(\n"
                + "                \"dev.app\", \"app\", \"1\",\n"
                + "                \"abc123+dirty.d1\",\n"
                + "                java.util.List.of(\n"
                + "                        \"sibarum.x:x-core:2@def\"),\n"
                + "                \"App\", \"2026-11-30T00:00:00Z\",\n"
                + "                \"\",\n"
                + "                java.util.Map.ofEntries(\n"
                + "                        java.util.Map.entry(\"dev.app:app\", \"https://x/issues\")));\n"
                + "    }\n"), src);
        assertFalse(source(model().part(component(EDITOR)).build()).contains("build()"),
                "without a build, the base's BuildInfo.UNKNOWN stands");
    }

    @Test
    void aPartNarrowedToSomeModesIsBuiltUnderAnIfOnTheMode() {
        String src = source(model().part(guarded("store", STORE, Set.of("fixed"))).build());
        assertTrue(src.contains("        String mode = host.launch().mode();\n"
                + "        if (\"fixed\".equals(mode)) {\n"
                + "            store = appConfig.store();\n"
                + "            if (store == null) {\n"
                + "                dev.vexelray.runtime.core.Absences.provided(\"AppConfig.store()\", \"Store\");\n"
                + "            }\n"
                + "        }\n"), src);
    }

    @Test
    void aSettingIsReadWithTheOverloadOfItsType() {
        String src = source(model().part(provider("store", STORE,
                p("size", Type.of("int")).setting("store.size", "8"),
                p("ratio", Type.of("float")).setting("store.ratio", "0.5"),
                p("name", Type.of("java.lang.String")).setting("store.name", "a \"b\""),
                p("paths", Type.of("java.util.List", Type.of("java.lang.String"))).setting("store.paths", "")))
                .build());
        assertTrue(src.contains("appConfig.store(host.setting(\"store.size\", 8), host.setting(\"store.ratio\", 0.5f),"
                + " host.setting(\"store.name\", \"a \\\"b\\\"\"), host.settingList(\"store.paths\"))"), src);
        assertTrue(src.contains("java.util.Set.of(\"store.size\", \"store.ratio\", \"store.name\", \"store.paths\")"),
                src);
    }

    /** A daemon's own pacing is the shared one with what its {@code @Daemon} changes; none, the shorter call. */
    @Test
    void aDaemonIsDeclaredWithWhatItChangesOfTheSharedPacing() {
        Part.Daemon shared = daemon(Type.of("app.Slow"), List.of());
        Part.Daemon fast = daemon(Type.of("app.Fast"), List.of())
                .paced(new Part.Daemon.Pace("5ms", 256, "", "2s"));
        String src = source(model().part(shared).part(fast).build());
        assertTrue(src.contains("Daemons.Daemon slowDaemon = host.daemons().daemon(\"slow\", false);"), src);
        assertTrue(src.contains("Daemons.Daemon fastDaemon = host.daemons().daemon(\"fast\", false,"
                + " host.daemons().pacing().frame(\"5ms\").batch(256).busy(\"2s\"));"), src);
    }

    @Test
    void aRecipeRunForItsEffectIsCalledAndHeldNowhere() {
        String src = source(model().part(provider("store", STORE))
                .part(provider("announce", Type.VOID, p("store", STORE))).build());
        assertTrue(src.contains("        appConfig.announce(store);\n"), src);
        assertFalse(src.contains(" announce;"), src);
        assertTrue(src.contains("Absences.provided(\"AppConfig.store()\", \"Store\", \"AppConfig.announce()\");"), src);
    }

    @Test
    void twoPartsWithOneSimpleNameGetTwoFields() {
        String src = source(model().part(component(Type.of("one.Store"))).part(component(Type.of("two.Store")))
                .build());
        assertTrue(src.contains("    private one.Store store;\n    private two.Store store2;\n"), src);
    }

    /** A provided value is held under its provider's method, as the old processor's accessor was: look(), not appearance(). */
    @Test
    void aProvidedValueIsNamedForItsProvidersMethod() {
        String src = source(model().part(provider("look", STORE)).part(provider("second", Type.of("two.Store")))
                .build());
        assertTrue(src.contains("    private app.Store look;\n"), src);
        assertTrue(src.contains("    private two.Store second;\n"), src);
        assertTrue(src.contains("    app.Store look() {\n        return look;\n    }"), src);
    }

    /** A provider's method is named before a type, and both before a configuration, as the old processor named them. */
    @Test
    void aProvidersMethodIsNamedBeforeATypeAndBothBeforeAConfiguration() {
        Part.Provider window = new Part.Provider("app.Examples", "examples", Type.of("app.ExamplesWindow"), List.of(),
                false, false, Set.of(), Where.named("Examples.examples()"));
        Part.Provider panel = new Part.Provider("app.Examples", "later", Type.of("app.LaterPanel"), List.of(),
                false, false, Set.of(), Where.named("Examples.later()"));
        String src = source(model().part(component(Type.of("app.Later"))).part(window).part(panel).build());
        assertTrue(src.contains("    private app.ExamplesWindow examples;\n"), src);
        assertTrue(src.contains("    private app.LaterPanel later;\n"), src);
        assertTrue(src.contains("    private app.Later later2;\n"), src);
        assertTrue(src.contains("    private final app.Examples examples2 = new app.Examples();\n"), src);
    }

    @Test
    void whatIsNotWrittenYetIsRefusedByName() {
        Part.Job source = new Part.Job(Type.of("app.Reader"), Part.Job.Kind.SOURCE, SAVE, null, List.of(),
                List.of(), List.of(), Set.of(), Where.named("Reader"));
        Type prefs = Type.of("app.Prefs");
        // A derivation a hand-built model names no method for: the generator has nothing to call.
        Part.Component unnamed = new Part.Component(STORE, Part.Component.DEFAULT_LANE, false, List.of(), List.of(),
                List.of(), List.of(Bound.owns(prefs), Bound.derives(DOC, prefs)), List.of(), Set.of(),
                Where.named("Store"));
        Model m = model().channel(Channel.edge(SAVE, "app.Save.TOPIC")).channel(Channel.state(DOC, "app.Doc.TOPIC"))
                .channel(Channel.state(prefs, "app.Prefs.TOPIC"))
                .part(source).part(unnamed).part(component(CACHE)).build();
        Generator.Result r = write(m);
        assertTrue(r.failed());
        assertEquals(2, r.problems().size(), r.problems().toString());
        assertTrue(r.problems().get(0).message().contains("answers with nothing"));
        assertTrue(r.problems().get(1).message().contains("with no method named"));
    }

    static final Type LINE = Type.of("app.Line");
    static final Type CONN = Type.of("java.io.Writer");

    @Test
    void aDestinationOpenedAtStartWritesEachMessageToItsOneConnection() {
        Part.Job sink = new Part.Job(Type.of("app.Sink"), Part.Job.Kind.DESTINATION, null, null, List.of(), List.of(),
                List.of(), Set.of(), Where.named("Sink"), Part.Job.SHARED_LANE, null, false,
                new Part.Job.Connection(CONN, List.of(Mailbox.of("write", LINE)), false));
        String src = source(model().channel(Channel.edge(LINE, "app.Line.TOPIC")).part(sink).build());
        assertTrue(src.contains("dev.vexelray.runtime.core.Destinations.<java.io.Writer>atStart(host, \"app.Sink\","
                + " \"sink\", () -> sink.open(), c -> sink.close(c), java.util.List.of("
                + "dev.vexelray.runtime.core.Destinations.<java.io.Writer, app.Line>write(app.Line.TOPIC,"
                + " (c, m) -> sink.write(c, m))));"), src);
    }

    @Test
    void aDestinationThatReadsOpensAConnectionPerKeyAndStopsOnItsStop() {
        Type stop = Type.of("app.Hangup");
        Part.Job socket = new Part.Job(Type.of("app.Socket"), Part.Job.Kind.DESTINATION, SAVE, DOC, List.of(),
                List.of(), List.of(), Set.of(), Where.named("Socket"), Part.Job.SHARED_LANE, stop, false,
                new Part.Job.Connection(CONN, List.of(Mailbox.of("write", LINE)), true));
        String src = source(model().channel(Channel.edge(LINE, "app.Line.TOPIC"))
                .channel(Channel.edge(SAVE, "app.Save.TOPIC")).channel(Channel.state(DOC, "app.Doc.TOPIC"))
                .channel(Channel.edge(stop, "app.Hangup.TOPIC"))
                .part(socket).part(ModelTest.listening(EDITOR, List.of(Mailbox.of("doc", DOC)))).build());
        assertTrue(src.contains("dev.vexelray.runtime.core.Destinations.<app.Save, java.io.Writer, app.Doc>keyed(host,"
                + " \"app.Socket\", \"socket\", app.Save.TOPIC, q -> socket.open(q), (q, c) -> socket.run(q, c),"
                + " app.Doc.TOPIC, app.Hangup.TOPIC, c -> socket.close(c), java.util.List.of("
                + "dev.vexelray.runtime.core.Destinations.<java.io.Writer, app.Line>write(app.Line.TOPIC,"
                + " (c, m) -> socket.write(c, m))));"), src);
    }

    @Test
    void aSourceWhoseRunTakesACloserIsHandedItsRunAndItsStop() {
        Type stop = Type.of("app.Hangup");
        Part.Job reader = new Part.Job(Type.of("app.Reader"), Part.Job.Kind.SOURCE, SAVE, DOC, List.of(), List.of(),
                List.of(), Set.of(), Where.named("Reader"), Part.Job.SHARED_LANE, stop, true, null);
        String src = source(model().channel(Channel.edge(SAVE, "app.Save.TOPIC"))
                .channel(Channel.state(DOC, "app.Doc.TOPIC")).channel(Channel.edge(stop, "app.Hangup.TOPIC"))
                .part(reader).part(ModelTest.listening(EDITOR, List.of(Mailbox.of("doc", DOC)))).build());
        assertTrue(src.contains("dev.vexelray.runtime.core.Sources.run(host, \"app.Reader\", \"reader\", app.Save.TOPIC,"
                + " reader::run, app.Doc.TOPIC, app.Hangup.TOPIC);"), src);
    }

    /** A source's thread is named for its class, in lower case with its words hyphened, as the framework named it. */
    @Test
    void aSourcesThreadIsItsNameHyphened() {
        Part.Job scan = new Part.Job(Type.of("app.ScanRepos"), Part.Job.Kind.SOURCE, SAVE, null, List.of(), List.of(),
                List.of(), Set.of(), Where.named("ScanRepos"), Part.Job.SHARED_LANE, null, false, null);
        assertEquals("scan-repos", Generator.threadName(scan));
    }

    /** Plan §2.9.1: a hook that takes its payload is registered typed, and after is said by the daemons' names. */
    @Test
    void aHookTakingItsPayloadIsRegisteredTypedAndAfterIsSaidByName() {
        Type journal = Type.of("app.Journal");
        Type listener = Type.of("app.Listener");
        Part.Daemon j = new Part.Daemon(journal, false, List.of(), List.of(), List.of(),
                List.of(Hook.of("started", "open")), Set.of(), Where.named("Journal"));
        Part.Daemon l = new Part.Daemon(listener, false, List.of(), List.of(), List.of(),
                List.of(Hook.of("args-parsed", "parsed", Type.of("app.Args")),
                        Hook.of("peer-lost", "lost", Type.of("app.Peer"))), Set.of(), Where.named("Listener"))
                .after(List.of(journal));
        String src = source(model().part(j).part(l).build());
        assertTrue(src.contains("host.daemons().hook(host.lifecycle(), journalDaemon, \"started\", journal::open);"),
                src);
        assertTrue(src.contains("host.daemons().hook(host.lifecycle(), listenerDaemon, \"args-parsed\","
                + " app.Args.class, listener::parsed);"), src);
        assertTrue(src.contains("host.daemons().hook(host.lifecycle(), listenerDaemon, \"peer-lost\","
                + " app.Peer.class, listener::lost);"), src);
        assertTrue(src.contains("host.daemons().after(host.lifecycle(), listenerDaemon, \"journal\");"), src);
    }

    /** A daemon's delivery that asks whether it is superseded is handed the delivery's {@code Superseded}. */
    @Test
    void aDaemonsMailboxTakingSupersededIsHandedIt() {
        Type put = Type.of("app.Put");
        Part.Daemon d = ModelTest.daemon(STORE, List.of(Mailbox.of("put", put).takingSuperseded(), Mailbox.of("get", SAVE)));
        String src = source(model().channel(Channel.edge(put, "app.Put.TOPIC"))
                .channel(Channel.edge(SAVE, "app.Save.TOPIC"))
                .value(Value.wire(put, false, true)).value(Value.wire(SAVE, false, true)).part(d).build());
        assertTrue(src.contains("(message, superseded) -> store.put(message, superseded), 64);"), src);
        assertTrue(src.contains("(message, superseded) -> store.get(message), 64);"), src);
    }

    /**
     * Migration plan D10: each part hearing {@code Answer} is handed only the answers addressed to it, and the wiring
     * lists those parts, so whoever shows an {@code Ask} knows which askers can hear the answer.
     */
    @Test
    void eachHearerOfAnAnswerIsHandedItsOwnAndIsListed() {
        Type answer = Type.of(ModelTest.CORE + "Answer");
        String src = source(model().channel(Channel.edge(answer, ModelTest.CORE + "Answer.TOPIC"))
                .value(Value.wire(answer, false, true))
                .part(ModelTest.listening(EDITOR, List.of(Mailbox.of("answered", answer))))
                .part(ModelTest.daemon(STORE, List.of(Mailbox.of("answered", answer))))
                .build());
        assertTrue(src.contains("editor::answered, 64, \"app.Editor\");"), src);
        assertTrue(src.contains("(message, superseded) -> store.answered(message), 64, null, java.util.Set.of("
                + "\"app.Store\"));"), src);
        assertTrue(src.contains("    public java.util.List<String> answerHearers() {\n"
                + "        return java.util.List.of(\"app.Editor\", \"app.Store\");\n    }\n"), src);
        assertFalse(source(model().part(component(EDITOR)).build()).contains("answerHearers"),
                "with no hearer, the base's empty list stands");
    }

    /** Framework migration plan D8: a profile's statement after a part is written with the part's own, its field named. */
    @Test
    void aProfilesStatementAfterAPartIsWrittenWithItsOwnAndOneAfterAPartNotBuiltIsAnError() {
        Model model = model().part(component(EDITOR)).build();
        Model.Outcome outcome = model.check();
        Generator.Result r = Generator.write(model, outcome.plan(), TARGET.after(List.of(
                new Generator.After("app.Editor", "app.Screens.show({field});"))));
        assertFalse(r.failed(), r.problems().toString());
        assertTrue(r.source().contains("        editor = new app.Editor();\n        app.Screens.show(editor);\n"),
                r.source());
        Generator.Result missing = Generator.write(model, outcome.plan(), TARGET.after(List.of(
                new Generator.After("app.Nowhere", "x();"))));
        assertTrue(missing.failed());
        assertEquals("the profile adds a statement after app.Nowhere, which the wiring does not build",
                missing.problems().get(0).message());
    }

    /**
     * A profile's member may override busGraph(), which is Wiring's and never the generator's, as the GUI's does; one
     * the generator writes itself, or two of one name, is an error.
     */
    @Test
    void aProfilesMemberMayWriteTheBusGraphButNothingTheGeneratorWrites() {
        Model model = model().part(component(EDITOR)).build();
        Model.Outcome outcome = model.check();
        Generator.Member graph = Generator.Member.returning("String", "busGraph", "\"# graph\"");
        Generator.Result r = Generator.write(model, outcome.plan(), TARGET.with(List.of(graph)));
        assertFalse(r.failed(), r.problems().toString());
        assertTrue(r.source().contains("public String busGraph() {\n        return \"# graph\";"), r.source());
        assertTrue(Generator.write(model, outcome.plan(), TARGET.with(List.of(graph, graph))).failed());
        Generator.Result topics = Generator.write(model, outcome.plan(), TARGET.with(List.of(
                Generator.Member.returning("String", "topics", "null"))));
        assertEquals("the profile adds a member topics(), which the wiring already has",
                topics.problems().get(0).message());
    }

    /** Plan §2.9.1, A4: a component's hook for a stage that fires each time is a mailbox on its inbox; once, as before. */
    @Test
    void aComponentsHookForAStageThatFiresEachTimeIsWrittenOnItsInbox() {
        Part.Component c = new Part.Component(EDITOR, Part.Component.DEFAULT_LANE, false, List.of(), List.of(),
                List.of(), List.of(), List.of(Hook.of("peer-lost", "lost", Type.of("app.Peer")),
                Hook.of("started", "open")), Set.of(), Where.named("Editor"));
        String src = source(model().part(c).build());
        assertTrue(src.contains("dev.vexelray.runtime.core.Inboxes.hook(host, \"app.Editor\", \"" + Part.Component.DEFAULT_LANE
                + "\", \"peer-lost\", app.Peer.class, editor::lost);"), src);
        assertTrue(src.contains("host.lifecycle().on(\"started\", \"app.Editor\", editor::open);"), src);
    }
}

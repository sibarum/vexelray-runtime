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

    @Test
    void aPartNarrowedToSomeModesIsBuiltUnderAnIfOnTheMode() {
        String src = source(model().part(guarded("store", STORE, Set.of("fixed"))).build());
        assertTrue(src.contains("        String mode = host.launch().mode();\n"
                + "        if (\"fixed\".equals(mode)) {\n"
                + "            store = appConfig.store();\n"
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

    @Test
    void aRecipeRunForItsEffectIsCalledAndHeldNowhere() {
        String src = source(model().part(provider("store", STORE))
                .part(provider("announce", Type.VOID, p("store", STORE))).build());
        assertTrue(src.contains("        appConfig.announce(store);\n"), src);
        assertFalse(src.contains("announce()"), src);
    }

    @Test
    void twoPartsWithOneSimpleNameGetTwoFields() {
        Part.Provider a = provider("a", Type.of("one.Store"));
        Part.Provider b = provider("b", Type.of("two.Store"));
        String src = source(model().part(a).part(b).build());
        assertTrue(src.contains("    private one.Store store;\n    private two.Store store2;\n"), src);
    }

    @Test
    void whatIsNotWrittenYetIsRefusedByName() {
        Part.Job destination = new Part.Job(Type.of("app.Sink"), Part.Job.Kind.DESTINATION, SAVE, null, List.of(),
                List.of(), List.of(), Set.of(), Where.named("Sink"));
        Model m = model().channel(Channel.edge(SAVE, "app.Save.TOPIC")).channel(Channel.state(DOC, "app.Doc.TOPIC"))
                .part(destination).part(binding(STORE, Bound.owns(DOC))).part(component(CACHE)).build();
        Generator.Result r = write(m);
        assertTrue(r.failed());
        assertEquals(2, r.problems().size(), r.problems().toString());
        assertTrue(r.problems().get(0).message().contains("does not write destinations yet"));
        assertTrue(r.problems().get(1).message().contains("bindings plan B2"));
    }
}

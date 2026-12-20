package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import dev.vexelray.runtime.testing.KioskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A flow's step played on the timeline (flows plan F4). The made-up {@link KioskProfile} hands out a timeline, so it has
 * the timeline place: a played step's motion is built and played there, and the run goes on with what it took once the
 * motion settles. Each case is compiled whole, the generated wiring included.
 */
final class PlayFlowsTest {

    @TempDir
    Path out;

    static final String IMPORTS = "package app;\nimport dev.vexelray.runtime.api.*;\nimport sibarum.atchung.*;\n"
            + "import example.kiosk.Tap;\nimport sibarum.kronometer.anim.Motion;\n";

    static final String ENTRY = IMPORTS + "@example.kiosk.Kiosk(name = \"lobby\")\npublic final class Lobby {}\n";

    static final String LIT = IMPORTS + "public record Lit(String key) {\n"
            + "    public static final Topic<Lit> TOPIC = Topic.edge(Lit.class);\n}\n";
    static final String GAUGE = IMPORTS + "@View\npublic final class Gauge {\n"
            + "    public Gauge(example.kiosk.Screen screen) {}\n}\n";

    Compiled compile(String... classes) {
        return Compilation.of(KioskProfile.with(classes)).processors(new RuntimeProcessor(new KioskProfile()))
                .in(out).run();
    }

    static String flows(String body) {
        return IMPORTS + "@Flows\npublic final class Lifting {\n"
                + "    static Flow lift() {\n        " + body + "\n    }\n"
                + "    static Motion glow(Gauge gauge, Tap tap) { return () -> {}; }\n"
                + "    static String nothing(Gauge gauge, Tap tap) { return \"\"; }\n"
                + "    static Lit lit(Tap tap) { return new Lit(tap.key()); }\n"
                + "}\n";
    }

    @Test
    void aPlayedStepIsAskedOfTheTimelineAndTheRunGoesOnWithWhatItTook() {
        Compiled c = compile(ENTRY, LIT, GAUGE,
                flows("return Flow.on(Tap.class, \"lobby.lift\")\n"
                        + "            .then(Tap.class, Flow.play(Gauge.class, Lifting::glow))\n"
                        + "            .then(Tap.class, Flow.decide(Lifting::lit))\n"
                        + "            .retrigger(Retrigger.MANY);"));
        assertTrue(c.ok(), c.toString());
        String wiring = c.generated("app/LobbyWiring.java");
        assertTrue(wiring.contains("dev.vexelray.runtime.kron.Plays.play(host.timeline(), \"app.Lifting.lift\", FLOW_0,"
                + " asked -> app.Lifting.glow(gauge, (example.kiosk.Tap) asked.request()), 64);"), wiring);
        assertTrue(wiring.contains(".then(example.kiosk.Tap.class, dev.vexelray.runtime.flow.Flow.ask(FLOW_0))\n"
                + "                .then(example.kiosk.Tap.class, dev.vexelray.runtime.flow.Flow.decide("), wiring);
    }

    @Test
    void aPlayedStepThatGivesNoMotionIsRefused() {
        Compiled c = compile(ENTRY, LIT, GAUGE,
                flows("return Flow.on(Tap.class, \"lobby.lift\").then(Tap.class, Flow.play(Gauge.class,"
                        + " Lifting::nothing)).retrigger(Retrigger.MANY);"));
        assertFalse(c.ok(), c.toString());
        assertTrue(c.toString().contains("a played step gives the motion the timeline plays"), c.toString());
    }

    @Test
    void aStepPlayedOnWhatNoViewTakesIsRefused() {
        Compiled c = compile(ENTRY, LIT, GAUGE, flows("return Flow.on(Tap.class, \"lobby.lift\").then(Tap.class,"
                + " Flow.play(Lit.class, Lifting::glow)).retrigger(Retrigger.MANY);")
                .replace("glow(Gauge gauge", "glow(Lit gauge"));
        assertFalse(c.ok(), c.toString());
        assertTrue(c.toString().contains("is played on Lit, which is no view"), c.toString());
    }
}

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
 * A view reading a bound state on a timeline (bindings plan B3). The made-up {@link KioskProfile} hands out a
 * {@code KronBridge} as its {@code timeline}, so a {@code @View} may take a {@code Timed<T>} of a state some part owns.
 * Each case is compiled whole, the generated wiring included.
 */
final class TimedViewTest {

    @TempDir
    Path out;

    static final String IMPORTS = "package app;\nimport dev.vexelray.runtime.api.*;\nimport sibarum.atchung.*;\n"
            + "import dev.vexelray.runtime.kron.Timed;\n";

    static final String ENTRY = IMPORTS + "@example.kiosk.Kiosk(name = \"lobby\")\npublic final class Lobby {}\n";

    static final String LIFT = IMPORTS + "@Bindable\npublic record Lift(double value) {\n"
            + "    public static final Topic<Lift> TOPIC = Topic.state(Lift.class);\n"
            + "    public static final Lift INITIAL = new Lift(0);\n}\n";
    /** Owns the lift the view animates. */
    static final String CAR = IMPORTS + "@Component\npublic final class Car {\n"
            + "    public Car(Owned<Lift> lift) {}\n}\n";
    static final String GAUGE = IMPORTS + "@View\npublic final class Gauge {\n"
            + "    public Gauge(example.kiosk.Screen screen, Timed<Lift> lift) {}\n}\n";

    Compiled compile(String... classes) {
        return Compilation.of(KioskProfile.with(classes)).processors(new RuntimeProcessor(new KioskProfile()))
                .in(out).run();
    }

    @Test
    void aViewTakesABoundStateAsACellOnTheProfilesTimeline() {
        Compiled c = compile(ENTRY, LIFT, CAR, GAUGE);
        assertTrue(c.ok(), c.toString());
        String wiring = c.generated("app/LobbyWiring.java");
        assertTrue(wiring.contains("var gaugeLift = dev.vexelray.runtime.kron.Timed.of(host.timeline(), app.Lift.TOPIC,"
                + " app.Lift.INITIAL);"), wiring);
        assertTrue(wiring.contains("new app.Gauge(host.screen(), gaugeLift)"), wiring);
        assertFalse(wiring.contains("gaugeBindings"), wiring);
    }

    @Test
    void aTimedStateNobodyOwnsIsRefused() {
        Compiled c = compile(ENTRY, LIFT, GAUGE);
        assertFalse(c.ok(), c.toString());
        assertTrue(c.toString().contains("Gauge reads Lift, and nothing in this runtime owns it"), c.toString());
    }

    @Test
    void aTimedIsAViewsAndAComponentTakesALive() {
        Compiled c = compile(ENTRY, LIFT, CAR, IMPORTS + "@Component\npublic final class Meter {\n"
                + "    public Meter(Timed<Lift> lift) {}\n}\n");
        assertFalse(c.ok(), c.toString());
        assertTrue(c.toString().contains("Meter takes lift, a Timed<Lift>. A Timed is a @View's"), c.toString());
    }

    @Test
    void aViewTakesNoLiveAndIsToldOfTimed() {
        Compiled c = compile(ENTRY, LIFT, CAR, IMPORTS + "@View\npublic final class Dial {\n"
                + "    public Dial(example.kiosk.Screen screen, Live<Lift> lift) {}\n}\n");
        assertFalse(c.ok(), c.toString());
        assertTrue(c.toString().contains("a view reads one on its timeline, as a Timed<Lift>"), c.toString());
    }
}

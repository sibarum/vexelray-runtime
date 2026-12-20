package dev.vexelray.runtime.architecture;

import dev.vexelray.runtime.api.Daemon;
import dev.vexelray.runtime.automation.RuntimeDriver;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.flow.Flow;
import dev.vexelray.runtime.kron.Timed;
import dev.vexelray.runtime.host.Headless;
import dev.vexelray.runtime.home.Settings;
import dev.vexelray.runtime.link.Link;
import dev.vexelray.runtime.model.Model;
import dev.vexelray.runtime.processor.HeadlessProfile;
import dev.vexelray.runtime.spi.Profile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The architecture guards of clean-slate plan §3.1, by constant pool: no GUI, engine, framework or tactroller name in
 * any runtime class, {@code -link}'s included; no elektro-Q name outside {@code -link}, which does name it; and nothing on the
 * processor path naming the runtime path. Each guard is shown red on a planted violation first.
 */
final class GuardsTest {

    /** Names no runtime class may mention: the runtime is for any executable, and the GUI is a profile of it. */
    static final List<String> NOT_IN_THE_RUNTIME = List.of("dev/vexelray/gui", "dev/vexelray/engine",
            "dev/vexelray/framework", "sibarum/tactroller", "dev/vexelray/diag");

    /** The wire is confined to {@code -link}. */
    static final List<String> NOT_OUTSIDE_LINK = List.of("sibarum/elektro", "sibarum/atchung/elektroq");

    /** The processor path never names the runtime path: a profile names its host by string. */
    static final List<String> NOT_ON_THE_PROCESSOR_PATH = List.of("dev/vexelray/runtime/core",
            "dev/vexelray/runtime/host", "sibarum/atchung");

    static final List<Class<?>> RUNTIME_MODULES = List.of(Daemon.class, Host.class, Headless.class, Model.class,
            Profile.class, HeadlessProfile.class, Settings.class, RuntimeDriver.class, Flow.class,
            Timed.class);

    /** {@code -home} is JDK only (migration plan D14): vexelray-gui-core takes it, and must not get the runtime with it. */
    static final List<String> NOT_IN_HOME = List.of("dev/vexelray/runtime/api", "dev/vexelray/runtime/core",
            "sibarum/");

    /** {@code -flow} is JDK, {@code -api} and atchung (flows plan FQ8): a flow names no host, lane or wiring of {@code -core}. */
    static final List<String> NOT_IN_FLOW = List.of("dev/vexelray/runtime/core", "dev/vexelray/runtime/host");

    /** {@code -kron} is {@code -api}, atchung and kronometer (bindings plan B3): a timeline names no host or lane either. */
    static final List<String> NOT_IN_KRON = List.of("dev/vexelray/runtime/core", "dev/vexelray/runtime/host");

    static final List<Class<?>> PROCESSOR_PATH = List.of(Model.class, Profile.class, HeadlessProfile.class);

    /** Every "class: name" in {@code modules} whose pool mentions one of {@code forbidden}. */
    static List<String> violations(List<Class<?>> modules, List<String> forbidden) {
        return violations(modules, forbidden, false);
    }

    /**
     * As above; {@code linkedOnly} counts only names the class links to (internal, slashed form), not names it spells as
     * a string constant, which is how a profile is allowed to name its host.
     */
    static List<String> violations(List<Class<?>> modules, List<String> forbidden, boolean linkedOnly) {
        List<String> found = new ArrayList<>();
        for (Class<?> m : modules) {
            for (Map.Entry<String, List<String>> e : ConstantPool.module(m).entrySet()) {
                found.addAll(violations(e.getKey(), e.getValue(), forbidden, linkedOnly));
            }
        }
        return found;
    }

    static List<String> violations(String where, List<String> pool, List<String> forbidden, boolean linkedOnly) {
        List<String> found = new ArrayList<>();
        for (String entry : pool) {
            String slashed = linkedOnly ? entry : entry.replace('.', '/');
            for (String f : forbidden) {
                if (slashed.contains(f)) {
                    found.add(where + ": " + entry);
                }
            }
        }
        return found;
    }

    /** A planted violation: what each guard must see. */
    static final class Planted {
        static final String GUI = "dev.vexelray.gui.core.Gui";
        static final String WIRE = "sibarum.elektro.queue.Conduit";
        static final String CORE_BY_NAME = "dev.vexelray.runtime.core.Host";   // allowed: named, not linked
        static final Class<?> CORE = dev.vexelray.runtime.core.Host.class;      // refused: linked
    }

    @Test
    void eachGuardSeesAPlantedViolation() {
        List<String> pool = ConstantPool.of(Planted.class);
        assertEquals(1, violations("Planted", pool, NOT_IN_THE_RUNTIME, false).size(), pool.toString());
        assertEquals(1, violations("Planted", pool, NOT_OUTSIDE_LINK, false).size(), pool.toString());
        assertEquals(1, violations("Planted", pool, NOT_ON_THE_PROCESSOR_PATH, true).size(), pool.toString());
    }

    @Test
    void noRuntimeClassNamesTheGuiTheEngineOrTheFramework() {
        List<String> v = violations(RUNTIME_MODULES, NOT_IN_THE_RUNTIME);
        assertTrue(v.isEmpty(), String.join("\n", v));
    }

    @Test
    void noRuntimeClassNamesTheWire() {
        List<String> v = violations(RUNTIME_MODULES, NOT_OUTSIDE_LINK);
        assertTrue(v.isEmpty(), String.join("\n", v));
    }

    /** {@code -link} is where the wire is, so the scan that keeps it out of everything else must see it there. */
    @Test
    void theLinkNamesTheWireAndNothingTheRuntimeMayNot() {
        assertTrue(!violations(List.of(Link.class), NOT_OUTSIDE_LINK).isEmpty(), "-link names elektro-Q");
        List<String> v = violations(List.of(Link.class), NOT_IN_THE_RUNTIME);
        assertTrue(v.isEmpty(), String.join("\n", v));
    }

    @Test
    void theProcessorPathNamesNothingOnTheRuntimePath() {
        List<String> v = violations(PROCESSOR_PATH, NOT_ON_THE_PROCESSOR_PATH, true);
        assertTrue(v.isEmpty(), String.join("\n", v));
    }

    @Test
    void theHomeNamesNothingButTheJdk() {
        // But its @Stability marks: CLASS-retained, from an optional dependency, read by tools and never loaded (M4, D14).
        List<String> v = violations(List.of(Settings.class), NOT_IN_HOME).stream()
                .filter(s -> !s.contains("dev/vexelray/runtime/api/Stability")).toList();
        assertTrue(v.isEmpty(), String.join("\n", v));
    }

    @Test
    void theFlowNamesNoHost() {
        List<String> v = violations(List.of(Flow.class), NOT_IN_FLOW);
        assertTrue(v.isEmpty(), String.join("\n", v));
    }

    @Test
    void theTimedNamesNoHost() {
        List<String> v = violations(List.of(Timed.class), NOT_IN_KRON);
        assertTrue(v.isEmpty(), String.join("\n", v));
    }

    @Test
    void theScanSeesEveryModule() {
        for (Class<?> m : RUNTIME_MODULES) {
            assertTrue(ConstantPool.module(m).size() > 0, m.getName());
        }
    }
}

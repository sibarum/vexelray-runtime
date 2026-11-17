package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.spi.Check;
import dev.vexelray.runtime.spi.HandBack;
import dev.vexelray.runtime.spi.Profile;
import dev.vexelray.runtime.spi.Root;
import dev.vexelray.runtime.spi.SettingSource;
import dev.vexelray.runtime.spi.Stage;
import dev.vexelray.runtime.spi.ViewBinding;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The built-in headless profile: a runtime whose main thread is its host's, selected by {@code @VexelRuntime}
 * (clean-slate plan §2.3, §2.4).
 *
 * <p>Two phases, {@code config} and {@code run}: a storage or listening phase is a daemon starting in order. Its roots
 * are the generic {@code Host}'s, named by string as vexelray-framework's {@code Framework} table names {@code Shell}'s,
 * and checked against the real {@code Host} and {@code Wiring} by the architecture module's table test. No view binding
 * yet (the per-request binding is designed with the knowledge engine's gateway), no stages beyond the built-in three,
 * and application code may own the main thread.
 */
public final class HeadlessProfile implements Profile {

    static final String CORE = "dev.vexelray.runtime.core.";

    @Override
    public String entry() {
        return "dev.vexelray.runtime.api.VexelRuntime";
    }

    @Override
    public List<String> phases() {
        return List.of("config", "run");
    }

    @Override
    public String wiringBase() {
        return CORE + "Wiring";
    }

    @Override
    public String phaseMethod(String phase) {
        if (!phases().contains(phase)) {
            throw new IllegalArgumentException("the headless profile has no phase '" + phase + "'");
        }
        return phase;
    }

    @Override
    public String hostType() {
        return CORE + "Host";
    }

    @Override
    public List<Root> roots() {
        return List.of(
                // The host reaches everything, so it is a value of the last phase, as Shell is of ATTACH.
                new Root(CORE + "Host", "", "run", false, true),
                new Root(CORE + "Launch", "launch", "config", false, false),
                new Root(CORE + "RuntimeInfo", "info", "config", false, false),
                // Hands no code to anyone: it publishes, and a subscriber hears it on its own lane (T7.2).
                new Root(CORE + "Timer", "timer", "config", false, true));
    }

    @Override
    public List<HandBack> handBacks() {
        return List.of();
    }

    @Override
    public Map<String, String> refused() {
        return Map.of();
    }

    @Override
    public boolean mainThreadForApplication() {
        return true;
    }

    @Override
    public SettingSource settings() {
        return SettingSource.HOST;
    }

    @Override
    public ViewBinding views() {
        return ViewBinding.NONE;
    }

    @Override
    public Set<String> trustedValues() {
        return Set.of();
    }

    @Override
    public Set<String> annotations() {
        return Set.of();
    }

    @Override
    public List<Check> checks() {
        return List.of();
    }

    @Override
    public List<String> modes() {
        return List.of("session", "fixed");
    }

    @Override
    public List<Stage> stages() {
        return List.of();
    }
}

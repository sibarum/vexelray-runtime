package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.spi.Check;
import dev.vexelray.runtime.spi.HandBack;
import dev.vexelray.runtime.spi.Profile;
import dev.vexelray.runtime.spi.Root;
import dev.vexelray.runtime.spi.SettingSource;
import dev.vexelray.runtime.spi.Stage;
import dev.vexelray.runtime.spi.ViewBinding;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Choosing the profile (clean-slate plan §2.1), and a second kind of executable fitting the SPI (§2.8). */
final class ProfilesTest {

    static final String VEXEL_RUNTIME = "dev.vexelray.runtime.api.VexelRuntime";
    static final String CLI = "example.cli.CliTool";

    /** A kind of executable that doesn't exist: one stage of its own, at a point the headless host offers. */
    static class CliProfile implements Profile {
        public String entry() {
            return CLI;
        }

        public List<String> phases() {
            return List.of("config", "run");
        }

        public String wiringBase() {
            return "dev.vexelray.runtime.core.Wiring";
        }

        public String phaseMethod(String phase) {
            return phase;
        }

        public String hostType() {
            return "dev.vexelray.runtime.host.HeadlessHost";
        }

        public List<Root> roots() {
            return new HeadlessProfile().roots();
        }

        public List<HandBack> handBacks() {
            return List.of();
        }

        public Map<String, String> refused() {
            return Map.of("java.io.Console", "a CLI tool reads its arguments, not a console, so it can be scripted");
        }

        public boolean mainThreadForApplication() {
            return true;
        }

        public SettingSource settings() {
            return SettingSource.HOST;
        }

        public ViewBinding views() {
            return ViewBinding.NONE;
        }

        public Set<String> trustedValues() {
            return Set.of();
        }

        public Set<String> annotations() {
            return Set.of("example.cli.ArgsParsed");
        }

        public List<Check> checks() {
            return List.of();
        }

        public List<String> modes() {
            return List.of("session");
        }

        public List<Stage> stages() {
            return List.of(new Stage("args-parsed", false, true, "example.cli.ArgsParsed"));
        }
    }

    @Test
    void theHeadlessProfileIsAlwaysOnThePath() {
        Profiles p = Profiles.load(getClass().getClassLoader());
        assertTrue(p.forEntry(VEXEL_RUNTIME).orElseThrow() instanceof HeadlessProfile);
    }

    @Test
    void aCompilationWithNoEntryIsALibrary() {
        assertInstanceOf(Profiles.Selected.None.class,
                Profiles.load(getClass().getClassLoader()).select(Set.of(), Map.of()));
    }

    @Test
    void theEntryChoosesTheProfile() {
        Profiles p = Profiles.of(List.of(new HeadlessProfile(), new CliProfile()));
        Profiles.Selected s = p.select(Set.of(CLI), Map.of());
        assertInstanceOf(CliProfile.class, ((Profiles.Selected.One) s).profile());
    }

    @Test
    void twoEntriesInOneCompilationAreRefusedNamingBoth() {
        Profiles p = Profiles.of(List.of(new HeadlessProfile(), new CliProfile()));
        Profiles.Selected.Refused r = (Profiles.Selected.Refused) p.select(Set.of(CLI, VEXEL_RUNTIME), Map.of());
        assertTrue(r.why().contains("CliTool") && r.why().contains("VexelRuntime"), r.why());
    }

    @Test
    void anEntryWithNoProfileOnThePathNamesTheArtifact() {
        Profiles p = Profiles.load(getClass().getClassLoader());
        String app = "dev.vexelray.framework.api.VexelApp";
        Profiles.Selected.Refused r = (Profiles.Selected.Refused) p.select(Set.of(app),
                Map.of(app, "dev.vexelray.framework:vexelray-framework-profile"));
        assertTrue(r.why().contains("vexelray-framework-profile"), r.why());
    }

    @Test
    void aProfileCannotRedeclareABuiltInStage() {
        Profile bad = new CliProfile() {
            @Override
            public List<Stage> stages() {
                return List.of(new Stage("stopping", false, true, "example.cli.Stopping"));
            }
        };
        assertThrows(IllegalStateException.class, () -> Profiles.of(List.of(bad)));
    }

    @Test
    void theHeadlessProfileGivesTheMainThreadToApplicationCode() {
        HeadlessProfile h = new HeadlessProfile();
        assertTrue(h.mainThreadForApplication());
        assertEquals(List.of("config", "run"), h.phases());
        assertEquals("host.setting(\"k\", 3)", h.settings().call("\"k\"", "3"));
    }
}

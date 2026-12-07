package dev.vexelray.runtime.host;

import dev.vexelray.runtime.core.Launch;
import dev.vexelray.runtime.core.RuntimeInfo;
import org.junit.jupiter.api.Test;
import sibarum.probe.Level;
import sibarum.probe.LogConfig;
import sibarum.probe.Logging;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Migration plan D13: a headless runtime's logging is configured at its edge, as a windowed one's is. */
final class LogsTest {

    @Test
    void theLaunchsLevelAndTheRuntimesNameConfigureTheLogAndStandardErrorIsOfferedItsFile() {
        LogConfig before = Logging.config();
        Path dir = Path.of("target", "logs-test").toAbsolutePath();
        System.setProperty("log.dir", dir.toString());
        List<Path> offered = new ArrayList<>();
        try {
            Logs.start(new RuntimeInfo("logged"), Launch.parse(new String[]{"--log=debug"}, "logged", Set.of()),
                    file -> offered.add(file) && false);
            LogConfig config = Logging.config();
            assertEquals("logged", config.app());
            assertEquals(Level.DEBUG, config.file());
            assertEquals(dir, config.dir());
            assertEquals(List.of(dir.resolve("logged-stderr-" + ProcessHandle.current().pid() + ".log")), offered);
        } finally {
            System.clearProperty("log.dir");
            Logging.configure(before);
        }
    }

    @Test
    void anAutomationSocketNamedAtLaunchIsADrivenRun() {
        assumeTrue(System.getenv("VEXELRAY_AUTOMATION") == null && System.getProperty("automation") == null,
                "this test JVM is itself an automation run");
        assertTrue(Logs.driven(Launch.parse(new String[]{"--automation=0"}, "driven", Set.of())));
        assertFalse(Logs.driven(Launch.parse(new String[0], "driven", Set.of())));
    }
}

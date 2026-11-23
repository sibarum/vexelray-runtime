package dev.vexelray.runtime.acceptance;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The greeter as a JVM program: the wiring the processor wrote, run by {@code Headless} in a process of its own. */
final class GreeterTest {

    static List<String> java(String... args) {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), Greeter.class.getName()));
        command.addAll(List.of(args));
        return command;
    }

    /** What every run prints, whatever starts it: the program's whole behaviour, end to end. */
    static void runsTheProgram(List<String> command) throws Exception {
        try (Running greeter = new Running(command)) {
            assertTrue(greeter.await("tally 1", 30), "no tally; it printed:\n" + greeter.lines());
            List<String> lines = greeter.lines();
            assertTrue(lines.contains("banner HEY"), "the session-only recipe ran: " + lines);
            assertTrue(lines.contains("shelf left,right"), "All<Piece> in its providers' order: " + lines);
            assertTrue(lines.contains("started on vexel-daemon-printer"), "the hook ran on the daemon: " + lines);
            assertTrue(lines.contains("shouted HEY!"), "the job answered the daemon: " + lines);
        }
    }

    @Test
    void theGreeterRunsOnTheJvm() throws Exception {
        runsTheProgram(java("--greeter.greeting=hey"));
    }

    @Test
    void aRecipeOnlyForTheSessionModeIsNotBuiltInTheFixedOne() throws Exception {
        try (Running greeter = new Running(java("--greeter.greeting=hey", "--mode=fixed"))) {
            assertTrue(greeter.await("tally 1", 30), "no tally; it printed:\n" + greeter.lines());
            assertFalse(greeter.lines().stream().anyMatch(l -> l.startsWith("banner")), greeter.lines().toString());
        }
    }
}

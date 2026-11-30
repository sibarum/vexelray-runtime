package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.acceptance.spawn.Spawner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The spawner as a JVM program (clean-slate plan R5b): it starts the greeter as a process of its own, from its own java,
 * class path and entry, with {@code --runtime=greeter}; feeds its journal across the link; hears its progress come back;
 * and on Ctrl+C or SIGTERM closes it first, in order, with the journal flushed: the journal the spawner's command line
 * named, a setting the greeter declares, passed on to it.
 */
final class SpawnerTest {

    @TempDir
    Path dir;

    static List<String> java() {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString()));
        command.addAll(GreeterTest.properties());
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), Spawner.class.getName()));
        return command;
    }

    @Test
    void theSpawnerRunsTheGreeterAsAChildProcess() throws Exception {
        runsTheSpawner(java(), dir);
    }

    /** What every run does, on a JVM or native: the child started from the same binary, fed, heard, and closed first. */
    static void runsTheSpawner(List<String> command, Path dir) throws Exception {
        // The greeter's setting, on the spawner's command line: passed on to the child that declares it.
        Path journal = dir.resolve("fed.journal");
        command = new ArrayList<>(command);
        command.add("--greeter.journal=" + journal);
        try (Running spawner = new Running(command, dir)) {
            String heard = spawner.awaitPrefix("spawner heard [2 lines]", 60);
            assertNotNull(heard, "the greeter's progress came back; it printed:\n" + spawner.lines());
            assertEquals("spawner heard [2 lines] on vexel-daemon-feeder", heard);
            assertTrue(spawner.await("[greeter] progress [2 lines] on vexel-daemon-printer", 10),
                    "the child's own output, marked with its name: " + spawner.lines());
            String fed = spawner.awaitPrefix("fed on vexel-daemon-feeder in ", 10);
            long parent = Long.parseLong(fed.substring(fed.lastIndexOf(' ') + 1));
            List<ProcessHandle> under = spawner.descendants().stream()
                    .filter(p -> !p.info().command().orElse("").toLowerCase(Locale.ROOT).endsWith("conhost.exe"))
                    .toList();
            assertTrue(under.stream().anyMatch(p -> p.pid() != parent && p.parent().map(ProcessHandle::pid)
                    .orElse(-1L) == parent), "the greeter is a process of the spawner's: " + under);

            int status = spawner.interrupt(60);
            assertTrue(status == 130 || status == 143, "ended by its signal: " + status + "\n" + spawner.lines());
            for (ProcessHandle p : under) {
                p.onExit().get(10, TimeUnit.SECONDS);
            }
            List<String> lines = spawner.lines();
            assertTrue(lines.contains("[greeter] stopping journal: flushed fed.journal"), lines.toString());
            assertEquals(List.of("from the spawner", "and again"), Files.readAllLines(journal),
                    "what crossed the link was written, and flushed by the child's orderly close");
        }
    }
}

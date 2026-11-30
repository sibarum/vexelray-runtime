package dev.vexelray.runtime.acceptance;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The spawner as a native binary, built by {@code -Pnative} with no reachability config: a native parent starting its
 * child from its own image with {@code --runtime=greeter}, run as the JVM program is ({@link SpawnerTest}).
 */
final class SpawnerNativeTest {

    @TempDir
    Path dir;

    @Test
    void theSpawnerRunsTheGreeterAsAChildProcessOfItsNativeBinary() throws Exception {
        String binary = System.getProperty("native.binary");
        Path path = Path.of(binary);
        if (!Files.exists(path)) {
            path = Path.of(binary + ".exe");
        }
        assertTrue(Files.exists(path), "no native image at " + binary);
        List<String> command = new ArrayList<>(List.of(path.toString()));
        command.addAll(GreeterTest.properties());
        SpawnerTest.runsTheSpawner(command, dir);
    }

    @Test
    void aSettingMovesTheGreeterIntoTheNativeSpawner() throws Exception {
        String binary = System.getProperty("native.binary");
        Path path = Files.exists(Path.of(binary)) ? Path.of(binary) : Path.of(binary + ".exe");
        List<String> command = new ArrayList<>(List.of(path.toString()));
        command.addAll(GreeterTest.properties());
        SpawnerTest.runsTheGreeterInItsJvm(command, dir);
    }
}

package dev.vexelray.runtime.acceptance;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The greeter as a native binary, built by {@code -Pnative} with no reachability config and run as the JVM program is
 * ({@link GreeterTest#runsTheProgram}): started, answering on its socket, beating, and stopped in order on a signal.
 * Run only by that profile, after the image is built.
 */
final class GreeterNativeTest {

    @TempDir
    Path dir;

    @Test
    void theGreeterRunsAsANativeBinaryAndStopsInOrderOnASignal() throws Exception {
        String binary = System.getProperty("native.binary");
        Path path = Path.of(binary);
        if (!Files.exists(path)) {
            path = Path.of(binary + ".exe");
        }
        assertTrue(Files.exists(path), "no native image at " + binary);
        Path journal = dir.resolve("greeter.journal");
        List<String> command = new ArrayList<>(List.of(path.toString()));
        command.addAll(GreeterTest.properties());
        command.addAll(List.of("--greeter.greeting=hey", "--greeter.journal=" + journal));
        GreeterTest.runsTheProgram(command, journal);
    }

    /** Q6: the native binary knows what it was built from, with no resource kept: the bill is in its wiring. */
    @Test
    void theNativeBinaryAnswersItsVersion() throws Exception {
        String binary = System.getProperty("native.binary");
        Path path = Files.exists(Path.of(binary)) ? Path.of(binary) : Path.of(binary + ".exe");
        GreeterTest.answersItsVersion(List.of(path.toString(), "--version"));
    }
}

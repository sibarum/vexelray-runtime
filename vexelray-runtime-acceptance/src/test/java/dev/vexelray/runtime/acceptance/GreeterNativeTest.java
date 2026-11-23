package dev.vexelray.runtime.acceptance;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The greeter as a native binary, built by {@code -Pnative} with no reachability config and run as the JVM program is
 * ({@link GreeterTest#runsTheProgram}). Run only by that profile, after the image is built.
 */
final class GreeterNativeTest {

    @Test
    void theGreeterRunsAsANativeBinary() throws Exception {
        String binary = System.getProperty("native.binary");
        Path path = Path.of(binary);
        if (!Files.exists(path)) {
            path = Path.of(binary + ".exe");
        }
        assertTrue(Files.exists(path), "no native image at " + binary);
        GreeterTest.runsTheProgram(List.of(path.toString(), "--greeter.greeting=hey"));
    }
}

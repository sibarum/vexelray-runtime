package dev.vexelray.runtime.testing;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * A golden-file assertion: generated text held to a file checked in beside the test, line endings aside. On a
 * difference the actual text is written under {@code target/} for a diff, and the failure says where; a change that is
 * meant is made by copying it over the golden file, so it shows in review.
 */
public final class Golden {

    private Golden() {
    }

    /**
     * Assert {@code actual} is the resource {@code name} beside {@code anchor}.
     *
     * @param what a word for which text this is, in the file the actual is written to ({@code from-model})
     */
    public static void assertMatches(Class<?> anchor, String name, String actual, String what) {
        String golden;
        try (InputStream in = anchor.getResourceAsStream(name)) {
            golden = in == null ? null : normal(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (normal(actual).equals(golden)) {
            return;
        }
        Path out = Paths.get("target", name + "." + what);
        try {
            Files.writeString(out, actual);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        fail((golden == null ? "there is no golden file " : "the text " + what + " differs from ") + name
                + "; it is in " + out.toAbsolutePath() + ". If the change is meant, copy it over the golden file");
    }

    private static String normal(String s) {
        return s.replace("\r\n", "\n");
    }
}

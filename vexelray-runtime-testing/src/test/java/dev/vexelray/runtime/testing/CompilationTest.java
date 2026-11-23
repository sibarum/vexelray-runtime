package dev.vexelray.runtime.testing;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The harness itself: files named as javac wants them, and a diagnostic read back at its line. */
final class CompilationTest {

    @TempDir
    Path dir;

    @Test
    void aSourceIsFiledByItsPackageAndFirstType() {
        assertEquals("app/Panel.java", Compilation.file("package app;\n\npublic final class Panel {}"));
        assertEquals("Bare.java", Compilation.file("record Bare(int x) {}"));
        assertEquals("a/b/Marker.java", Compilation.file("package a.b; public @interface Marker {}"));
    }

    @Test
    void anErrorIsReadBackAtItsLine() {
        Compilation.Compiled c = Compilation.of("package app;\npublic final class Broken {\n    int x = \"no\";\n}\n")
                .processors().in(dir).run();
        assertFalse(c.ok());
        c.errorAt("incompatible types", "int x");
        assertThrows(AssertionError.class, () -> c.errorAt("incompatible types", "class Broken"));
    }

    @Test
    void aCleanCompilationWritesItsClasses() {
        Compilation.Compiled c = Compilation.of("package app;\npublic final class Fine {}\n").processors().in(dir).run();
        assertTrue(c.ok(), c.toString());
        assertTrue(c.classes().resolve("app/Fine.class").toFile().exists());
    }

    @Test
    void aGoldenFileThatDiffersFailsAndSaysWhere() {
        Golden.assertMatches(CompilationTest.class, "golden.txt", "one\r\ntwo\n", "same");
        AssertionError e = assertThrows(AssertionError.class,
                () -> Golden.assertMatches(CompilationTest.class, "golden.txt", "one\nthree\n", "test"));
        assertTrue(e.getMessage().contains("golden.txt.test"), e.getMessage());
    }
}

package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import dev.vexelray.runtime.testing.KioskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a profile with views can do through the SPI, shown with the made-up {@link KioskProfile} (framework migration
 * plan M1): its entry's own members reach it (D4), it adds members to the wiring (D3), and its views are written and
 * given their mail through its drainer (D5). Each compiled whole, the generated wiring included.
 */
final class KioskTest {

    @TempDir
    Path out;

    Compiled compile(String... classes) {
        return Compilation.of(KioskProfile.with(classes)).processors(new RuntimeProcessor(new KioskProfile())).in(out)
                .run();
    }

    static final String IMPORTS = "package app;\nimport dev.vexelray.runtime.api.*;\nimport sibarum.atchung.*;\n";

    static final String NOTE = IMPORTS + "public record Note(String text) {\n"
            + "    public static final Topic<Note> TOPIC = Topic.edge(Note.class);\n}\n";

    @Test
    void theEntrysOwnMembersReachTheProfileWhichWritesThemIntoTheWiring() {
        Compiled c = compile(IMPORTS + "@example.kiosk.Kiosk(name = \"lobby\", title = \"The \\\"Lobby\\\"\","
                + " fullScreen = true)\npublic final class Lobby {}\n");
        assertTrue(c.ok(), c.toString());
        String src = c.generated("app/LobbyWiring.java");
        assertTrue(src.contains("    @Override\n    public String title() {\n        return \"The \\\"Lobby\\\"\";\n"
                + "    }\n"), src);
        assertTrue(src.contains("    public boolean fullScreen() {\n        return true;\n    }\n"), src);
    }

    @Test
    void aDefaultMemberIsReadToo() {
        Compiled c = compile(IMPORTS + "@example.kiosk.Kiosk(name = \"lobby\")\npublic final class Lobby {}\n");
        assertTrue(c.ok(), c.toString());
        String src = c.generated("app/LobbyWiring.java");
        assertTrue(src.contains("return \"Kiosk\";"), src);
        assertFalse(src.contains("fullScreen()"), "fullScreen is written only when true: " + src);
    }

    @Test
    void aMemberNamedLikeAPartsFieldMovesTheFieldNotTheMember() {
        Compiled c = compile(IMPORTS + "@example.kiosk.Kiosk(name = \"lobby\")\npublic final class Lobby {}\n",
                IMPORTS + "@Component\npublic final class Title {\n    public Title() {}\n}\n");
        assertTrue(c.ok(), c.toString());
        String src = c.generated("app/LobbyWiring.java");
        assertTrue(src.contains("title2 = new app.Title();"), src);
    }

    @Test
    void aViewIsBuiltFromTheDriversPhaseTakesTheScreenAndGetsItsMailThroughTheDrainer() {
        Compiled c = compile(IMPORTS + "@example.kiosk.Kiosk(name = \"lobby\")\npublic final class Lobby {}\n", NOTE,
                IMPORTS + "@View\npublic final class Board {\n"
                        + "    public Board(example.kiosk.Screen screen) {}\n"
                        + "    @Subscribe public void shown(Note note) {}\n}\n");
        assertTrue(c.ok(), c.toString());
        String src = c.generated("app/LobbyWiring.java");
        assertTrue(src.contains("    public void screen(example.kiosk.KioskHost host) {\n"
                + "        board = new app.Board(host.screen());\n"
                + "        example.kiosk.Screens.mailbox(host, \"app.Board#shown\", app.Note.TOPIC, board::shown, 64);\n"),
                src);
    }

    // --- painters: a profile's annotation, its check reading bodies, and its statements after a part (D8, D9) ---

    static final String LOBBY = IMPORTS + "@example.kiosk.Kiosk(name = \"lobby\")\npublic final class Lobby {}\n";

    static String board(String body) {
        return IMPORTS + "@View\npublic final class Board {\n"
                + "    public String state = \"\";\n"
                + "    public Board(example.kiosk.Screen screen) {}\n"
                + "    @Subscribe public void shown(Note note) { state = note.text(); }\n"
                + "    @example.kiosk.Paint public static void paint(String state, example.kiosk.Canvas canvas) {\n"
                + body
                + "    }\n}\n";
    }

    Compiled painting(String... classes) {
        return Compilation.of(KioskProfile.with(classes)).processors(new RuntimeProcessor(new PaintingKiosk())).in(out)
                .run();
    }

    List<String> errors(Compiled c) {
        return c.errors().stream().map(d -> d.getMessage(Locale.ROOT)).toList();
    }

    @Test
    void aPainterIsHandedToTheScreenOnceItsViewIsBuiltWithTheViewsState() {
        Compiled c = painting(LOBBY, NOTE, board("        canvas.text(state);\n"));
        assertTrue(c.ok(), c.toString());
        String src = c.generated("app/LobbyWiring.java");
        assertTrue(src.contains("        example.kiosk.Screens.mailbox(host, \"app.Board#shown\", app.Note.TOPIC,"
                + " board::shown, 64);\n"
                + "        example.kiosk.Screens.paint(host, canvas -> app.Board.paint(board.state, canvas));\n"), src);
    }

    @Test
    void aPaintersBodyIsReadByTheProfilesFrameRules() {
        Compiled c = painting(LOBBY, NOTE, board("        canvas.text(\"at \" + state + \"!\");\n"
                + "        canvas.text(new StringBuilder().toString());\n"
                + "        java.util.logging.Logger.getGlobal().info(state);\n"
                + "        canvas.fill((int) System.nanoTime());\n"
                + "        canvas.text(String.format(\"%s\", state));\n"));
        assertFalse(c.ok(), c.toString());
        List<String> errors = errors(c);
        assertEquals(6, errors.size(), c.toString());
        assertTrue(errors.stream().anyMatch(e -> e.startsWith("@Paint Board.paint builds a string, which allocates in"
                + " every frame")), c.toString());
        assertTrue(errors.stream().anyMatch(e -> e.contains("allocates in every frame")
                && e.contains("build it in the view's @Subscribe method")), c.toString());
        // Logger.getGlobal and Logger.info: both a logger's.
        assertTrue(errors.stream().anyMatch(e -> e.contains("calls Logger.info, a logger's, and a body run in every frame logs nothing")),
                c.toString());
        assertTrue(errors.stream().anyMatch(e -> e.contains("calls System.nanoTime. A painter is handed its time")),
                c.toString());
        assertTrue(errors.stream().anyMatch(e -> e.contains("calls String.format with varargs")), c.toString());
    }

    @Test
    void aConstantStringAndAPlainCallAreNotRefused() {
        Compiled c = painting(LOBBY, NOTE, board("        canvas.text(\"a\" + \"b\");\n"
                + "        canvas.fill(state.length());\n"));
        assertTrue(c.ok(), c.toString());
    }

    @Test
    void aPainterOffAViewIsTheChecksErrorAndNothingIsRegistered() {
        Compiled c = painting(LOBBY, IMPORTS + "public final class Loose {\n"
                + "    @example.kiosk.Paint public static void paint(String s, example.kiosk.Canvas c) {}\n}\n");
        assertFalse(c.ok(), c.toString());
        assertEquals(List.of("@Paint Loose.paint is not on a @View: a painter draws a view's state"), errors(c));
    }

    @Test
    void theKiosksAnnotationUnderAnotherProfileIsAnError() {
        Compiled c = Compilation.of(KioskProfile.with(IMPORTS + "@VexelRuntime(name = \"tool\")\npublic final class Tool {}\n",
                IMPORTS + "@Component\npublic final class Part {\n    public Part() {}\n"
                        + "    @example.kiosk.Paint public static void paint(String s, example.kiosk.Canvas c) {}\n}\n"))
                .processors(new RuntimeProcessor(new PaintingKiosk())).in(out).run();
        assertFalse(c.ok(), c.toString());
        assertEquals(1, c.errors().size(), c.toString());
        assertTrue(errors(c).get(0).startsWith("@Paint belongs to the profile of @Kiosk, and this compilation runs"
                + " @VexelRuntime's"), c.toString());
    }

    /**
     * A profile's trust (clean-slate plan §1.4): a trusted value is accepted everywhere, a trusted handle only where a
     * value crosses, so a payload may carry both and a provided handle is still refused (T2.6).
     */
    @Test
    void aTrustedValueIsSharedAnywhereAndATrustedHandleOnlyAcross() {
        KioskProfile trusting = new KioskProfile() {
            @Override
            public java.util.Set<String> trustedValues() {
                return java.util.Set.of("app.Colour");
            }

            @Override
            public java.util.Set<String> trustedHandles() {
                return java.util.Set.of("app.Ring");
            }
        };
        String colour = IMPORTS + "public interface Colour {}\n";
        String ring = IMPORTS + "public final class Ring {\n    public int at;\n}\n";
        String note = IMPORTS + "public record Note(Ring ring, Colour colour) {\n"
                + "    public static final Topic<Note> TOPIC = Topic.edge(Note.class);\n}\n";
        String hears = IMPORTS + "@Component\npublic final class Hears {\n    public Hears(Colour colour) {}\n"
                + "    @Subscribe public void heard(Note n) {}\n}\n";
        String config = IMPORTS + "@Configuration\npublic final class Config {\n"
                + "    @Provides public Colour colour() { return new Colour() {}; }\n"
                + "    @Provides public Ring ring() { return new Ring(); }\n}\n";
        Compiled ok = Compilation.of(KioskProfile.with(LOBBY, colour, ring, note, hears, config))
                .processors(new RuntimeProcessor(trusting)).in(out).run();
        assertTrue(ok.ok(), ok.toString());
        String holds = IMPORTS + "@Component\npublic final class Holds {\n    public Holds(Ring ring) {}\n}\n";
        Compiled refused = Compilation.of(KioskProfile.with(LOBBY, colour, ring, note, hears, config, holds))
                .processors(new RuntimeProcessor(trusting)).in(out.resolve("refused")).run();
        assertTrue(errors(refused).stream().anyMatch(e -> e.startsWith("T2.6: Holds takes ring")), refused.toString());
        Compiled untrusted = Compilation.of(KioskProfile.with(LOBBY, colour, ring, note, hears, config))
                .processors(new RuntimeProcessor(new KioskProfile())).in(out.resolve("untrusted")).run();
        assertTrue(errors(untrusted).stream().anyMatch(e -> e.startsWith("T2.4: Hears.heard() receives Note")),
                untrusted.toString());
    }
}

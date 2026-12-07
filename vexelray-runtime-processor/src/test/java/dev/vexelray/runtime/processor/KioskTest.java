package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import dev.vexelray.runtime.testing.KioskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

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
}

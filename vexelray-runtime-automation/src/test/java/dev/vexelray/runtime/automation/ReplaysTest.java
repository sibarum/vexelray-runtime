package dev.vexelray.runtime.automation;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a host that knows no {@code Host} of the runtime's declares for {@code replay}: the GUI's shell, until M2. */
class ReplaysTest {

    @AfterEach
    void forget() {
        Replays.clear();
    }

    @Test
    void replayIsAnsweredByWhatTheProgramDeclared() {
        assertTrue(Replays.answer().startsWith("err replay: this program declares no replay"));
        Replays.declare(() -> "ok replay ticks=3 sends=5 differ=0");
        assertEquals("ok replay ticks=3 sends=5 differ=0", Replays.answer());
    }
}

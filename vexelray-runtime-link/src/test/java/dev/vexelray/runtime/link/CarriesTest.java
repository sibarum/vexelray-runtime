package dev.vexelray.runtime.link;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The accept end's judgment of a peer's carried topics (clean-slate plan Q23): by name, direction and schema. */
final class CarriesTest {

    private static Carries.Line line(String dir, String topic, int minor, String compat, long fingerprint) {
        return new Carries.Line(dir, topic, "s." + topic, 7, 1, minor, compat, fingerprint);
    }

    private static String judge(List<Carries.Line> theirs, List<Carries.Line> ours) {
        return Carries.judge("clients", "peer", theirs, ours, new HashSet<>());
    }

    @Test
    void writtenAndReadBack() {
        List<Carries.Line> lines = List.of(line("up", "a.Ask", 0, "STRICT", -5), line("down", "a.Reply", 2, "FULL", 9));
        assertEquals(lines, Carries.read(Carries.write(lines)));
        assertNull(Carries.read("sideways a b c d e f g"));
    }

    @Test
    void aPeerMayHearLessAndIsSentOnlyWhatItHears() {
        List<Carries.Line> ours = List.of(line("up", "Ask", 0, "STRICT", 1), line("down", "Reply", 0, "STRICT", 2),
                line("down", "News", 0, "STRICT", 3));
        Set<String> hears = new HashSet<>();
        assertNull(Carries.judge("clients", "peer", List.of(line("down", "Reply", 0, "STRICT", 2)), ours, hears));
        assertEquals(Set.of("Reply"), hears);
    }

    @Test
    void eachMismatchNamesItsTopic() {
        List<Carries.Line> ours = List.of(line("up", "Ask", 0, "STRICT", 1));
        assertTrue(judge(List.of(line("up", "Other", 0, "STRICT", 1)), ours).startsWith("Other: "));
        assertTrue(judge(List.of(line("down", "Ask", 0, "STRICT", 1)), ours).contains("carries it down"));
        assertTrue(judge(List.of(line("up", "Ask", 0, "STRICT", 2)), ours).contains("without a new minor"));
        assertTrue(judge(List.of(line("up", "Ask", 0, "FULL", 1)), ours).contains("STRICT"));
        assertTrue(judge(List.of(new Carries.Line("up", "Ask", "s.Ask", 7, 2, 0, "STRICT", 1)), ours)
                .contains("major"));
        assertTrue(judge(null, ours).contains("hello"));
    }

    @Test
    void aTopicBothWaysIsMatchedEachWay() {
        List<Carries.Line> both = List.of(line("up", "Tell", 0, "STRICT", 1), line("down", "Tell", 0, "STRICT", 1));
        Set<String> hears = new HashSet<>();
        assertNull(Carries.judge("above", "peer", both, both, hears));
        assertEquals(Set.of("Tell"), hears);
        assertTrue(judge(both, List.of(line("up", "Tell", 0, "STRICT", 1))).contains("carries it down"),
                "an end that only hears it refuses one that would hear it too");
        assertNull(judge(List.of(line("up", "Tell", 0, "STRICT", 1)), both), "a peer may carry less");
    }

    @Test
    void anotherMinorIsReadAsItsCompatibilitySays() {
        // up: the peer writes, this end reads.
        assertTrue(judge(List.of(line("up", "Ask", 1, "STRICT", 9)), List.of(line("up", "Ask", 0, "STRICT", 1)))
                .contains("does not read"));
        assertNull(judge(List.of(line("up", "Ask", 0, "BACKWARD", 1)), List.of(line("up", "Ask", 1, "BACKWARD", 9))),
                "a newer BACKWARD reader reads an older writer");
        assertTrue(judge(List.of(line("up", "Ask", 1, "BACKWARD", 9)), List.of(line("up", "Ask", 0, "BACKWARD", 1)))
                .contains("does not read"), "an older BACKWARD reader does not read a newer writer");
        assertNull(judge(List.of(line("up", "Ask", 1, "FULL", 9)), List.of(line("up", "Ask", 0, "FULL", 1))));
        // down: this end writes, the peer reads.
        assertNull(judge(List.of(line("down", "R", 1, "BACKWARD", 9)), List.of(line("down", "R", 0, "BACKWARD", 1))),
                "a newer peer reads this end's older writes");
    }
}

package dev.vexelray.runtime.automation;

import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Launch;
import dev.vexelray.runtime.core.RuntimeInfo;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code help <verb>} and {@code help --schema} (flight-recorder.md §5, *Describing itself*), read from the help lines
 * of the commands served: here the runtime's own.
 */
class SchemaTest {

    private final Commands verbs = new RuntimeCommands(
            new Host(Launch.parse(new String[0], "schema", Set.of()), new RuntimeInfo("schema"), status -> { }),
            null, null);

    @Test
    void everyVerbHelpListsIsInTheSchemaWithWhatItDoesAndNeeds() {
        Map<String, Schema.Verb> schema = Schema.verbs(verbs);
        for (String verb : List.of("settle", "replay", "bus", "log", "mark", "stop", "hear", "heard", "await",
                "unhear", "hand", "hello", "help")) {
            assertTrue(schema.containsKey(verb), verb + " is missing from " + schema.keySet());
        }
        assertTrue(schema.get("stop").acts());
        assertEquals(Capability.CONTROL, schema.get("stop").needs());
        assertFalse(schema.get("settle").acts());
        assertTrue(schema.get("replay").acts());
        assertEquals(Capability.DIAGNOSTICS, schema.get("replay").needs());
        assertEquals(Capability.DIAGNOSTICS, schema.get("log").needs());
        assertEquals(Capability.CONTROL, schema.get("hear").needs());
        assertTrue(schema.get("hand").acts());
        assertEquals(List.of("hear", "hear <topic> [key]"), schema.get("hear").forms());
        assertTrue(schema.get("hello").fields().contains("protocol"));
    }

    @Test
    void theSchemaIsOneJsonObjectPerVerb() {
        String reply = Schema.answer("--schema", verbs);
        String[] lines = reply.split("\n");
        assertTrue(lines[0].startsWith("ok verbs=" + (lines.length - 1) + " format=jsonl"), lines[0]);
        for (int i = 1; i < lines.length; i++) {
            assertTrue(lines[i].startsWith("{\"verb\":\"") && lines[i].endsWith("\"}"), lines[i]);
            assertTrue(lines[i].contains("\"does\":\"") && lines[i].contains("\"needs\":\""), lines[i]);
        }
    }

    @Test
    void oneVerbIsDescribedInFull() {
        String reply = Schema.answer("settle", verbs);
        assertTrue(reply.startsWith("ok verb=settle does=reads needs=control reply=text"), reply);
        assertTrue(reply.contains("\nform    settle"), reply);
        assertTrue(reply.contains("every job finished"), reply);
        assertTrue(Schema.answer("nonsense", verbs).startsWith("err no verb 'nonsense'"));
    }
}

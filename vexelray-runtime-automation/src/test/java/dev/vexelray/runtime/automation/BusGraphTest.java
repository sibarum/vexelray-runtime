package dev.vexelray.runtime.automation;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The declared bus graph (vexelray-inspector docs/bus-graph.md): refused at the door unless it is version 2, and
 * answered by {@code bus graph} line for line, or with the reason there is none.
 */
class BusGraphTest {

    static final String GRAPH = String.join("\n",
            "# vexelray bus graph 2",
            "part component dev.example.Worker lane=worker",
            "part sender dev.example.Ui lane=-",
            "hears dev.example.Worker#onJob topic=dev.example.Job by=mailbox capacity=8",
            "sends dev.example.Ui topic=dev.example.Job",
            "topic dev.example.Job kind=edge") + "\n";

    @AfterEach
    void forget() {
        BusGraph.clear();
    }

    @Test
    void nothingDeclaredMeansNone() {
        assertEquals(Optional.empty(), BusGraph.text());
        assertTrue(BusGraph.answer().startsWith("err no bus graph: "), BusGraph.answer());
    }

    @Test
    void aVersionTwoGraphIsKeptAsGivenWithoutItsTrailingLineEnd() {
        BusGraph.declare(GRAPH);
        assertEquals(Optional.of(GRAPH.stripTrailing()), BusGraph.text());
        assertEquals(6, BusGraph.lines().size());
    }

    @Test
    void anythingButVersionTwoIsRefusedWhenDeclared() {
        for (String bad : new String[]{null, "", "component dev.example.Worker lane=worker\n",
                "# vexelray bus graph 1\ncomponent dev.example.Worker lane=worker\n", "# vexelray bus graph 2\r\n",
                "# vexelray bus graph 2\n.\n"}) {
            assertThrows(IllegalArgumentException.class, () -> BusGraph.declare(bad), String.valueOf(bad));
        }
        assertEquals(Optional.empty(), BusGraph.text(), "a refused graph leaves none declared");
    }
}

package dev.vexelray.runtime.automation;

import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Launch;
import dev.vexelray.runtime.core.RuntimeInfo;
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
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The verbs with no window in them (framework migration plan MQ5), over a {@link Host} with nothing built: what each
 * needs, the bus the wiring declares, the log, and a stop that closes the runtime and still answers.
 */
class RuntimeCommandsTest {

    private final Host host = new Host(Launch.parse(new String[0], "greeter", Set.of()), new RuntimeInfo("greeter"),
            status -> { });
    private final List<AutoCloseable> closing = new ArrayList<>();

    @AfterEach
    void close() throws Exception {
        for (AutoCloseable c : closing) {
            c.close();
        }
        host.close();
    }

    private RuntimeCommands verbs(String graph) {
        RuntimeCommands v = graph == null ? new RuntimeCommands(host, null, null)
                : new RuntimeCommands(host, graph, List.of(HearingTest.SAVED, HearingTest.STATUS, HearingTest.OPENED,
                        HearingTest.OTHER_OPENED));
        closing.add(v);
        return v;
    }

    @Test
    void theLogTheTimelineTheReplayAndTheGraphAreDiagnosticsAndOnlyStopDrives() {
        RuntimeCommands v = verbs(null);
        for (String line : List.of("log debug", "mark tried it", "replay", "bus graph")) {
            assertEquals(Capability.DIAGNOSTICS, v.needs(line), line);
            assertFalse(v.drives(line), line);
        }
        for (String line : List.of("settle", "hear Saved", "heard Saved", "await heard Saved", "unhear")) {
            assertEquals(Capability.CONTROL, v.needs(line), line);
            assertFalse(v.drives(line), line);
        }
        assertEquals(Capability.CONTROL, v.needs("stop"));
        assertTrue(v.drives("stop"));
        assertTrue(v.drives("STOP 3"));
    }

    @Test
    void aHandWrittenWiringDeclaresNothingToHearAndNoGraph() {
        RuntimeCommands v = verbs(null);
        assertTrue(v.command("hear Saved").startsWith("err hear: this program declares no topics to hear"),
                v.command("hear Saved"));
        assertTrue(v.command("await heard Saved").startsWith("err await: this program declares no topics"));
        assertTrue(v.command("bus graph").startsWith("err no bus graph: "), v.command("bus graph"));
        assertTrue(domain(v).contains(" bus.hear=no ") && domain(v).contains(" bus.graph=no "), domain(v));
    }

    @Test
    void theDeclaredGraphIsReadAndItsTopicsHeardOnTheRuntimesBus() {
        RuntimeCommands v = verbs(HearingTest.GRAPH);
        assertEquals("ok bus graph lines=8\n" + HearingTest.GRAPH.stripTrailing(), v.command("bus graph"));
        assertEquals(v.command("bus graph"), v.command("BUS Graph"));
        assertTrue(v.command("bus tap").startsWith("err bus takes graph"));
        assertTrue(domain(v).contains(" bus.hear=yes ") && domain(v).contains(" bus.graph=yes "), domain(v));
        assertTrue(v.command("hear Saved").startsWith("ok hearing "), v.command("hear Saved"));
        host.bus().publish(HearingTest.SAVED, new HearingTest.Saved("a.txt"));
        assertEquals("ok Saved[path=a.txt]", v.session().command("await heard Saved a.txt"),
                "what one connection hears, another reads: the bus is the runtime's");
    }

    /** The runtime's generator writes the topics and not yet the graph: a topic is heard by its constant's name. */
    @Test
    void aWiringWithTopicsAndNoGraphIsHeardByItsTopicsAndSaysItHasNoGraph() {
        RuntimeCommands v = new RuntimeCommands(host, null, List.of(HearingTest.SAVED, HearingTest.STATUS));
        closing.add(v);
        assertTrue(v.command("bus graph").startsWith("err no bus graph: "), v.command("bus graph"));
        assertTrue(domain(v).contains(" bus.hear=yes ") && domain(v).contains(" bus.graph=no "), domain(v));
        assertTrue(v.command("hear Status main").startsWith("ok hearing "), v.command("hear Status main"));
        host.bus().publish(HearingTest.STATUS, new HearingTest.Status("main", "saved"));
        assertEquals("ok Status[window=main, text=saved]", v.command("await heard Status saved"));
        assertEquals("# vexelray bus graph 2\ntopic " + HearingTest.SAVED.name() + " kind=edge\ntopic "
                + HearingTest.STATUS.name() + " kind=edge keyed\n",
                RuntimeCommands.topicsOnly(List.of(HearingTest.SAVED, HearingTest.STATUS)));
    }

    @Test
    void aRuntimeThatOwesNothingIsSettled() {
        assertEquals("ok", verbs(null).command("settle"));
    }

    @Test
    void replayIsTheHostsAndSaysWhenTheRunKeptNoRecording() {
        String reply = verbs(null).command("replay");
        assertTrue(reply.startsWith("err replay"), reply);
    }

    @Test
    void theLogSaysWhatIsInForceAndALevelChangesItForThisRun() {
        RuntimeCommands v = verbs(null);
        assertTrue(v.command("log").startsWith("ok mode="), v.command("log"));
        assertTrue(v.command("log runtime.automation.test debug").contains("runtime.automation.test"),
                v.command("log"));
        assertEquals("err 'loud' is not a level (trace, debug, info, warn, error, off)", v.command("log loud"));
        assertEquals("err log takes a level, or a logger and a level", v.command("log a b c"));
        assertEquals("ok", v.command("mark a note"));
    }

    @Test
    void stopClosesTheRuntimeWithTheStatusAsked() throws Exception {
        RuntimeCommands v = verbs(null);
        assertEquals("err stop takes an exit status, or nothing", v.command("stop soon"));
        assertEquals("ok stopping status=4", v.command("stop 4"));
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!host.closed() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(host.closed());
        assertEquals(4, host.stopStatus());
        assertEquals("ok already closing", v.command("stop"));
    }

    @Test
    void overTheSocketHelloSaysWhatRuntimeThisIsAndStopIsAnsweredBeforeTheClose() throws Exception {
        try (AutomationServer server = AutomationServer.start(verbs(null), 0, "greeter", null);
             Socket s = new Socket(InetAddress.getLoopbackAddress(), server.port())) {
            s.setSoTimeout(5_000);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            PrintWriter out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8));
            List<String> hello = ask(in, out, "hello");
            assertTrue(hello.getFirst().startsWith("ok protocol=" + AutomationServer.PROTOCOL + " app=greeter "),
                    hello.getFirst());
            assertTrue(hello.contains("runtime greeter replayable=no owes=nothing"), hello.toString());
            List<String> help = ask(in, out, "help");
            assertTrue(help.stream().anyMatch(l -> l.startsWith("stop [status]")), help.toString());
            assertEquals(List.of("ok stopping"), ask(in, out, "stop"));
            assertEquals(List.of("ok released"), ask(in, out, "hand release"), "stop took the hand");
        }
    }

    private static String domain(RuntimeCommands v) {
        return v.describe().stream().filter(l -> l.startsWith("domain ")).findFirst().orElseThrow();
    }

    private static List<String> ask(BufferedReader in, PrintWriter out, String line) throws Exception {
        out.println(line);
        out.flush();
        List<String> reply = new ArrayList<>();
        for (String l; (l = in.readLine()) != null && !l.equals("."); ) {
            reply.add(l);
        }
        return reply;
    }
}

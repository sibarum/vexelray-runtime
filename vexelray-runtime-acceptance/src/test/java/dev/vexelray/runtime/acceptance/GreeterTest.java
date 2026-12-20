package dev.vexelray.runtime.acceptance;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The greeter as a JVM program: the wiring the processor wrote, run by {@code Headless} in a process of its own, from
 * its start to its close on a signal (clean-slate plan R3, R4).
 */
final class GreeterTest {

    @TempDir
    Path dir;

    /**
     * The settings every run is given: the heartbeat every 200 ms, so a short run sees it, and the console at INFO, where
     * the heartbeat is logged. A native binary is a release run to probe's logging, whose console shows WARN and above.
     */
    static List<String> properties() {
        return List.of("-Dvexelray.watchdog.heartbeat=200ms", "-Dlog.console=info");
    }

    static List<String> java(String... args) {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString()));
        command.addAll(properties());
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), Greeter.class.getName()));
        command.addAll(List.of(args));
        return command;
    }

    /**
     * What every run does, whatever starts it: the program's whole behaviour, end to end. It starts its daemons in
     * order, answers on its socket, carries what the journal wrote down its binding chain, logs the watchdog's heartbeat, and on a signal runs the stopping hooks in reverse
     * order of the started ones, the journal flushing what the socket was told.
     */
    static void runsTheProgram(List<String> command, Path journal) throws Exception {
        try (Running greeter = new Running(command)) {
            assertTrue(greeter.await("tally 1", 30), "no tally; it printed:\n" + greeter.lines());
            List<String> lines = greeter.lines();
            assertTrue(lines.contains("banner HEY"), "the session-only recipe ran: " + lines);
            assertTrue(lines.contains("shelf left,right"), "All<Piece> in its providers' order: " + lines);
            assertTrue(lines.contains("started on vexel-daemon-printer"), "the hook ran on the daemon: " + lines);
            assertTrue(lines.contains("shouted HEY!"), "the job answered the daemon: " + lines);
            assertTrue(lines.contains("started journal on vexel-daemon-journal"), lines.toString());
            assertTrue(lines.contains("started listener on vexel-daemon-listener"), lines.toString());

            int port = Integer.parseInt(greeter.awaitPrefix("listening on ", 10).substring("listening on ".length()));
            try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port);
                 BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(),
                         StandardCharsets.UTF_8));
                 PrintWriter out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8)) {
                assertEquals("journal " + journal.getFileName(), in.readLine(), "built from the journal's file");
                out.println("first");
                assertEquals("ok first", in.readLine());
                out.println("second");
                assertEquals("ok second", in.readLine());
            }
            // The binding chain (bindings plan B2): the journal owns Written, the meter derives Level on the logic lane,
            // the printer derives Progress on its own thread and shows it, never its initial value (BQ9).
            assertTrue(greeter.await("progress [2 lines] on vexel-daemon-printer", 10),
                    "the chain reached the printer; it printed:\n" + greeter.lines());
            assertFalse(greeter.lines().stream().anyMatch(l -> l.startsWith("progress [0 lines]")),
                    greeter.lines().toString());
            // The flow (flows plan F2): each line shouted by the job and counted where Echoes is owned, its runs in
            // turn. Its job's reply is on the flow's own topic, so neither the printer nor the counter hears it.
            assertTrue(greeter.await("echoed 2 SECOND!", 10), "the flow ran twice; it printed:\n" + greeter.lines());
            assertFalse(greeter.lines().stream().anyMatch(l -> l.equals("shouted FIRST!") || l.equals("tally 2")),
                    "the flow's job reply reached a part: " + greeter.lines());
            String beat = greeter.awaitContaining("heartbeat: nothing stalled", 10);
            assertTrue(beat != null, "no heartbeat; it printed:\n" + greeter.lines());

            int status = greeter.interrupt(30);
            // What a JVM ends with on a signal: 128 + SIGINT (Ctrl+C) or + SIGTERM. An orderly close, not a halt (1).
            assertTrue(status == 130 || status == 143, "ended by its signal: " + status);
            lines = greeter.lines();
            List<String> started = order(lines, "started ");
            List<String> stopping = order(lines, "stopping");
            assertEquals(3, started.size(), "every daemon started: " + lines);
            assertEquals(started.reversed(), stopping, "stopping in reverse of starting: " + lines);
            assertEquals(List.of("first", "second"), Files.readAllLines(journal),
                    "the journal flushed what it was told before it stopped");
        }
    }

    /**
     * Framework migration plan MQ5, on the JVM: launched {@code --automation=0}, the greeter prints the port
     * {@code ottermate --launch} reads, and its socket answers the runtime's verbs: {@code hello} says what runtime this
     * is, {@code log} what logging is in force, {@code hear} and {@code await heard} read a message its journal sends,
     * {@code settle} waits for it to owe nothing, {@code replay} runs its logic again with no difference, and
     * {@code stop} closes it in order and ends the process with 0, as a signal would but with no signal.
     */
    static void isDrivenOverItsSocket(List<String> command, Path journal) throws Exception {
        try (Running greeter = new Running(command)) {
            String announced = greeter.awaitPrefix("automation: localhost:", 30);
            assertTrue(announced != null, "no automation line; it printed:\n" + greeter.lines());
            int automation = Integer.parseInt(announced.substring("automation: localhost:".length()).split(" ")[0]);
            assertTrue(greeter.await("tally 1", 30), "no tally; it printed:\n" + greeter.lines());
            int listener = Integer.parseInt(greeter.awaitPrefix("listening on ", 10).substring("listening on ".length()));
            try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), automation);
                 BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(),
                         StandardCharsets.UTF_8));
                 PrintWriter out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8)) {
                socket.setSoTimeout(30_000);
                List<String> hello = ask(in, out, "hello");
                assertTrue(hello.getFirst().startsWith("ok protocol=") && hello.getFirst().contains(" app=greeter "),
                        hello.toString());
                assertTrue(hello.stream().anyMatch(l -> l.startsWith("runtime greeter replayable=yes")),
                        hello.toString());
                assertTrue(ask(in, out, "log").getFirst().startsWith("ok mode=AUTOMATION"), "a driven run");
                assertTrue(ask(in, out, "bus graph").getFirst().startsWith("err no bus graph: "),
                        "the runtime's generator writes the topics and not yet the graph");
                assertTrue(ask(in, out, "hear Written").getFirst().startsWith("ok hearing "));
                try (Socket told = new Socket(InetAddress.getLoopbackAddress(), listener);
                     BufferedReader reply = new BufferedReader(new InputStreamReader(told.getInputStream(),
                             StandardCharsets.UTF_8));
                     PrintWriter say = new PrintWriter(told.getOutputStream(), true, StandardCharsets.UTF_8)) {
                    reply.readLine();
                    say.println("first");
                    assertEquals("ok first", reply.readLine());
                }
                assertEquals(List.of("ok Written[lines=1]"), ask(in, out, "await heard Written lines=1"));
                assertEquals(List.of("ok"), ask(in, out, "settle"));
                List<String> replay = ask(in, out, "replay");
                assertTrue(replay.getFirst().startsWith("ok replay ticks=") && replay.getFirst().endsWith(" differ=0"),
                        replay.toString());
                assertEquals(List.of("ok stopping"), ask(in, out, "stop"));
            }
            assertEquals(0, greeter.ended(30), "closed in order, by asking: " + greeter.lines());
            List<String> lines = greeter.lines();
            assertEquals(order(lines, "started ").reversed(), order(lines, "stopping"),
                    "stopping in reverse of starting: " + lines);
            assertEquals(List.of("first"), Files.readAllLines(journal), "the journal flushed before it stopped");
        }
    }

    @Test
    void theGreeterIsDrivenOverItsAutomationSocketOnTheJvm() throws Exception {
        Path journal = dir.resolve("driven.journal");
        List<String> command = java("--automation=0", "--replayable", "--greeter.journal=" + journal);
        command.addAll(1, List.of("-Dgreeter.home=" + dir.resolve(".greeter"),
                "-Dvexelray.home=" + dir.resolve(".vexelray")));
        isDrivenOverItsSocket(command, journal);
    }

    private static List<String> ask(BufferedReader in, PrintWriter out, String line) throws Exception {
        out.println(line);
        List<String> reply = new ArrayList<>();
        for (String l; (l = in.readLine()) != null && !l.equals("."); ) {
            reply.add(l);
        }
        return reply;
    }

    /** Which daemon each line starting with {@code prefix} names, in the order printed. */
    private static List<String> order(List<String> lines, String prefix) {
        List<String> out = new ArrayList<>();
        for (String l : lines) {
            if (!l.startsWith(prefix)) {
                continue;
            }
            for (String daemon : List.of("printer", "journal", "listener")) {
                if (l.contains(daemon)) {
                    out.add(daemon);
                    break;
                }
            }
        }
        return out;
    }

    @Test
    void theGreeterRunsOnTheJvmAndStopsInOrderOnASignal() throws Exception {
        Path journal = dir.resolve("greeter.journal");
        runsTheProgram(java("--greeter.greeting=hey", "--greeter.journal=" + journal), journal);
    }

    /**
     * Q6: {@code --version} answers the source this module was stamped with, read back from its stamp in the class
     * output, so the bill baked into the wiring is shown to be this build's and not a stale one; then the stack, each
     * part at its own source. Nothing starts: it exits 0 at once.
     */
    static void answersItsVersion(List<String> command) throws Exception {
        java.util.Properties stamp = new java.util.Properties();
        try (var in = GreeterTest.class.getClassLoader().getResourceAsStream(
                "META-INF/vexelray/build/dev.vexelray.runtime/vexelray-runtime-acceptance.properties")) {
            assertTrue(in != null, "this module is not stamped: vexelray-build-maven-plugin's identify did not run");
            stamp.load(in);
        }
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        List<String> lines;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            lines = r.lines().toList();
        }
        assertEquals(0, p.waitFor(), lines.toString());
        String own = "dev.vexelray.runtime:vexelray-runtime-acceptance:" + stamp.getProperty("version") + "@"
                + stamp.getProperty("source");
        assertEquals(own, lines.get(0), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("  dev.vexelray.runtime:vexelray-runtime-core:")),
                "the runtime's own parts are on its stack: " + lines);
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("  sibarum.atchung:atchung-core:")), lines.toString());
    }

    @Test
    void theGreeterAnswersItsVersionOnTheJvm() throws Exception {
        answersItsVersion(java("--version"));
    }

    @Test
    void aRecipeOnlyForTheSessionModeIsNotBuiltInTheFixedOne() throws Exception {
        try (Running greeter = new Running(java("--greeter.greeting=hey", "--mode=fixed",
                "--greeter.journal=" + dir.resolve("fixed.journal")))) {
            assertTrue(greeter.await("tally 1", 30), "no tally; it printed:\n" + greeter.lines());
            assertFalse(greeter.lines().stream().anyMatch(l -> l.startsWith("banner")), greeter.lines().toString());
        }
    }

    /**
     * Framework migration plan M1's operational half, on the JVM: the greeter's home redirected to {@code dir}, it reads
     * its greeting from its settings file (D14), logs to its file there (D13), writes a bug report for an earlier run
     * that left its marker (D17), and on a signal takes its own marker away, since it closed. Replay (D15) is
     * asked for over the automation socket ({@link #isDrivenOverItsSocket}).
     */
    @Test
    void theGreeterReadsItsSettingsFileLogsToItsFileAndReportsARunThatDidNotClose() throws Exception {
        Path home = dir.resolve(".greeter");
        Files.createDirectories(home.resolve("logs"));
        Files.writeString(home.resolve("settings.properties"), "greeter.greeting=stored\n");
        Path gone = home.resolve("logs").resolve("greeter-running-999999999.marker");
        Files.writeString(gone, "1700000000000");
        List<String> command = java("--greeter.journal=" + dir.resolve("home.journal"));
        command.addAll(1, List.of("-Dgreeter.home=" + home, "-Dlog.file=info", "-Dvexelray.bugReport=write"));
        try (Running greeter = new Running(command)) {
            assertTrue(greeter.await("tally 1", 30), "no tally; it printed:\n" + greeter.lines());
            assertTrue(greeter.lines().contains("banner STORED"), "the greeting from the settings file: "
                    + greeter.lines());
            int status = greeter.interrupt(30);
            assertTrue(status == 130 || status == 143, "ended by its signal: " + status);
        }
        Path logs = home.resolve("logs");
        String log = Files.readString(logs.resolve("greeter.log"));
        assertTrue(log.contains("greeter starting"), log);
        assertTrue(log.contains("did not close"), log);
        List<String> left;
        try (var files = Files.list(logs)) {
            left = files.map(p -> p.getFileName().toString()).sorted().toList();
        }
        assertTrue(left.stream().anyMatch(f -> f.startsWith("greeter-bug-report-") && f.endsWith(".zip")),
                left.toString());
        assertTrue(left.stream().noneMatch(f -> f.endsWith(".marker")), "claimed, and its own taken away: " + left);
    }
}

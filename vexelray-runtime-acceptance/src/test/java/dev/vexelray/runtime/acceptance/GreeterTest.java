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
     * {@code ReplayTest}'s until the automation socket can ask for one (MQ5).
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

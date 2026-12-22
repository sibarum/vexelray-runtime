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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A run is a cause (vexelray-framework's {@code docs/plans/flows-first.md}, P2), on a recorded run of the greeter: its
 * {@link Echo} flow run twice, with the probe writing every row to a correlation CSV.
 */
final class RunCausesTest {

    @TempDir
    Path dir;

    @Test
    void everyRowAFlowsStepCausesCarriesItsRun() throws Exception {
        Path csv = dir.resolve("run.csv");
        List<String> command = new ArrayList<>(GreeterTest.java("--greeter.journal=" + dir.resolve("greeter.journal")));
        command.addAll(1, List.of("-Dprobe=all", "-Dprobe.format=csv", "-Dprobe.out=" + csv));
        try (Running greeter = new Running(command)) {
            String listening = greeter.awaitPrefix("listening on ", 30);
            assertTrue(listening != null, "no port; it printed:\n" + greeter.lines());
            int port = Integer.parseInt(listening.substring("listening on ".length()));
            try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port);
                 BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(),
                         StandardCharsets.UTF_8));
                 PrintWriter out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8)) {
                in.readLine();
                out.println("first");
                assertEquals("ok first", in.readLine());
                out.println("second");
                assertEquals("ok second", in.readLine());
            }
            assertTrue(greeter.await("echoed 2 SECOND!", 10), "the flow ran twice; it printed:\n" + greeter.lines());
            greeter.interrupt(30);
        }
        List<Row> rows = Files.readAllLines(csv).stream().skip(1).map(Row::of).filter(r -> r != null).toList();
        Files.write(Path.of("target", "run-causes.csv"), Files.readAllLines(csv));   // for a person, when it fails
        String why = " (the recorded rows are in target/run-causes.csv)";

        // Each run began in the cause of the line that set it off, and its begins row names the run's own cause.
        List<Row> begins = rows.stream().filter(r -> r.kind.equals("chain " + FLOW) && r.detail.startsWith("begins "))
                .toList();
        assertEquals(2, begins.size(), "two lines, two runs" + why);
        List<String> runs = new ArrayList<>();
        for (Row b : begins) {
            String run = b.detail.split(" ")[2];
            assertTrue(run.contains(".r"), "a run's cause is of the run kind: " + run + why);
            assertTrue(b.cause.contains(".x"), "begun in the listener daemon's line, not in nothing: " + b + why);
            runs.add(run);
        }
        assertTrue(!runs.get(0).equals(runs.get(1)), "each run a cause of its own" + why);

        for (String run : runs) {
            // What it ended with, which only this row says.
            assertTrue(has(rows, run, r -> r.kind.equals("flow " + FLOW) && r.detail.startsWith("ended ")),
                    "how it ended is said in " + run + why);
            // Each step of the run: the decision and the asks on the coordinator, the job on the job lane, the
            // count where Echoes is owned, and the Echoes the commit published, all in the run.
            assertTrue(has(rows, run, r -> r.kind.equals("chain " + FLOW + " steps") && r.detail.startsWith("decide#1.shout ")),
                    "the decision ran in " + run + why);
            assertTrue(has(rows, run, r -> r.kind.equals("receive")
                    && r.detail.startsWith("flow." + FLOW + ".shouter to " + PKG + "Shouter")), "the job took its"
                    + " request in " + run + why);
            assertTrue(has(rows, run, r -> r.kind.equals("job Shouter")), "the job ran in " + run + why);
            assertTrue(has(rows, run, r -> r.kind.equals("receive")
                    && r.detail.startsWith("flow." + FLOW + ".count to " + PKG + "Counter")), "the count ran in "
                    + run + why);
            assertTrue(has(rows, run, r -> r.kind.equals(PKG + "Echoes")), "the Echoes it committed was published in "
                    + run + why);
        }
        // The printer heard the last Echoes (its mailbox keeps the newest), in the run that wrote it, through its
        // daemon's bindings rather than in a cause the daemon began.
        assertTrue(has(rows, runs.get(1), r -> r.kind.equals("deliver")
                && r.detail.startsWith("printer#live:" + PKG + "Echoes")), "the printer heard Echoes in the run" + why);

        // And nothing the flow's job or the counter did is in any cause but a run's.
        for (Row r : rows) {
            boolean step = r.detail.startsWith("flow." + FLOW + ".shouter to ")
                    || r.detail.startsWith("flow." + FLOW + ".count to ")
                    || r.kind.equals(PKG + "Echoes");
            assertTrue(!step || runs.contains(r.cause), "a step's row outside its run: " + r + why);
        }
    }

    private static final String PKG = "dev.vexelray.runtime.acceptance.";
    private static final String FLOW = PKG + "Echo.echo";

    private static boolean has(List<Row> rows, String cause, java.util.function.Predicate<Row> what) {
        return rows.stream().anyMatch(r -> r.cause.equals(cause) && what.test(r));
    }

    /** A correlation CSV row: {@code seq,t_mono_ns,t_wall,thread,lane,kind,cause,detail}, the detail last. */
    record Row(String thread, String lane, String kind, String cause, String detail) {
        static Row of(String line) {
            String[] f = line.split(",", 8);
            return f.length < 8 ? null : new Row(f[3], f[4], f[5], f[6], f[7]);
        }
    }
}

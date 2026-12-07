package dev.vexelray.runtime.acceptance;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * The greeter running in a process of its own: what it prints, line by line, read as it comes. A test waits for
 * the lines it wants, then stops it as an operator would ({@link #interrupt}), or, on its way out, ends it.
 */
final class Running implements AutoCloseable {

    private final Process process;
    private final List<String> lines = new ArrayList<>();

    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");

    /** {@link CtrlC} with {@code args}, as a java command. */
    private static List<String> ctrlC(String... args) {
        List<String> c = new ArrayList<>(List.of(
                java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "--enable-native-access=ALL-UNNAMED", "-cp", System.getProperty("java.class.path"),
                CtrlC.class.getName()));
        c.addAll(List.of(args));
        return c;
    }

    /** On Windows, through {@link CtrlC}'s launcher, so Ctrl+C reaches it as it would from a terminal. */
    Running(List<String> command) throws IOException {
        this(command, null);
    }

    /** As above, run in {@code dir}: what a runtime's relative paths, and a child process it starts, resolve against. */
    Running(List<String> command, java.nio.file.Path dir) throws IOException {
        List<String> run = command;
        if (WINDOWS) {
            run = ctrlC("launch");
            run.addAll(command);
        }
        process = new ProcessBuilder(run).directory(dir == null ? null : dir.toFile()).redirectErrorStream(true)
                .start();
        Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(process.getInputStream(),
                    StandardCharsets.UTF_8))) {
                for (String line; (line = in.readLine()) != null; ) {
                    synchronized (lines) {
                        lines.add(line);
                        lines.notifyAll();
                    }
                }
            } catch (IOException ignored) {
                // the process ended
            }
        }, "greeter-output");
        reader.setDaemon(true);
        reader.start();
    }

    /** Wait until a line equal to {@code line} has been printed, and say whether it was. */
    boolean await(String line, long seconds) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        synchronized (lines) {
            while (!lines.contains(line)) {
                long left = deadline - System.nanoTime();
                if (left <= 0 || !process.isAlive() && !lines.contains(line)) {
                    return lines.contains(line);
                }
                lines.wait(Math.max(1, TimeUnit.NANOSECONDS.toMillis(left)));
            }
            return true;
        }
    }

    /**
     * Ask it to stop as an operator would: SIGTERM where there are signals, Ctrl+C in its console on Windows (through
     * {@link CtrlC}, a process of its own). Then wait for it to end, and return its exit status.
     */
    int interrupt(long seconds) throws IOException, InterruptedException {
        if (WINDOWS) {
            // Its child, not the console host Windows starts beside it.
            long target = process.children()
                    .filter(c -> !c.info().command().orElse("").toLowerCase(java.util.Locale.ROOT).endsWith("conhost.exe"))
                    .findFirst().orElseThrow(() -> new IllegalStateException(
                    "the launcher has no child; it printed:\n" + lines())).pid();
            Process ctrlC = new ProcessBuilder(ctrlC("press", Long.toString(target)))
                    .redirectErrorStream(true).start();
            String said = new String(ctrlC.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (ctrlC.waitFor() != 0) {
                throw new IllegalStateException("Ctrl+C was not sent (" + ctrlC.exitValue() + "): " + said);
            }
        } else {
            process.destroy();     // SIGTERM
        }
        if (!process.waitFor(seconds, TimeUnit.SECONDS)) {
            throw new IllegalStateException("still running " + seconds + " s after it was asked to stop; it printed:\n"
                    + lines());
        }
        return process.exitValue();
    }

    /** Wait for it to end of its own accord, and return its exit status. */
    int ended(long seconds) throws InterruptedException {
        if (!process.waitFor(seconds, TimeUnit.SECONDS)) {
            throw new IllegalStateException("still running " + seconds + " s on; it printed:\n" + lines());
        }
        return process.exitValue();
    }

    /** Wait until a line starting with {@code prefix} has been printed, and return it; null if none was. */
    String awaitPrefix(String prefix, long seconds) throws InterruptedException {
        return awaitLine(l -> l.startsWith(prefix), seconds);
    }

    /** Wait until a line containing {@code part} has been printed, and return it; null if none was. */
    String awaitContaining(String part, long seconds) throws InterruptedException {
        return awaitLine(l -> l.contains(part), seconds);
    }

    private String awaitLine(java.util.function.Predicate<String> wanted, long seconds) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        synchronized (lines) {
            while (true) {
                for (String l : lines) {
                    if (wanted.test(l)) {
                        return l;
                    }
                }
                long left = deadline - System.nanoTime();
                if (left <= 0 || !process.isAlive()) {
                    return null;
                }
                lines.wait(Math.max(1, TimeUnit.NANOSECONDS.toMillis(left)));
            }
        }
    }

    /** Every process under it, at this moment: the runtime, and whatever it started. */
    List<ProcessHandle> descendants() {
        return process.descendants().toList();
    }

    List<String> lines() {
        synchronized (lines) {
            return List.copyOf(lines);
        }
    }

    @Override
    public void close() throws InterruptedException {
        process.descendants().forEach(ProcessHandle::destroyForcibly);     // the greeter under a launcher
        process.destroyForcibly();
        process.waitFor(10, TimeUnit.SECONDS);
    }
}

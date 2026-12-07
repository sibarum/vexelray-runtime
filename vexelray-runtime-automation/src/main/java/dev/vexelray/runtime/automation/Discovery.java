// Copied from vexelray-gui 4e5555ae:vexelray-gui-automation/src/main/java/dev/vexelray/gui/automation/Discovery.java
// Departs: AppHome is vexelray-runtime-home's, the copy gui-core's becomes at M4.
package dev.vexelray.runtime.automation;

import dev.vexelray.runtime.home.AppHome;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The file a running application writes so it can be found (docs/plans/discovery.md): one per process, in one
 * folder per user, saying which port its automation socket listens on and the facts that never change while it
 * runs.
 *
 * <pre>
 * ~/.vexelray/automation/calculator-18244.auto     protocol=1.0, app=, title=, pid=, started=, port=, cwd=, ...
 * ~/.vexelray/automation/calculator-18244.lock     held for the life of the process
 * </pre>
 *
 * <p><b>Honest without a heartbeat.</b> The application holds an OS lock on the {@code .lock} file for as long as it
 * runs, and the operating system lets go of it when the process ends, however it ends. A reader that can take the
 * lock knows the writer is gone and may delete both files. The lock is on a companion file rather than the one
 * being read because a Windows lock is mandatory: a locked range cannot be read by anyone else.
 *
 * <p><b>Facts about the process and where it listens, nothing busier.</b> What changes from moment to moment —
 * windows, the hand, the recorder — is {@code hello}'s to report. The endpoints do change, but only when somebody
 * switches one ({@link Sockets}: {@code control=}, {@code diagnostics=}, the link's {@code stream=}), and each change
 * rewrites the file to a temporary name and moves it into place, so a reader sees the old file or the new one and
 * never a part of either. The file exists while anything listens, and goes when the last listener stops.
 *
 * <p><b>The folder</b> is {@code AppHome.of("vexelray").folder("automation")}: {@code ~/.vexelray/automation}, which
 * {@code -Dvexelray.home=<dir>} moves the way it moves any {@link AppHome}. A client is another process and cannot
 * see that property, so the environment variable {@code VEXELRAY_HOME} moves it too, for both sides, and wins.
 * {@code ottermate} keeps its own copy of this rule, because it has no dependencies; the shared contract is
 * discovery.md, and a test on each side reads what the other wrote.
 */
public final class Discovery implements AutoCloseable {

    private static final sibarum.probe.Log LOG = sibarum.probe.Log.of("automation.discovery");

    /** The environment variable that moves the folder, for every process that honours it. */
    public static final String HOME_ENV = "VEXELRAY_HOME";

    /** The info file's extension. */
    public static final String INFO = ".auto";

    /** The lock file's extension. */
    public static final String LOCK = ".lock";

    private final Path info;
    private final Path lockFile;
    private final FileChannel channel;
    private final FileLock lock;
    private final Thread hook;
    private final Map<String, String> facts;
    private volatile boolean closed;

    private Discovery(Path info, Path lockFile, FileChannel channel, FileLock lock, Map<String, String> facts) {
        this.info = info;
        this.lockFile = lockFile;
        this.channel = channel;
        this.lock = lock;
        this.facts = new LinkedHashMap<>(facts);
        // A process that exits without closing the server still tidies up after itself; one that crashes leaves
        // the files, and the lock says they are stale.
        this.hook = new Thread(this::remove, "vexelray-automation-discovery");
        Runtime.getRuntime().addShutdownHook(hook);
    }

    /** The folder every running application writes into, and every client reads. */
    public static Path folder() {
        String env = System.getenv(HOME_ENV);
        if (env != null && !env.isBlank()) {
            return Path.of(env.trim()).toAbsolutePath().normalize().resolve("automation");
        }
        return AppHome.of("vexelray").dir().resolve("automation");
    }

    /**
     * An application's name as it appears in a file name: lower case, letters, digits and {@code -}, so it is the
     * same on every file system and needs no quoting in a shell.
     */
    static String fileName(String app) {
        String s = (app == null ? "" : app).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]+", "-")
                .replaceAll("(^-+)|(-+$)", "");
        return s.isEmpty() ? "app" : s;
    }

    /**
     * The facts this file holds, in the order written. Keys and values are one line each; a value keeps any
     * {@code =} it contains, because a reader splits on the first one only.
     */
    static Map<String, String> facts(String app, String title, int port) {
        ProcessHandle self = ProcessHandle.current();
        ProcessHandle.Info p = self.info();
        Map<String, String> f = new LinkedHashMap<>();
        f.put("protocol", AutomationServer.PROTOCOL);
        f.put("app", app);
        f.put("title", title == null || title.isBlank() ? app : title);
        f.put("pid", Long.toString(self.pid()));
        f.put("started", p.startInstant().map(Instant::toString).orElse("-"));
        f.put("port", Integer.toString(port));
        f.put("cwd", Path.of("").toAbsolutePath().toString());
        f.put("command", p.commandLine().orElse(p.command().orElse("-")));
        Map<String, String> b = build;
        if (b.isEmpty()) {
            f.put("app.source", UNKNOWN_SOURCE);
        } else {
            f.putAll(b);
        }
        return f;
    }

    /** {@code app.source} when the host gave no build identity. */
    public static final String UNKNOWN_SOURCE = "unknown";

    /** What this process was built from, as the host gave it; empty until it does. */
    private static volatile Map<String, String> build = Map.of();

    /**
     * What this process was built from, for every discovery file it writes and every {@code hello}: {@code app.group},
     * {@code app.artifact}, {@code app.version}, {@code app.source} (the commit, plus {@code +dirty.<digest>} of any
     * uncommitted change), {@code stack.count} and {@code stack.<n>} ({@code group:artifact:version@source} for each
     * stamped part). The framework's driver passes its {@code BuildInfo.facts()} here before any socket opens; a host
     * that passes nothing is advertised as {@code app.source=unknown}. Process-wide, because a build is.
     */
    public static void build(Map<String, String> facts) {
        build = facts == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(facts));
    }

    /** What {@link #build(Map)} was given, or an empty map. */
    public static Map<String, String> build() {
        return build;
    }

    /** {@code group:artifact:version@source} from {@link #build()}, or {@code unknown}. */
    public static String buildLine() {
        Map<String, String> b = build;
        if (b.isEmpty()) {
            return UNKNOWN_SOURCE;
        }
        return b.getOrDefault("app.group", "-") + ":" + b.getOrDefault("app.artifact", "-") + ":"
                + b.getOrDefault("app.version", "-") + "@" + b.getOrDefault("app.source", UNKNOWN_SOURCE);
    }

    /**
     * Write this process's file into {@link #folder()}, holding its lock, or return {@code null} when that cannot
     * be done — an application that cannot be found is still one that can be driven by its port, so a failure here
     * is reported and never fatal.
     */
    static Discovery publish(String app, String title, int port) {
        return publish(folder(), app, title, port);
    }

    static Discovery publish(Path folder, String app, String title, int port) {
        String base = fileName(app) + "-" + ProcessHandle.current().pid();
        Path info = folder.resolve(base + INFO);
        Path lockFile = folder.resolve(base + LOCK);
        FileChannel channel = null;
        try {
            Files.createDirectories(folder);
            channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock lock = channel.tryLock();
            if (lock == null) {
                throw new IOException("another process holds " + lockFile);
            }
            Map<String, String> facts = facts(app, title, port);
            write(info, facts);
            return new Discovery(info, lockFile, channel, lock, facts);
        } catch (IOException | OverlappingFileLockException | UnsupportedOperationException e) {
            LOG.warn("not discoverable: could not write " + info + " (" + e.getMessage()
                    + "); the socket still listens on port " + port);
            if (channel != null) {
                try {
                    channel.close();
                } catch (IOException ignored) {
                    // As above: the point is the warning, not this.
                }
            }
            return null;
        }
    }

    /** Write {@code facts} to {@code info} by way of a temporary file moved into place: never seen half-written. */
    private static void write(Path info, Map<String, String> facts) throws IOException {
        StringBuilder text = new StringBuilder();
        for (Map.Entry<String, String> e : facts.entrySet()) {
            text.append(e.getKey()).append('=').append(oneLine(e.getValue())).append('\n');
        }
        Path tmp = info.resolveSibling(info.getFileName() + ".tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, info, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, info, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Add one more fact for the rest of the run — a further endpoint, such as the Inspector link's
     * {@code stream=uds:<path>} — and write the file again, moved into place so a reader sees the old file or the
     * new one and never a part of either. Every fact is still one that holds from here to the end of the run.
     */
    public synchronized void advertise(String key, String value) {
        if (closed) {
            return;
        }
        facts.put(key, value);
        try {
            write(info, facts);
        } catch (IOException e) {
            LOG.warn("could not add " + key + " to " + info + ": " + e.getMessage());
        }
    }

    /**
     * Take a fact back — an endpoint that has stopped listening, such as the Inspector link's {@code stream} when
     * diagnostics is switched off — and write the file again, moved into place as {@link #advertise} does.
     */
    public synchronized void withdraw(String key) {
        if (closed || facts.remove(key) == null) {
            return;
        }
        try {
            write(info, facts);
        } catch (IOException e) {
            LOG.warn("could not remove " + key + " from " + info + ": " + e.getMessage());
        }
    }

    /** The base name every file of this process shares: {@code <app>-<pid>}. */
    public String base() {
        String name = info.getFileName().toString();
        return name.substring(0, name.length() - INFO.length());
    }

    private static String oneLine(String v) {
        return v == null ? "-" : v.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ');
    }

    /** The info file this process wrote. */
    public Path file() {
        return info;
    }

    // --- reading: which applications are running ------------------------------------------------------------------

    /**
     * One running application, as its file describes it. {@code facts} is every line, in order; the accessors read the
     * common ones.
     */
    public record Entry(Path file, Map<String, String> facts) {

        public Entry {
            facts = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(facts));
        }

        /** A fact, or {@code -} when the file does not have it. */
        public String get(String key) {
            return facts.getOrDefault(key, "-");
        }

        public String app() {
            return get("app");
        }

        public String title() {
            return get("title");
        }

        public long pid() {
            try {
                return Long.parseLong(get("pid"));
            } catch (NumberFormatException e) {
                return -1;
            }
        }

        public int port() {
            try {
                return Integer.parseInt(get("port"));
            } catch (NumberFormatException e) {
                return -1;
            }
        }

        /** When the process started, ISO-8601, as written. */
        public String started() {
            return get("started");
        }

        /**
         * The exact source of the build: the commit, plus {@code +dirty.<digest>} of any uncommitted change; or
         * {@code unknown} when the host gave no build identity, or wrote its file before build identity existed.
         */
        public String source() {
            String s = facts.get("app.source");
            return s == null || s.isBlank() ? UNKNOWN_SOURCE : s;
        }

        /** {@code group:artifact:version}, or {@code -:-:-} when unknown. */
        public String coordinates() {
            return get("app.group") + ":" + get("app.artifact") + ":" + get("app.version");
        }

        /** The Inspector link's endpoint ({@code uds:<path>}, {@code tcp:<port>}), or {@code null} when there is none. */
        public String stream() {
            String s = facts.get("stream");
            return s == null || s.isBlank() ? null : s;
        }

        /** The file's base name, {@code <app>-<pid>}: unique among running applications. */
        public String base() {
            String name = file.getFileName().toString();
            return name.endsWith(INFO) ? name.substring(0, name.length() - INFO.length()) : name;
        }
    }

    /** The applications running now, from {@link #folder()}: oldest first, stale files cleared on the way. */
    public static java.util.List<Entry> live() {
        return live(folder());
    }

    /**
     * The applications running now, from {@code folder}. Live means some process holds the file's lock. A file whose
     * lock can be taken, or that has no lock beside it, belongs to a process that has ended, however it ended: it is
     * deleted with its lock and its link socket, and not listed. The same rule as {@code ottermate list}, which keeps
     * its own copy because it has no dependencies.
     */
    public static java.util.List<Entry> live(Path folder) {
        java.util.List<Entry> found = new java.util.ArrayList<>();
        if (!Files.isDirectory(folder)) {
            return found;
        }
        java.util.List<Path> infos = new java.util.ArrayList<>();
        try (java.nio.file.DirectoryStream<Path> files = Files.newDirectoryStream(folder, "*" + INFO)) {
            files.forEach(infos::add);
        } catch (IOException e) {
            return found;
        }
        for (Path file : infos) {
            String name = file.getFileName().toString();
            String base = name.substring(0, name.length() - INFO.length());
            Path lock = file.resolveSibling(base + LOCK);
            if (!held(lock)) {
                deleteQuietly(file);
                deleteQuietly(lock);
                deleteQuietly(file.resolveSibling(base + ".sock"));
                continue;
            }
            try {
                Map<String, String> facts = new LinkedHashMap<>();
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    int eq = line.indexOf('=');
                    if (eq > 0) {
                        facts.put(line.substring(0, eq).trim(), line.substring(eq + 1));
                    }
                }
                found.add(new Entry(file, facts));
            } catch (IOException e) {
                // Gone between the listing and the read: it ended meanwhile.
            }
        }
        found.sort(java.util.Comparator.comparing(Entry::started).thenComparingLong(Entry::pid));
        return found;
    }

    /** Whether some process holds {@code lock}; this JVM holding it counts, and a file that cannot be judged is held. */
    private static boolean held(Path lock) {
        if (!Files.exists(lock)) {
            return false;
        }
        try (FileChannel ch = FileChannel.open(lock, StandardOpenOption.WRITE)) {
            FileLock taken = ch.tryLock();
            if (taken == null) {
                return true;
            }
            taken.release();
            return false;
        } catch (OverlappingFileLockException e) {
            return true;
        } catch (java.nio.file.NoSuchFileException e) {
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException e) {
            // Somebody else's to clear, then; it is not listed either way.
        }
    }

    private synchronized void remove() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            Files.deleteIfExists(info);
        } catch (IOException e) {
            LOG.warn("could not remove " + info + ": " + e.getMessage());
        }
        try {
            lock.release();
            channel.close();
            Files.deleteIfExists(lockFile);
        } catch (IOException e) {
            // A lock file left behind with no lock on it is what a crash leaves too, and readers clear it.
        }
    }

    @Override
    public void close() {
        remove();
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException e) {
            // Already shutting down: the hook is running, or has run, and found it closed.
        }
    }
}

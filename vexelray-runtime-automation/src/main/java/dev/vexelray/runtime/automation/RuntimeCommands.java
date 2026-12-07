package dev.vexelray.runtime.automation;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Host;
import sibarum.atchung.Topic;
import sibarum.probe.Lane;
import sibarum.probe.Level;
import sibarum.probe.LogConfig;
import sibarum.probe.Logging;
import sibarum.probe.Probe;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The verbs every runtime answers, windowed or not (framework migration plan MQ5): what a headless runtime serves on
 * its automation socket, and what the GUI's verbs extend.
 *
 * <ul>
 *   <li>{@code settle}: wait until the runtime owes nothing, as the host counts it ({@link Host#owesNothing}).</li>
 *   <li>{@code replay}: run the logic's input again on fresh components ({@link Host#replay}).</li>
 *   <li>{@code bus graph}, and {@code hear}, {@code heard}, {@code await heard}, {@code unhear}: the messages the
 *       runtime declares, and those it sends ({@link Hearing}).</li>
 *   <li>{@code log} and {@code mark}: the log level, changed for this run, and a note in the run's timeline.</li>
 *   <li>{@code stop}: the orderly close a signal begins ({@link Host#stop()}), so a driven run ends as a run ended by
 *       hand does, and leaves no marker of a run that did not close.</li>
 * </ul>
 *
 * <p>Each connection shares one of these: nothing here is a connection's own. Reading verbs run on the connection's
 * thread; {@code replay} runs on a thread of its own, as {@link Host#replay} says, while the connection waits.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class RuntimeCommands implements Commands, AutoCloseable {

    /** How long {@code settle} waits for the runtime to owe nothing: the GUI's wait for its timeline. */
    public static final long SETTLE_TIMEOUT_MS = 10_000L;

    private static final long SETTLE_POLL_MS = 10L;

    static final String HELP = String.join("\n",
            "settle                   wait until the runtime owes nothing: every job finished, every message for the",
            "                         logic delivered",
            "replay                   run what the logic took in again on fresh components, and say which sends differ",
            "                         (a run launched --replayable)",
            "bus graph                the message graph the runtime declares",
            "log [logger] [level]     what logging is in force and where its file is; a level changes it for this run",
            "mark <note>              a note in the run's timeline, among its own rows",
            "stop [status]            close the runtime as a signal does, every stage in order, and end the process");

    private final Host host;
    private final String busGraph;
    private final Hearing hearing;
    private final Timeline timeline;
    private final long settleTimeoutMs;

    /**
     * The verbs over {@code host}, whose wiring declares {@code busGraph} with the constants {@code topics}; both
     * {@code null} for a wiring that declares none; with {@code topics} {@code null} too, a hand-written wiring, {@code hear}
     * says there is nothing to hear.
     */
    public RuntimeCommands(Host host, String busGraph, Collection<? extends Topic<?>> topics) {
        this(host, busGraph, topics, SETTLE_TIMEOUT_MS);
    }

    RuntimeCommands(Host host, String busGraph, Collection<? extends Topic<?>> topics, long settleTimeoutMs) {
        this.host = java.util.Objects.requireNonNull(host, "host");
        this.busGraph = busGraph;
        this.hearing = topics == null ? Hearing.NONE
                : new Hearing(host.bus(), busGraph != null ? busGraph : topicsOnly(topics), topics);
        this.timeline = Timeline.of(host::owesNothing, host::owed);
        this.settleTimeoutMs = settleTimeoutMs;
    }

    /**
     * The graph's {@code topic} lines alone, from the constants the wiring hands over, as the framework's processor
     * writes them: what {@code hear} names a channel by when the wiring declares no graph. The runtime's generator
     * writes {@code topics()} and not yet {@code busGraph()}, whose parts and daemons the graph's version 2 has no line
     * for; {@code bus graph} says so rather than answer with this.
     */
    static String topicsOnly(Collection<? extends Topic<?>> topics) {
        StringBuilder sb = new StringBuilder(BusGraph.HEADER).append('\n');
        for (Topic<?> t : topics) {
            sb.append("topic ").append(t.name()).append(" kind=")
                    .append(t.kind() == Topic.Kind.STATE ? "state" : t.keyed() ? "edge keyed" : "edge").append('\n');
        }
        return sb.toString();
    }

    @Override
    public String command(String line) {
        String trimmed = line == null ? "" : line.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        String[] parts = trimmed.split("\\s+", 2);
        String verb = parts[0].toLowerCase(Locale.ROOT);
        String rest = parts.length > 1 ? parts[1].trim() : "";
        try {
            if (Hearing.owns(verb) || verb.equals("await") && Hearing.awaits(rest)) {
                return hearing.answer(verb, rest);
            }
            return switch (verb) {
                case "settle" -> settle();
                case "replay" -> host.replay();
                case "bus" -> rest.equalsIgnoreCase("graph") ? busGraph()
                        : "err bus takes graph; hear, heard and unhear read what is sent";
                case "log" -> log(rest);
                case "mark" -> mark(rest);
                case "stop" -> stop(rest);
                case "help" -> "ok\n" + HELP + "\n" + Hearing.HELP;
                case "await" -> "err await here waits for a message: await heard <topic> [text]";
                default -> "err no command '" + verb + "'; help lists them";
            };
        } catch (RuntimeException e) {
            return "err " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    /** {@code stop} needs the hand: it is the one verb here that ends what everyone else is reading. */
    @Override
    public boolean drives(String line) {
        return verb(line).equals("stop");
    }

    /** The log, the timeline, the replay and the graph are what the process recorded about itself. */
    @Override
    public Capability needs(String line) {
        return switch (verb(line)) {
            case "log", "mark", "replay", "bus" -> Capability.DIAGNOSTICS;
            default -> Capability.CONTROL;
        };
    }

    @Override
    public boolean changes(String verb) {
        return Set.of("replay", "log", "stop").contains(verb);
    }

    @Override
    public List<String> help() {
        return List.of(HELP, Hearing.HELP);
    }

    /** {@code hello}'s lines: the runtime, the probe, and what can be read of its bus. */
    @Override
    public List<String> describe() {
        List<String> lines = new ArrayList<>();
        lines.add("runtime " + host.info().name() + " replayable=" + (Host.replayable(host.launch()) ? "yes" : "no")
                + " owes=" + (host.owesNothing() ? "nothing" : String.join("; ", host.owed())));
        lines.add("probe   " + (Probe.ON ? "on" : "off"));
        lines.add("domain  bus.hear=" + hearing.word() + " bus.graph=" + (busGraph != null ? "yes" : "no")
                + " replay=yes");
        return lines;
    }

    /** Every subscription {@code hear} made is torn down. */
    @Override
    public void close() {
        hearing.close();
    }

    private static String verb(String line) {
        return (line == null ? "" : line.trim()).split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
    }

    /**
     * Polled, as the GUI's timeline is: the condition is read each time, and the interval only bounds how late the
     * answer is. A runtime that never goes quiet is said by name, with what it owes.
     */
    private String settle() {
        long deadline = System.nanoTime() + settleTimeoutMs * 1_000_000L;
        while (!timeline.quiet()) {
            List<String> why = timeline.whyBusy();
            if (System.nanoTime() >= deadline) {
                return "err did not settle within " + settleTimeoutMs + "ms ("
                        + (why.isEmpty() ? "something is owed" : String.join("; ", why))
                        + "); wait on a message with await heard instead";
            }
            try {
                Thread.sleep(SETTLE_POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "err interrupted";
            }
        }
        return "ok";
    }

    private String busGraph() {
        if (busGraph == null) {
            return "err no bus graph: this runtime's wiring declares none"
                    + (hearing.declared() ? "; hear still names its topics" : "");
        }
        List<String> lines = BusGraph.parse(busGraph);
        return "ok bus graph lines=" + lines.size() + "\n" + String.join("\n", lines);
    }

    /** As the GUI's {@code log}: the change is to this process only, and nothing is remembered by the next launch. */
    private static String log(String rest) {
        String[] args = rest.isEmpty() ? new String[0] : rest.split("\\s+");
        if (args.length > 2) {
            return "err log takes a level, or a logger and a level";
        }
        if (args.length > 0) {
            Level level = Level.parse(args[args.length - 1]);
            if (level == null) {
                return "err '" + args[args.length - 1] + "' is not a level (trace, debug, info, warn, error, off)";
            }
            Logging.setLevel(args.length == 2 ? args[0] : null, level);
        }
        LogConfig c = Logging.config();
        return "ok mode=" + c.mode() + " console=" + c.console() + " file=" + c.file()
                + (c.fileEnabled() ? " -> " + c.logFile() : " (no file)")
                + (Probe.ON ? " probe=on" : " probe=off")
                + (c.overrides().isEmpty() ? "" : " loggers=" + c.overrides());
    }

    private static String mark(String note) {
        if (Probe.ON) {
            Probe.mark(Lane.APP, "agent.mark", note);
        }
        return "ok";
    }

    /**
     * Begin the orderly close and answer at once: the close runs on its own thread ({@link Host#stop()}), and the
     * socket is among the last things it closes, so the reply goes out first.
     */
    private String stop(String rest) {
        if (host.closed()) {
            return "ok already closing";
        }
        if (rest.isEmpty()) {
            host.stop();
            return "ok stopping";
        }
        int status;
        try {
            status = Integer.parseInt(rest);
        } catch (NumberFormatException e) {
            return "err stop takes an exit status, or nothing";
        }
        host.stop(status, "asked over the automation socket");
        return "ok stopping status=" + status;
    }
}

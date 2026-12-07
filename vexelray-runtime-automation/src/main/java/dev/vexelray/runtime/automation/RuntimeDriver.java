package dev.vexelray.runtime.automation;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Diagnostics;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Wiring;
import sibarum.probe.Log;

import java.io.IOException;
import java.io.PrintStream;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * The automation socket of a runtime with no window (framework migration plan MQ5): what a headless runtime names to
 * be driven by {@code ottermate}, as {@code Headless.host().driven(RuntimeDriver::open)}.
 *
 * <p>It opens what the launch asked for, read as the GUI's driver reads it ({@link Requests}): {@code --automation=0}
 * or {@code -Dautomation=0} for both capabilities on a free port, {@code automation.control} and
 * {@code automation.diagnostics} for each on its own, and the agent's {@code VEXELRAY_AUTOMATION} when the launch named
 * no socket. The port is printed as {@code automation: localhost:<port>}, which {@code ottermate --launch} reads, and
 * written into the discovery file, which {@code ottermate --app <name>} reads. Nothing asked, nothing opens.
 *
 * <p>The socket answers the runtime's own verbs ({@link RuntimeCommands}) and those every socket does ({@code hello},
 * {@code help}, {@code hand}). A headless run has no desk ({@link Desk#NONE}): nobody can check in, so the hand is only
 * ever an agent's.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class RuntimeDriver implements AutoCloseable {

    private static final Log LOG = Log.of("automation.driver");

    private final RuntimeCommands verbs;
    private final Sockets sockets;

    private RuntimeDriver(RuntimeCommands verbs, Sockets sockets) {
        this.verbs = verbs;
        this.sockets = sockets;
    }

    /**
     * Open the sockets {@code host}'s launch asks for, answering for {@code wiring}'s runtime; {@code null} when it asks
     * for none. A port that cannot be bound, or a value that is not one, is said and nothing more: the runtime runs
     * undriven.
     */
    public static RuntimeDriver open(Host host, Wiring wiring) {
        return open(host, wiring, System::getProperty, System::getenv, System.out);
    }

    /** {@link #open(Host, Wiring)} with the property and environment lookups, and where the port line goes, handed in. */
    static RuntimeDriver open(Host host, Wiring wiring, Function<String, String> properties,
                              Function<String, String> environment, PrintStream announce) {
        Function<String, String> flags = host.launch()::override;
        Function<String, String> asked = Requests.resolver(flags, properties, environment);
        if (!Sockets.anyRequested(asked)) {
            return null;
        }
        Set<Capability> available = Requests.available(flags, properties, environment);
        String name = host.info().name();
        String want = Sockets.SETTING + "=" + asked.apply(Sockets.SETTING) + " " + Sockets.CONTROL_SETTING + "="
                + asked.apply(Sockets.CONTROL_SETTING) + " " + Sockets.DIAGNOSTICS_SETTING + "="
                + asked.apply(Sockets.DIAGNOSTICS_SETTING);
        try {
            // Every value read, and every capability offered, before anything is built: a refused launch opens nothing.
            for (String key : List.of(Sockets.SETTING, Sockets.CONTROL_SETTING, Sockets.DIAGNOSTICS_SETTING)) {
                Sockets.requested(asked.apply(key));
            }
            for (Capability c : Sockets.asked(asked)) {
                if (!available.contains(c)) {
                    throw new IllegalStateException(Sockets.refusal(c, available));
                }
            }
        } catch (NumberFormatException | IllegalStateException e) {
            Diagnostics.dropped("RuntimeDriver.open", "the automation socket this launch asked for",
                    e.getMessage() + "; '" + want + "' bound nothing");
            return null;
        }
        // What this build is, before any socket writes its discovery file: the coordinates and commit the wiring baked in.
        Discovery.build(wiring.build().facts());
        RuntimeCommands verbs = new RuntimeCommands(host, wiring.busGraph(), wiring.topics());
        Sockets sockets = new Sockets(verbs, name, null, announce, available);
        try {
            sockets.enableRequested(asked);
        } catch (IOException | RuntimeException e) {
            Diagnostics.dropped("RuntimeDriver.open", "the automation socket this launch asked for",
                    e.getMessage() + "; '" + want + "' bound nothing it had not bound before (" + sockets.describe()
                            + ")");
        }
        LOG.info("automation: {}", sockets.describe());
        return new RuntimeDriver(verbs, sockets);
    }

    /** The sockets themselves: which are on, and where. */
    public Sockets sockets() {
        return sockets;
    }

    /** The sockets closed, then everything {@code hear} subscribed to. */
    @Override
    public void close() {
        sockets.close();
        verbs.close();
    }
}

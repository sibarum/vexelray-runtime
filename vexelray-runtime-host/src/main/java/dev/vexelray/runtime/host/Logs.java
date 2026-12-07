// Copied from vexelray-framework a5c48f3:vexelray-framework-shell/src/main/java/dev/vexelray/framework/shell/Logs.java
// Departs: public, for the GUI's host to call; takes RuntimeInfo for AppInfo (it reads only the name), and is handed
// how to redirect native standard error, which was NativePlatform's (framework migration plan D13).
package dev.vexelray.runtime.host;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Diagnostics;
import dev.vexelray.runtime.core.Launch;
import dev.vexelray.runtime.core.RuntimeInfo;
import sibarum.probe.LogConfig;
import sibarum.probe.Logging;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Where a runtime's logging is configured: once, at the edge, before anything has a reason to log.
 *
 * <p>The host does this for every runtime so that none of them has to, and so that the answer is the same for every
 * executable on the desk, windowed or not: the mode comes from what the launch says, the level from {@code --log},
 * and everything else from the defaults {@code sibarum.probe.LogConfig} describes, the file's folder included
 * ({@code $HOME/.<name>/logs}, which {@code AppHome} names, or {@code <name>.home/logs}). A runtime that wants something
 * different sets a property ({@code -Dlog.console=off}); it does not configure logging itself.
 *
 * <p><b>Launch flags first, because they are the only thing known this early.</b> {@code --automation=0} is an
 * argument, not a system property, so {@code Logging} cannot see it unless it is handed over, and the mode it implies
 * (loud, with the probe on) has to be settled before the first record, and before the probe class loads, because the
 * probe decides once, in a static initialiser.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Logs {

    /** How a host that may have no standard error points its native one at a file: no host here has to. */
    public static final Predicate<Path> HAS_STANDARD_ERROR = file -> false;

    private Logs() {
    }

    /**
     * Whether this is a driven run: a socket named at launch ({@code automation}, {@code automation.control} or
     * {@code automation.diagnostics}, as an argument or a system property), or the agent's {@code VEXELRAY_AUTOMATION}
     * environment variable: the same test {@link #start} makes for the mode.
     */
    public static boolean driven(Launch launch) {
        for (String key : new String[] {"automation", "automation.control", "automation.diagnostics"}) {
            String property = System.getProperty(key);
            if (launch.override(key) != null || (property != null && !property.isBlank())) {
                return true;
            }
        }
        String environment = System.getenv("VEXELRAY_AUTOMATION");
        return environment != null && !environment.isBlank();
    }

    /**
     * Configure logging for {@code info}'s runtime from what this launch said.
     *
     * @param redirect points this process's native standard error at the file it is given, if it has none, and says
     *                 whether it did: the GUI's host hands {@code NativePlatform}'s, since an installed windowed
     *                 build starts with none; {@link #HAS_STANDARD_ERROR} where a process always has one
     */
    public static void start(RuntimeInfo info, Launch launch, Predicate<Path> redirect) {
        Map<String, String> settings = new HashMap<>();
        // Either socket alone is a driven run too: diagnostics asked for at launch is the one run that most needs
        // the probe this mode arms, since nothing can arm it later.
        boolean named = false;
        for (String key : new String[] {"automation", "automation.control", "automation.diagnostics"}) {
            String automation = launch.override(key);
            if (automation != null) {
                settings.put(key, automation);
            }
            String property = System.getProperty(key);
            named |= automation != null || (property != null && !property.isBlank());
        }
        // And the agent's environment, read as the automation module's Driver reads it: only when the launch named no
        // socket.
        String environment = System.getenv("VEXELRAY_AUTOMATION");
        if (!named && environment != null && !environment.isBlank()) {
            settings.put("automation", environment.trim());
        }
        String level = launch.override("log");
        if (level != null) {
            settings.put("log.level", level);
        }
        Logging.configure(info.name(), null, settings);
        keepStandardError(redirect);
    }

    /**
     * Give standard error somewhere to go when the process has none, and read in what an earlier one left there.
     *
     * <p>A process may start with no standard error (an installed GUI-subsystem build does). What was only ever written
     * there would be lost, and a crash leave no trace: a native fault's report from the image's runtime, the stack
     * {@code Fatal.HALT} prints after {@code Faults} has logged its one line. So {@code System.err} becomes log
     * records, and native standard error goes to a file of this process's own, which the next start reads into the
     * log ({@link Logging#recoverStandardError}).
     */
    private static void keepStandardError(Predicate<Path> redirect) {
        LogConfig config = Logging.config();
        if (!config.fileEnabled()) {
            return;
        }
        Logging.recoverStandardError();
        Path file = config.stderrFile(ProcessHandle.current().pid());
        try {
            if (redirect.test(file)) {
                Logging.captureStandardError(file);
            }
        } catch (RuntimeException e) {
            Diagnostics.dropped("Logs.keepStandardError", "standard error kept in the log", e.toString());
        }
    }
}

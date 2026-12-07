// Copied from vexelray-framework 8cbebe2:vexelray-framework-automation/src/main/java/dev/vexelray/framework/automation/Driver.java
// Departs: only how a launch asks for sockets (ENVIRONMENT, AVAILABLE_ENVIRONMENT, resolver, available), not the
// driver around them, so every host reads the same flag, property and environment in the same order.
package dev.vexelray.runtime.automation;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Diagnostics;

import java.util.EnumSet;
import java.util.Set;
import java.util.function.Function;

/**
 * How a launch asks for the automation sockets: a flag ({@code --automation=0}), then a property
 * ({@code -Dautomation=0}), then, only when neither names any socket, the agent's environment.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Requests {

    /**
     * The environment variable an agent's shell sets so every application it launches opens its socket without a
     * flag: {@code VEXELRAY_AUTOMATION=0} for a free port. Read after the flag and the property, and only when neither
     * names any automation setting ({@link #resolver}). Where a run's socket landed is in its discovery file,
     * {@code ~/.vexelray/automation/<app>-<pid>.auto}, which {@code ottermate} reads with no {@code --port}.
     */
    public static final String ENVIRONMENT = "VEXELRAY_AUTOMATION";

    /**
     * {@link Sockets#AVAILABLE_SETTING} from the environment, read after the flag and the property:
     * {@code VEXELRAY_AUTOMATION_AVAILABLE=none} keeps every application started from that environment unreachable.
     */
    public static final String AVAILABLE_ENVIRONMENT = "VEXELRAY_AUTOMATION_AVAILABLE";

    private Requests() {
    }

    /**
     * What this run offers: {@link Sockets#AVAILABLE_SETTING} from the flag, the property, then
     * {@value #AVAILABLE_ENVIRONMENT}. A value that is not one of the words offers nothing, since whoever wrote it meant
     * to shut something.
     */
    public static Set<Capability> available(Function<String, String> flags, Function<String, String> properties,
                                            Function<String, String> environment) {
        String v = flags.apply(Sockets.AVAILABLE_SETTING);
        if (v == null) {
            v = properties.apply(Sockets.AVAILABLE_SETTING);
        }
        if (v == null) {
            v = environment.apply(AVAILABLE_ENVIRONMENT);
        }
        try {
            return Sockets.available(v);
        } catch (IllegalArgumentException e) {
            Diagnostics.dropped("Requests.available", "the automation sockets", e.getMessage() + "; offering none");
            return EnumSet.noneOf(Capability.class);
        }
    }

    /**
     * How each setting is read: the flag, then the property, and for {@link Sockets#SETTING} alone, the environment's
     * {@value #ENVIRONMENT} last.
     *
     * <p><b>The environment counts only when the launch named no socket at all.</b> {@code --automation} puts both
     * capabilities on one socket and wins over the other two ({@code Sockets.enableRequested}), so an environment value
     * filling it in beside {@code --automation.control=7000} would override the launch's own, more specific, flag.
     *
     * <p><b>A blank flag or property says nothing.</b> A generated pom passes {@code -Dautomation=${automation}} on
     * every {@code exec:exec}, empty unless the person set it, and an empty value counting as "the launch named a
     * socket" would shut the environment out of every run from a checkout.
     */
    public static Function<String, String> resolver(Function<String, String> flags,
                                                    Function<String, String> properties,
                                                    Function<String, String> environment) {
        Function<String, String> flag = unlessBlank(flags);
        Function<String, String> property = unlessBlank(properties);
        Function<String, String> launch = key -> {
            String v = flag.apply(key);
            return v != null ? v : property.apply(key);
        };
        if (!fromEnvironment(flag, property)) {
            return launch;
        }
        String fallback = environment.apply(ENVIRONMENT);
        return key -> {
            String v = launch.apply(key);
            return v == null && key.equals(Sockets.SETTING) && fallback != null && !fallback.isBlank()
                    ? fallback.trim() : v;
        };
    }

    /** Whether no flag or property names any automation setting, so {@value #ENVIRONMENT} is the one asked. */
    public static boolean fromEnvironment(Function<String, String> flags, Function<String, String> properties) {
        Function<String, String> flag = unlessBlank(flags);
        Function<String, String> property = unlessBlank(properties);
        for (String key : new String[] {Sockets.SETTING, Sockets.CONTROL_SETTING, Sockets.DIAGNOSTICS_SETTING}) {
            if (flag.apply(key) != null || property.apply(key) != null) {
                return false;
            }
        }
        return true;
    }

    private static Function<String, String> unlessBlank(Function<String, String> source) {
        return key -> {
            String v = source.apply(key);
            return v == null || v.isBlank() ? null : v;
        };
    }
}

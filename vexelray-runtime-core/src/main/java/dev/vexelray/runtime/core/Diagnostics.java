// Shape copied from vexelray 0.2.1-SNAPSHOT:vexelray-diagnostics/src/main/java/dev/vexelray/diag/Diagnostics.java
// Departs: only dropped(), recorded() and reset(), in the runtime's own package, so -core keeps to JDK + atchung.
package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Stability;
import sibarum.probe.Log;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Where the runtime says it dropped something, once per key: a delivery while stopping, a request no connection was
 * open for. A {@code WARN} in the stack's one log, and kept so a test can prove it was said.
 *
 * <p>The same contract as {@code dev.vexelray.diag.Diagnostics.dropped}, which the copied classes called. The runtime
 * keeps its own so that its core depends on nothing from the engine's repository; when vexelray-framework moves onto
 * the runtime, the two can become one.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Diagnostics {

    /** How many keys are remembered; a key identifies a call site, not the data flowing through it. */
    public static final int KEY_LIMIT = 256;

    private static final Log LOG = Log.of("runtime.diag");
    private static final String OVERFLOW_KEY = "Diagnostics/keyLimit";
    private static final Set<String> SEEN = ConcurrentHashMap.newKeySet();
    private static final List<String> RECORDED = new CopyOnWriteArrayList<>();

    private Diagnostics() {
    }

    /** Say once, for {@code key}, that {@code what} was dropped, and {@code why}. */
    public static void dropped(String key, String what, String why) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("a diagnostic needs a key to be warned once by");
        }
        if (SEEN.size() >= KEY_LIMIT && !SEEN.contains(key)) {
            if (SEEN.add(OVERFLOW_KEY)) {
                emit("diagnostics stopped remembering keys at " + KEY_LIMIT + " (first dropped: '" + key + "')");
            }
            return;
        }
        if (SEEN.add(key)) {
            emit(key + ": " + what + " — " + why);
        }
    }

    private static void emit(String message) {
        RECORDED.add(message);
        LOG.warn(message);
    }

    /** What has been said, in order. For tests. */
    public static List<String> recorded() {
        return List.copyOf(RECORDED);
    }

    /** Forget every key. For tests. */
    public static void reset() {
        SEEN.clear();
        RECORDED.clear();
    }
}

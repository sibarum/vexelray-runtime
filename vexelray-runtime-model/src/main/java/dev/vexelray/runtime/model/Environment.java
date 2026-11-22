package dev.vexelray.runtime.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What the kind of executable contributes to the model: the facts a {@code Profile} states, as data the checks read.
 * The profile SPI turns a profile into one of these ({@code Profile.environment()}); a test writes one by hand.
 *
 * @param phases       the construction phases, in order: a part is built in the latest phase of anything it takes
 * @param modes        the run modes {@code @OnMode} names
 * @param roots        what the host owns and hands out
 * @param handBacks    what a provided value hands back to the host, and by which phase
 * @param refused      types a part may not take under this profile, each with its reason; added to {@link #RUNTIME_REFUSED}
 * @param applicationMainThread whether application code may own the main thread (plan §2.3)
 * @param viewFloor    the earliest phase a view is built in, or empty when this profile cannot drive a view at all
 * @param stages       the lifecycle stages a hook may name, besides the runtime's {@link #BUILT_IN_STAGES}
 */
public record Environment(List<String> phases, List<String> modes, List<Root> roots, List<HandBack> handBacks,
                          Map<String, String> refused, boolean applicationMainThread, String viewFloor,
                          List<String> stages) {

    /** The stages every executable has (plan §2.9). */
    public static final List<String> BUILT_IN_STAGES = List.of("started", "stopping", "stopped");

    /** atchung's sender: a part that takes one declares a send on its payload's channel. */
    public static final String SENDER = "sibarum.atchung.Sender";
    /** atchung's inbox: the logic lane's, and only a component's to take. */
    public static final String INBOX = "sibarum.atchung.Inbox";
    public static final String ALL = "dev.vexelray.runtime.api.All";
    public static final String OPTIONAL = "java.util.Optional";

    /**
     * What no application part takes under any profile, each with its reason (clean-slate plan §2.2): a profile can add
     * to these and never lift one.
     */
    public static final Map<String, String> RUNTIME_REFUSED = Map.of(
            "sibarum.atchung.Atchung", "T4.5: the raw bus is not handed to an application part, because a send"
                    + " through it is one no declaration shows. Take a Sender<T> for each topic it sends on, and the"
                    + " wiring builds it",
            "dev.vexelray.runtime.core.Senders", "T4.5: Senders hands out a sender for any topic, which no"
                    + " declaration shows. Take a Sender<T> for each topic it sends on, and the wiring builds it",
            "dev.vexelray.runtime.core.Lanes", "T2.5: the lanes are the runtime's. Work that blocks is a @Job, a"
                    + " component that needs a core declares @Component(lane = ...), and nothing else picks a thread",
            "dev.vexelray.runtime.core.Disposer", "the disposer runs code at shutdown that nothing declares. A part"
                    + " that holds a resource implements AutoCloseable, and the wiring closes it",
            "java.util.concurrent.Executor", Environment.EXECUTOR,
            "java.util.concurrent.ExecutorService", Environment.EXECUTOR,
            "java.util.concurrent.ScheduledExecutorService", Environment.EXECUTOR);

    static final String EXECUTOR = "T2.5: an executor runs whatever it is handed on a thread nothing declares. Work"
            + " that blocks is a @Job, and a component that needs a core declares @Component(lane = ...)";

    public Environment {
        phases = List.copyOf(phases);
        modes = List.copyOf(modes);
        roots = List.copyOf(roots);
        handBacks = List.copyOf(handBacks);
        refused = Map.copyOf(refused);
        Objects.requireNonNull(viewFloor, "viewFloor");
        stages = List.copyOf(stages);
        if (phases.isEmpty()) {
            throw new IllegalArgumentException("an environment has at least one phase");
        }
        if (modes.isEmpty()) {
            throw new IllegalArgumentException("an environment has at least one mode");
        }
        for (Root r : roots) {
            index(phases, r.phase());
        }
        for (HandBack h : handBacks) {
            index(phases, h.lastPhase());
        }
        if (!viewFloor.isEmpty()) {
            index(phases, viewFloor);
        }
    }

    /** A phase's index in {@link #phases()}, so two compare by position, as {@code Phase.compareTo} did. */
    public int phase(String phase) {
        return index(phases, phase);
    }

    private static int index(List<String> phases, String phase) {
        int i = phases.indexOf(phase);
        if (i < 0) {
            throw new IllegalArgumentException("no phase '" + phase + "' in " + phases);
        }
        return i;
    }

    public String firstPhase() {
        return phases.get(0);
    }

    /** Whether a hook may name {@code stage}: the runtime's three, or one this profile declares. */
    public boolean knowsStage(String stage) {
        return BUILT_IN_STAGES.contains(stage) || stages.contains(stage);
    }

    /** The root for a type, or {@code null}. */
    public Root root(Type type) {
        for (Root r : roots) {
            if (r.type().equals(type.name())) {
                return r;
            }
        }
        return null;
    }

    public HandBack handBack(Type type) {
        for (HandBack h : handBacks) {
            if (h.type().equals(type.name())) {
                return h;
            }
        }
        return null;
    }

    /** Why a part may not take {@code type}, or {@code null}: the runtime's refusals first, then the profile's. */
    public String refusal(Type type) {
        String why = RUNTIME_REFUSED.get(type.name());
        return why != null ? why : refused.get(type.name());
    }

    /** Every refusal in force: the runtime's and the profile's. */
    public Map<String, String> refusals() {
        Map<String, String> out = new LinkedHashMap<>(RUNTIME_REFUSED);
        refused.forEach(out::putIfAbsent);
        return out;
    }

    /**
     * A value the host owns and hands out.
     *
     * @param type       canonical name
     * @param expression how the generated wiring reads it, over the phase method's {@code host} parameter
     * @param phase      the first phase it exists in
     * @param onMain     whether it is the main thread's (T2.2)
     * @param local      whether it is local to its runtime: a daemon takes it only by saying so (plan §2.5)
     */
    public record Root(String type, String expression, String phase, boolean onMain, boolean local) {
        public Root {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(expression, "expression");
            Objects.requireNonNull(phase, "phase");
        }
    }

    /**
     * A host default a provided value replaces.
     *
     * @param type      canonical name of what is handed back
     * @param method    the host method the wiring hands it to
     * @param lastPhase the last phase the host takes it in
     * @param why       why it is taken then, for the message when it is built too late
     */
    public record HandBack(String type, String method, String lastPhase, String why) {
        public HandBack {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(lastPhase, "lastPhase");
            Objects.requireNonNull(why, "why");
        }
    }
}

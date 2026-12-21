package dev.vexelray.runtime.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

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
 * @param viewPackages package prefixes whose messages a view hears without a crossing: its driver's own, published on
 *                     the thread the view is drained on (T2.4)
 * @param viewsOnMain  whether views are drained on one thread, the main one: then a view may take a provided value
 *                     that is not shareable, as a recipe does, since nothing it shares the value with runs beside it
 *                     (T2.6)
 * @param places       the places a flow's step may run in besides the runtime's own (flows plan §6): the GUI profile's
 *                     {@code view} and {@code timeline}; none for a headless runtime
 * @param addressed    payload types whose messages each name an address, by canonical name, each to its accessor
 *                     method (flows plan F3): what an address trigger filters by. The GUI's: {@code Addressed}, by
 *                     {@code address()}; none for a headless runtime
 */
public record Environment(List<String> phases, List<String> modes, List<Root> roots, List<HandBack> handBacks,
                          Map<String, String> refused, boolean applicationMainThread, String viewFloor,
                          List<Stage> stages, Set<String> viewPackages, boolean viewsOnMain, List<Place> places,
                          Map<String, String> addressed) {

    /**
     * The place where a profile drives its views, when it drives any: the GUI thread's widget tick. A flow's
     * {@code tell} step runs there (flows plan F3).
     */
    public static final String VIEW = "view";
    /**
     * The place a profile with a timeline has ({@link #TIMELINE}): a played step's motion runs there, and the run
     * goes on when it settles (flows plan F4).
     */
    public static final String TIMELINE_PLACE = "timeline";
    /**
     * The place where a profile that drives views reads one (flows-first FFQ5): a flow's {@code read} step runs in the
     * view's tick, as a told one does, and answers at once with what the view knows (a buffer's text, which tab is at
     * an index), so the run goes on with it. The view never waits; the run waits at most for the view's next drain.
     */
    public static final String READ = "view.read";

    /** An environment whose payloads name no address. */
    public Environment(List<String> phases, List<String> modes, List<Root> roots, List<HandBack> handBacks,
                       Map<String, String> refused, boolean applicationMainThread, String viewFloor,
                       List<Stage> stages, Set<String> viewPackages, boolean viewsOnMain, List<Place> places) {
        this(phases, modes, roots, handBacks, refused, applicationMainThread, viewFloor, stages, viewPackages,
                viewsOnMain, places, Map.of());
    }

    /** An environment that contributes no flow places. */
    public Environment(List<String> phases, List<String> modes, List<Root> roots, List<HandBack> handBacks,
                       Map<String, String> refused, boolean applicationMainThread, String viewFloor,
                       List<Stage> stages, Set<String> viewPackages, boolean viewsOnMain) {
        this(phases, modes, roots, handBacks, refused, applicationMainThread, viewFloor, stages, viewPackages,
                viewsOnMain, List.of());
    }

    /** An environment whose views, if any, have no packages of their own and are not drained on the main thread. */
    public Environment(List<String> phases, List<String> modes, List<Root> roots, List<HandBack> handBacks,
                       Map<String, String> refused, boolean applicationMainThread, String viewFloor,
                       List<Stage> stages) {
        this(phases, modes, roots, handBacks, refused, applicationMainThread, viewFloor, stages, Set.of(), false);
    }

    /** Whether {@code payload}, heard by a view, is its driver's own message, published where the view is drained. */
    public boolean viewOwns(Type payload) {
        for (String prefix : viewPackages) {
            if (payload.name().startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /** The stages every executable has (plan §2.9). */
    public static final List<String> BUILT_IN_STAGES = List.of("started", "stopping", "stopped");

    /** atchung's sender: a part that takes one declares a send on its payload's channel. */
    public static final String SENDER = "sibarum.atchung.Sender";
    /** A daemon's sender down the accept ends, to one peer or all (clean-slate plan Q23). */
    public static final String PEER_SENDER = "dev.vexelray.runtime.link.PeerSender";
    /** The peer a message from an accept end came from: a daemon's handler takes it after the message. */
    public static final String PEER = "dev.vexelray.runtime.link.Peer";
    /** atchung's inbox: the logic lane's, and only a component's to take. */
    public static final String INBOX = "sibarum.atchung.Inbox";
    /**
     * A ledger's builder (flows plan F6): a component that takes one owns the ledger of its state, which the wiring makes
     * from the state's {@code INITIAL}, declaring on it the flows' steps of that ledger before handing it over.
     */
    public static final String LEDGER_BUILDER = "sibarum.atchung.Ledger.Builder";
    public static final String ALL = "dev.vexelray.runtime.api.All";
    public static final String OPTIONAL = "java.util.Optional";
    /** The writer of a bound state (bindings plan §2.2). */
    public static final String OWNED = "dev.vexelray.runtime.api.Owned";
    /** A reader of a bound state (bindings plan §2.3). */
    public static final String LIVE = "dev.vexelray.runtime.api.Live";
    /** A view's reader of a bound state, on a timeline (bindings plan §5, B3). */
    public static final String TIMED = "dev.vexelray.runtime.kron.Timed";
    /**
     * The root a {@code Timed<T>} is built from: a profile with a timeline hands out a {@code KronBridge} (BQ10), and
     * one without has none, so a view there takes no {@code Timed}.
     */
    public static final String TIMELINE = "sibarum.kronometer.atchung.KronBridge";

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
        viewPackages = Set.copyOf(viewPackages);
        places = List.copyOf(places);
        addressed = Map.copyOf(addressed);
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
        return stage(stage) != null;
    }

    /** The stage named {@code name}, the runtime's three carrying nothing and firing once; {@code null} for none. */
    public Stage stage(String name) {
        if (BUILT_IN_STAGES.contains(name)) {
            return Stage.of(name);
        }
        for (Stage s : stages) {
            if (s.name().equals(name)) {
                return s;
            }
        }
        return null;
    }

    /**
     * A lifecycle stage as the model reads it (plan §2.9.1): its name, what it hands its hooks, and how often it fires.
     *
     * @param name    lower case words joined by {@code -}
     * @param payload the payload type's name, or empty for nothing
     * @param each    whether it fires each time, as a message, and not once
     */
    public record Stage(String name, String payload, boolean each) {

        public Stage {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(payload, "payload");
            if (each && payload.isEmpty()) {
                throw new IllegalArgumentException("stage '" + name + "' fires each time and carries nothing");
            }
        }

        /** A stage that fires once and carries nothing. */
        public static Stage of(String name) {
            return new Stage(name, "", false);
        }

        /** Whether it carries a payload. */
        public boolean carries() {
            return !payload.isEmpty();
        }
    }

    /** The flow place named {@code name}, or {@code null} when this profile contributes none so named. */
    public Place place(String name) {
        for (Place p : places) {
            if (p.name().equals(name)) {
                return p;
            }
        }
        return null;
    }

    /**
     * A place a profile contributes for a flow's steps (flows plan §6): where they run, and whether a flow may wait
     * on them.
     *
     * @param name the name a step gives it: {@code view}, {@code timeline}
     * @param told whether its steps are told and never answer (the plan's {@code tell}): the GUI thread's, which never
     *             holds a flow (flows plan §3); a timeline's steps answer when their motion settles
     */
    public record Place(String name, boolean told) {
        public Place {
            Objects.requireNonNull(name, "name");
        }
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

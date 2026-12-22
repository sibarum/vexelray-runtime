package dev.vexelray.runtime.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static dev.vexelray.runtime.model.Generator.literal;

/**
 * The generator's half for flows (flows plan F2, §5): what a wiring writes so each flow runs, from the model alone.
 *
 * <ul>
 *   <li><b>A topic per step that runs away from the coordinator</b>, a static field {@code FLOW_<n>} made by
 *       {@code Flow.asked(flow, step)}: on a state's owner or a job. It is the flow's own and never a part's, so no
 *       other part hears it, and it never crosses a link (FQ6).</li>
 *   <li><b>Its mailbox, beside what answers it</b>, written right after that part is built: on a daemon or a
 *       component that owns the state, it runs the step through the part's {@code Owned} handle and answers with the
 *       state after ({@code mutate}) or with what the step gives ({@code check}); on a job, it runs {@code run} on the
 *       job's lane and answers with the reply.</li>
 *   <li><b>A ledger's steps</b> (F6): no topic and no mailbox. The builder of the ledger a component owns is made from
 *       its state's {@code INITIAL} just before the component, each flow's step of that ledger is declared on it, and
 *       the component is handed it, so it declares its own and builds it. The coordinator runs each step on the ledger
 *       built ({@code Ledger.Builder.built()}), as a chain's step on another ledger.</li>
 *   <li><b>The coordinator</b>, built at the end of the phase its last place is built in, on its {@code @Flows}
 *       class's inbox on the logic lane, every decision a method reference and every other step an
 *       {@code ask}.</li>
 * </ul>
 *
 * <p>A flow over a part built only in some modes is not written yet: its coordinator would ask a step nobody answers.
 */
final class FlowWriter {

    static final String FLOW = "dev.vexelray.runtime.flow.Flow";
    static final String RETRIGGER = "dev.vexelray.runtime.api.Retrigger";
    static final String BRANCH = "sibarum.atchung.Branch";
    private static final String ASKED = "sibarum.atchung.Topic<" + FLOW + ".Asked>";

    private final Model model;
    private final Plan plan;
    private final Environment env;
    /** What answers a step played on the timeline (flows plan F4), in {@code vexelray-runtime-kron}. */
    static final String PLAYS = "dev.vexelray.runtime.kron.Plays";
    /** The class whose static {@code mailbox} gives a view its mailboxes, or empty when the profile drives none. */
    private final String drainer;
    /** Each step that is asked, by flow and step, to the static field holding its topic. */
    private final Map<String, String> topics = new LinkedHashMap<>();
    /** Each ledger's step (F6), by flow and step, to the field holding its handle on the ledger. */
    private final Map<String, String> ledgerSteps = new LinkedHashMap<>();
    /** Each ledger a component owns (F6), by the component and the state, to the field holding its builder. */
    private final Map<String, String> ledgers = new LinkedHashMap<>();

    FlowWriter(Model model, Plan plan, String drainer) {
        this.model = model;
        this.drainer = drainer;
        this.plan = plan;
        this.env = model.environment();
        int n = 0;
        int l = 0;
        for (Flow f : model.flows()) {
            for (Flow.Step s : steps(f)) {
                if (asked(s)) {
                    topics.put(key(f, s), "FLOW_" + n++);
                } else if (s.place() == Flow.Place.LEDGER) {
                    ledgerSteps.put(key(f, s), "FLOW_STEP_" + l++);
                }
            }
        }
        int b = 0;
        for (Plan.Step s : plan.steps()) {
            for (Plan.Arg a : s.args()) {
                if (a instanceof Plan.Arg.Ledger ledger) {
                    ledgers.put(ledgerKey(s.part(), ledger.state()), "FLOW_LEDGER_" + b++);
                }
            }
        }
    }

    /** What is not written yet, refused by name. */
    void refuse(Consumer<Problem> report) {
        for (Flow f : model.flows()) {
            for (Flow.Step s : steps(f)) {
                Part p = place(s);
                if ((asked(s) || s.place() == Flow.Place.LEDGER) && p != null
                        && !modesOf(p).containsAll(env.modes())) {
                    report.accept(new Problem(true, s.where(), "Flow '" + f.name() + "'s step '" + s.name()
                            + "' runs on " + p.name() + ", which is built only in " + modesOf(p) + ". A flow over a"
                            + " part some modes leave out is not written yet: its run would wait on a step nobody"
                            + " answers"));
                }
                boolean view = (told(s) || read(s)) && !drainer.isEmpty();
                boolean played = played(s) && timeline() != null;
                if (s.place() == Flow.Place.WAIT && s.waiting() == null
                        || s.place() == Flow.Place.PROFILE && !view && !played) {
                    report.accept(new Problem(true, s.where(), "Flow '" + f.name() + "'s step '" + s.name()
                            + "' is a " + (s.place() == Flow.Place.WAIT ? "wait that names no branches"
                                    : "step on '" + s.profile() + "'")
                            + ", which the wiring does not write: a step told on a view is (flows plan F3), one read"
                            + " on a view (flows-first FFQ5), one played on the timeline (F4), and a wait over the"
                            + " branches the processor read (flows-first P1)"));
                }
            }
        }
    }

    /** The static fields: one topic per step that is asked. */
    void fields(StringBuilder src) {
        for (Flow f : model.flows()) {
            for (Flow.Step s : steps(f)) {
                String field = topics.get(key(f, s));
                if (field != null) {
                    src.append("    /** Flow {@code ").append(f.name()).append("}'s step {@code ").append(s.name())
                            .append("}, asked. */\n")
                            .append("    private static final ").append(ASKED).append(' ').append(field).append(" = ")
                            .append(FLOW).append(".asked(").append(literal(f.name())).append(", ")
                            .append(literal(s.name())).append(");\n");
                }
            }
        }
        if (!topics.isEmpty()) {
            src.append('\n');
        }
        for (Map.Entry<String, String> l : ledgers.entrySet()) {
            String state = l.getKey().substring(l.getKey().indexOf('\n') + 1);
            src.append("    /** The builder of a component's ledger of {@code ").append(state).append("}, the flows'")
                    .append(" steps on it declared. */\n")
                    .append("    private sibarum.atchung.Ledger.Builder<").append(state).append("> ")
                    .append(l.getValue()).append(";\n");
        }
        for (Flow f : model.flows()) {
            for (Flow.Step s : steps(f)) {
                String field = ledgerSteps.get(key(f, s));
                if (field != null) {
                    src.append("    /** Flow {@code ").append(f.name()).append("}'s step {@code ").append(s.name())
                            .append("}, on the ledger of {@code ").append(s.on()).append("}. */\n")
                            .append("    private sibarum.atchung.Step<").append(s.on()).append(", ")
                            .append(s.takes()).append("> ").append(field).append(";\n");
                }
            }
        }
        if (!ledgers.isEmpty()) {
            src.append('\n');
        }
    }

    /**
     * Make the builder of {@code p}'s ledger of {@code state} from the state's {@code INITIAL}, and declare on it each
     * flow's step of that ledger (F6), before {@code p} is built with it: a ledger takes its steps before it is built,
     * and the component builds it.
     *
     * @return the field holding the builder, which {@code p} is handed
     */
    String ledger(Part p, Type state, String indent, StringBuilder src) {
        String field = ledgers.get(ledgerKey(p, state));
        src.append(indent).append(field).append(" = sibarum.atchung.Ledger.of(").append(state).append(".INITIAL);\n");
        for (Flow f : model.flows()) {
            for (Flow.Step s : steps(f)) {
                String step = ledgerSteps.get(key(f, s));
                if (step != null && place(s) == p && s.on().equals(state)) {
                    src.append(indent).append(step).append(" = ").append(field).append(".step(")
                            .append(literal(f.topic(s))).append(", ").append(s.call()).append(");\n");
                }
            }
        }
        return field;
    }

    /** How many asks a mailbox of {@code f}'s holds: a keyed flow's runs, one per key, may all move in one round. */
    private static int depth(Flow f) {
        return f.address() != null && f.address().keyed() ? Generator.KEYED_CAPACITY : Generator.CAPACITY;
    }

    /**
     * The mailboxes of every step that {@code p} answers, written after it is built.
     *
     * @param field  the field {@code p} is held in
     * @param daemon the local holding its daemon, or {@code null} for a component or a job
     * @param handle the local holding its handle on a state, by the state
     * @param value  the field holding a value the wiring built, by its type: what a step on a view is told on
     */
    List<String> answers(Part p, String field, String daemon, java.util.function.Function<Type, String> handle,
                         java.util.function.Function<Type, String> value) {
        List<String> out = new ArrayList<>();
        for (Flow f : model.flows()) {
            for (Flow.Step s : steps(f)) {
                if (!asked(s) || place(s) != p) {
                    continue;
                }
                String topic = topics.get(key(f, s));
                String answer = FLOW + ".answer(host.bus(), " + literal(f.name()) + ", asked, ";
                String mailbox = literal(p.type().name() + "#" + f.name() + "." + s.name());
                if (s.place() == Flow.Place.PROFILE) {
                    String on = p.type().equals(s.on()) ? field : value.apply(s.on());
                    String build = "asked -> " + s.call().replace("::", ".") + "(" + on + ", (" + s.takes()
                            + ") asked.request())";
                    if (read(s)) {
                        // Read in the view's tick and answered there (flows-first FFQ5); a null ends the run.
                        out.add(drainer + ".mailbox(host, " + mailbox + ", " + topic + ", asked -> " + FLOW
                                + ".answerOrStop(host.bus(), " + literal(f.name()) + ", " + literal(s.name())
                                + ", asked, " + s.call().replace("::", ".") + "(" + on + ", (" + s.takes()
                                + ") asked.request())), " + depth(f) + ");");
                        continue;
                    }
                    out.add(played(s)
                            // Built and played on the timeline; the run goes on with the ask's request once it settles.
                            ? PLAYS + ".play(" + timeline().expression() + ", " + literal(f.name()) + ", " + topic
                                    + ", " + build + ", " + depth(f) + ");"
                            : drainer + ".mailbox(host, " + mailbox + ", " + topic + ", " + build + ", "
                                    + depth(f) + ");");
                    continue;
                }
                if (p instanceof Part.Job j) {
                    String lane = j.lane().equals(Part.Job.SHARED_LANE) ? "" : literal(j.lane()) + ", ";
                    out.add(Generator.JOBS + ".effect(host, " + literal(p.type().name()) + ", " + lane + topic
                            + ", asked -> " + answer + field + ".run((" + j.request() + ") asked.request())));");
                    continue;
                }
                String state = handle.apply(s.on());
                String call = s.call().replace("::", ".") + "(";
                String in = "(" + s.takes() + ") asked.request()";
                String body = s.writes()
                        ? "{ " + state + ".update(s -> " + call + "s, " + in + ")); " + answer + state + ".get()); }"
                        : answer + call + state + ".get(), " + in + "))";
                if (daemon != null) {
                    out.add("host.daemons().mailbox(" + daemon + ", " + mailbox + ", " + topic + ", (asked, superseded)"
                            + " -> " + body + ", " + depth(f) + ");");
                } else {
                    Part.Component c = (Part.Component) p;
                    out.add(Generator.INBOXES + ".step(host, " + literal(p.type().name()) + ", " + literal(c.lane())
                            + ", " + mailbox + ", " + topic + ", asked -> " + body + ");");
                }
            }
        }
        return out;
    }

    /** The coordinators whose last place is built in {@code phase}, or whose places are all the flow's own. */
    void coordinators(String phase, StringBuilder src) {
        for (Flow f : model.flows()) {
            if (!home(f).equals(phase)) {
                continue;
            }
            String i = "        ";
            src.append(i).append(FLOW).append(".on(").append(literal(f.name())).append(", ")
                    .append(model.channel(f.trigger()).expression()).append(')');
            if (f.address() != null) {
                src.append("\n").append(i).append("        .where(t -> ").append(matches("t", f.address()))
                        .append(')');
            }
            for (Flow.Start s : f.also()) {
                src.append("\n").append(i).append("        .orOn(").append(model.channel(s.trigger()).expression());
                if (s.address() != null) {
                    src.append(", t -> ").append(matches("t", s.address()));
                }
                src.append(')');
            }
            if (f.address() != null && f.address().keyed()) {
                src.append("\n").append(i).append("        .keyed(t -> ")
                        .append(f.also().isEmpty() ? "t." + f.address().accessor() + "()" : startedAt(f, "t"))
                        .append(')');
            }
            for (Flow.Link l : f.links()) {
                boolean first = true;
                for (Flow.Step s : l.alternatives()) {
                    src.append("\n").append(i).append("        .");
                    if (s.place() == Flow.Place.WAIT) {
                        src.append(waits(f, s));
                    } else {
                        src.append(first ? "then" : "or").append('(').append(s.takes()).append(".class, ")
                                .append(place(f, s)).append(')');
                    }
                    if (s.bound() != null) {
                        src.append("\n").append(i).append("        .within(java.time.Duration.ofMillis(")
                                .append(s.bound().toMillis()).append("L))");
                    }
                    if (s.endless()) {
                        src.append("\n").append(i).append("        .forever()");
                    }
                    first = false;
                }
            }
            if (f.bound() != null) {
                src.append("\n").append(i).append("        .runWithin(java.time.Duration.ofMillis(")
                        .append(f.bound().toMillis()).append("L))");
            }
            src.append("\n").append(i).append("        ").append(f.retrigger() == Flow.Retrigger.QUEUE
                    ? ".queue(" + f.queue() + ")" : ".retrigger(" + RETRIGGER + "." + f.retrigger() + ")");
            src.append("\n").append(i).append("        .build(");
            if (onTheView(f)) {
                src.append(drainer).append(".coordinator(host)");
            } else {
                src.append(Generator.INBOXES).append(".coordinator(host, ").append(literal(f.declaring().name()))
                        .append(", ").append(literal(Part.Component.DEFAULT_LANE)).append(')');
            }
            src.append(", host.bus());\n");
        }
    }

    /**
     * Whether every place of {@code f} is a view (flows-first P3): each step told on one or read on one (FFQ5), or a
     * wait, a during's step told on one too. Its coordinator then runs on the view's own queue, the profile drainer's
     * {@code coordinator(host)}, so what it tells the view is told in the pass that dispatched what it heard; measured,
     * a coordinator on the logic
     * lane told a drag's every move a frame late. Nothing of the application's runs on the coordinator of such a flow:
     * a decision, a check, a mutation or work would, and keeps it on the lane, off the view's thread (T7.2).
     */
    private boolean onTheView(Flow f) {
        if (drainer.isEmpty()) {
            return false;
        }
        for (Flow.Step s : steps(f)) {
            if (s.place() != Flow.Place.WAIT && !told(s) && !read(s)) {
                return false;
            }
        }
        return true;
    }

    /** Whether a coordinator is written in {@code phase}, which then has a method even if it builds no part. */
    boolean writesIn(String phase) {
        return model.flows().stream().anyMatch(f -> home(f).equals(phase));
    }

    /**
     * A wait, as the coordinator's builder takes it: {@code any(...)}, {@code all(..., Join::new)}, {@code none(...)},
     * or {@code during(stream, each).until(ends...)}.
     */
    private String waits(Flow f, Flow.Step s) {
        Flow.Waiting w = s.waiting();
        if (s.waits() == Flow.Wait.DURING) {   // flows-first P3
            StringBuilder d = new StringBuilder("during(").append(branch(f, w.branches().get(0))).append(", ")
                    .append(place(f, w.each())).append(").until(");
            for (int n = 1; n < w.branches().size(); n++) {
                d.append(n == 1 ? "" : ", ").append(branch(f, w.branches().get(n)));
            }
            return d.append(')').toString();
        }
        StringBuilder b = new StringBuilder(s.waits().name().toLowerCase(java.util.Locale.ROOT)).append('(');
        for (int n = 0; n < w.branches().size(); n++) {
            b.append(n == 0 ? "" : ", ").append(branch(f, w.branches().get(n)));
        }
        if (s.waits() == Flow.Wait.ALL) {
            b.append(", ").append(w.join());
        }
        b.append(')');
        if (w.before() != null) {
            b.append(".before(").append(model.channel(w.before()).expression()).append(')');
        }
        return b.toString();
    }

    /** One branch: atchung's message branch on the payload's edge, filtered by address, arriving as its record. */
    private String branch(Flow f, Flow.Branch b) {
        String topic = model.channel(b.message()).expression();
        if (b.address() == null && b.as() == null) {
            return BRANCH + ".of(" + topic + ")";
        }
        if (b.address() != null && b.address().trigger()) {
            // At the address the run's trigger carried (flows-first P3): atchung hands the filter what the run started
            // with, which for a flow's steps is its trigger.
            String filter = "(first, m) -> java.util.Objects.equals(m." + b.address().accessor() + "(), "
                    + startedAt(f, "first") + ")";
            return BRANCH + ".ofRun(" + topic + ", " + filter + (b.as() == null ? "" : ", " + b.asCall()) + ")";
        }
        String filter = b.address() == null ? "(in, m) -> true" : "(in, m) -> " + matches("m", b.address());
        return BRANCH + ".of(" + topic + ", " + filter + (b.as() == null ? "" : ", " + b.asCall()) + ")";
    }

    /** The address of {@code v}, an {@code Object} holding one of {@code f}'s triggers, whichever started the run. */
    private static String startedAt(Flow f, String v) {
        Map<Type, String> accessors = new LinkedHashMap<>();
        for (Flow.Start s : f.starts()) {
            accessors.putIfAbsent(s.trigger(), s.address().accessor());
        }
        StringBuilder read = new StringBuilder();
        int n = 0;
        for (Map.Entry<Type, String> a : accessors.entrySet()) {
            String cast = "((" + a.getKey() + ") " + v + ")." + a.getValue() + "()";
            read.append(++n < accessors.size() ? v + " instanceof " + a.getKey() + " ? " + cast + " : " : cast);
        }
        return read.toString();
    }

    /** Whether {@code v}'s address is {@code a}: equal to it, or, for a family, under its stem. */
    private static String matches(String v, Flow.Address a) {
        String read = v + "." + a.accessor() + "()";
        return a.family()
                ? "String.valueOf(" + read + ").startsWith(" + literal(a.stem()) + ")"
                : "java.util.Objects.equals(" + read + ", " + literal(a.value()) + ")";
    }

    private String place(Flow f, Flow.Step s) {
        if (s.place() == Flow.Place.PURE) {
            return FLOW + ".decide(" + literal(s.name()) + ", " + s.call() + ")";
        }
        if (told(s)) {
            return FLOW + ".tell(" + topics.get(key(f, s)) + ")";
        }
        if (s.place() == Flow.Place.LEDGER) {   // on the ledger its owner built, which a chain's step runs on (F6)
            return FLOW + ".mutate(" + ledgers.get(ledgerKey(place(s), s.on())) + ".built(), "
                    + ledgerSteps.get(key(f, s)) + ")";
        }
        return FLOW + ".ask(" + topics.get(key(f, s)) + ")";
    }

    /** The latest phase any of the flow's places is built in, or the first phase. */
    private String home(Flow f) {
        int latest = 0;
        for (Flow.Step s : steps(f)) {
            Part p = place(s);
            if (p != null) {
                latest = Math.max(latest, env.phase(phaseOf(p)));
            }
        }
        return env.phases().get(latest);
    }

    /** The part a step runs on: its state's owner, or its job; {@code null} for the coordinator's own. */
    private Part place(Flow.Step s) {
        if (s.place() == Flow.Place.PROFILE && s.on() != null) {
            for (Part p : model.parts()) {   // the first view that is or takes what the step is told on
                if (p instanceof Part.Component c && c.view() && (c.type().equals(s.on())
                        || c.params().stream().anyMatch(q -> q.type().equals(s.on())))) {
                    return p;
                }
            }
            return null;
        }
        if (s.place() == Flow.Place.JOB) {
            return model.partOfClass(s.on());
        }
        if (s.place() == Flow.Place.LEDGER) {
            List<Part> owners = Flows.ledgerOwners(model, s.on());
            return owners.isEmpty() ? null : owners.get(0);
        }
        if (s.place() == Flow.Place.OWNER) {
            for (Part p : model.parts()) {
                for (Bound b : p.bound()) {
                    if (b.kind() == Bound.Kind.OWNS && b.state().equals(s.on())) {
                        return p;
                    }
                }
            }
        }
        return null;
    }

    private String phaseOf(Part p) {
        for (String phase : env.phases()) {
            for (Plan.Step s : plan.phase(phase)) {
                if (s.part() == p) {
                    return phase;
                }
            }
        }
        return env.firstPhase();
    }

    private java.util.Set<String> modesOf(Part p) {
        for (String phase : env.phases()) {
            for (Plan.Step s : plan.phase(phase)) {
                if (s.part() == p) {
                    return s.modes();
                }
            }
        }
        return java.util.Set.copyOf(env.modes());
    }

    /** A step told on a view: the GUI's widget tick runs it, and nothing waits (F3). */
    private static boolean told(Flow.Step s) {
        return s.place() == Flow.Place.PROFILE && s.profile().equals(Environment.VIEW) && s.on() != null;
    }

    /** A step read on a view: the GUI's widget tick runs it, and it answers at once (flows-first FFQ5). */
    private static boolean read(Flow.Step s) {
        return s.place() == Flow.Place.PROFILE && s.profile().equals(Environment.READ) && s.on() != null;
    }

    /** A step played on the timeline: its motion runs there, and the run waits for it to settle (F4). */
    private static boolean played(Flow.Step s) {
        return s.place() == Flow.Place.PROFILE && s.profile().equals(Environment.TIMELINE_PLACE) && s.on() != null;
    }

    /** The profile's timeline root, or {@code null} when it has none. */
    private Environment.Root timeline() {
        return env.root(Type.of(Environment.TIMELINE));
    }

    private static boolean asked(Flow.Step s) {
        return s.place() == Flow.Place.OWNER || s.place() == Flow.Place.JOB
                || s.place() == Flow.Place.PROFILE && s.on() != null;
    }

    private static List<Flow.Step> steps(Flow f) {
        return f.steps();
    }

    private static String key(Flow f, Flow.Step s) {
        return f.name() + "\n" + s.name();
    }

    private static String ledgerKey(Part p, Type state) {
        return p.type().name() + "\n" + state;
    }
}

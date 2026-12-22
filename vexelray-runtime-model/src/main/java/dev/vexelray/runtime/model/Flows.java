package dev.vexelray.runtime.model;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The flows plan's checks (§5), each a compile error at the flow or the step it is about.
 *
 * <ul>
 *   <li><b>Stated</b>: a flow says what a second trigger does (FQ4), and a {@code QUEUE} holds at least one; its
 *       trigger is an edge with one declared channel (T4.1); flows have names of their own, and so do the steps of
 *       one flow, since their topics are named after them.</li>
 *   <li><b>A place exists</b>: a step on a state has an owner of it in this runtime, and not one behind a link (FQ6);
 *       a ledger's step has one component that takes the builder of that ledger (F6);
 *       a step on a job names a {@code @Job} that runs on what the step hands it; a step on a profile place names one
 *       the profile contributes ({@link Environment#places()}). Whether an owner or a job exists is asked only of a
 *       complete model, since a library's may be another module's.</li>
 *   <li><b>Outcomes covered</b>: what a link gives is taken by the next link, or ends the run with an outcome the
 *       flow declares it ends with; an alternative that nothing before it gives, or that one before it in the same
 *       link already takes, never runs. Types are told apart by name: a front end lists in a step's {@code gives}
 *       each type it may give, a sealed type's permitted ones each, and {@code java.lang.Object} where it cannot
 *       say.</li>
 *   <li><b>The GUI is told or read, never waited on</b>: a step on a told place gives no outcome, so nothing waits on
 *       the view (§3), and the link after a told link of its own takes what it took (flows-first P5); a step read on
 *       the view answers in its tick with what it gives (flows-first FFQ5); and a
 *       flow whose coordinator is a daemon has no step on a profile place (FQ3).</li>
 *   <li><b>Bounded</b>: a {@code NONE} has a bound; a wait with none of its own and not said to wait forever is in a
 *       flow with a bound on the whole run; no bound is zero or less.</li>
 * </ul>
 *
 * <p><b>Steps are functions</b>, the plan's other check, reads a step's body, and nothing here does: it is the
 * annotation processor's {@code BodyCheck}, as for a ledger's steps.
 */
final class Flows {

    private final Model model;
    private final Consumer<Problem> report;

    Flows(Model model, Consumer<Problem> report) {
        this.model = model;
        this.report = report;
    }

    void run() {
        Set<String> names = new HashSet<>();
        for (Flow f : model.flows()) {
            if (!names.add(f.name())) {
                error(f.where(), "two flows are named '" + f.name() + "'. A flow's steps' topics are named after it:"
                        + " give each flow a name of its own");
            }
            flow(f);
        }
    }

    private void flow(Flow f) {
        String who = "Flow '" + f.name() + "'";
        if (f.retrigger() == null) {
            error(f.where(), who + " does not say what a second " + f.trigger().simple() + " does while a run is"
                    + " open. Say it: retrigger(IGNORE), retrigger(RESTART), queue(n) or retrigger(MANY) (flows plan"
                    + " §4, FQ4)");
        } else if (f.retrigger() == Flow.Retrigger.QUEUE && f.queue() < 1) {
            error(f.where(), who + " queues at most " + f.queue() + " triggers: a queue holds at least one");
        }
        for (Flow.Start s : f.starts()) {
            trigger(f, who, s);
        }
        overlaps(f, who);
        if (f.links().isEmpty()) {
            error(f.where(), who + " has no step. A flow is at least one step on its trigger");
            return;
        }
        if (f.bound() != null && (f.bound().isZero() || f.bound().isNegative())) {
            error(f.where(), who + " bounds its run by " + f.bound() + ": a bound is more than zero");
        }
        for (Flow.Start s : f.starts()) {
            address(f, who, s.address());
        }

        Set<String> stepNames = new HashSet<>();
        List<Flow.Step> all = f.steps();
        for (Flow.Step s : all) {
            if (!stepNames.add(s.name())) {
                error(s.where(), who + " has two steps named '" + s.name() + "'. Each step's topic is "
                        + f.topic(s) + ": give each a name of its own");
            }
            place(f, who, s);
            bounded(f, who, s);
        }
        if (f.onCancel() != null) {
            Flow.Step c = f.onCancel();
            if (!c.takes().equals(Flow.CANCELLED) && !c.takes().equals(Flow.ANY)) {
                error(c.where(), who + "'s onCancel step takes " + c.takes().simple() + ": what a cancelled run hands"
                        + " it is a Cancelled");
            }
            if (c.place() == Flow.Place.WAIT) {
                error(c.where(), who + "'s onCancel step is a wait: a cancelled run takes one step and ends");
            }
        }
        outcomes(f, who);
    }

    /** What a flow starts on: an address the profile can read, one or a family, and what keying by it asks. */
    private void address(Flow f, String who, Flow.Address a) {
        if (a == null) {
            return;
        }
        if (model.environment().addressed().isEmpty()) {
            error(f.where(), who + " starts on the address '" + a.value() + "', and this profile names no"
                    + " address on any payload: an address trigger is for a profile whose messages carry one (the"
                    + " GUI's)");
        } else if (a.value().isBlank()) {
            error(f.where(), who + " starts on a blank address: name the one address its runs start on");
        } else if (a.family() && a.stem().indexOf('.') < 1) {
            error(f.where(), who + " starts on the family '" + a.value() + "', which names no tree: a"
                    + " family is \"<tree>.<stem>.*\", every address under \"<tree>.<stem>.\"");
        }
        if (a.keyed()) {
            if (!a.family()) {
                error(f.where(), who + " is keyed by its address, and starts on one address, '" + a.value()
                        + "', so it has one key. Key a flow that starts on a family of addresses, \"<tree>.<stem>.*\"");
            }
            if (f.retrigger() == Flow.Retrigger.MANY) {
                error(f.where(), who + " is keyed by its address and MANY: a key says which runs the policy compares,"
                        + " and MANY compares none. Say IGNORE, RESTART or queue(n) for each address");
            }
        }
    }

    /** Two of a flow's triggers that one message would match: it starts one run, so one of them says nothing. */
    private void overlaps(Flow f, String who) {
        List<Flow.Start> starts = f.starts();
        for (int i = 1; i < starts.size(); i++) {
            for (int j = 0; j < i; j++) {
                Flow.Start a = starts.get(j);
                Flow.Start b = starts.get(i);
                if (a.trigger().equals(b.trigger()) && (within(a.address(), b.address())
                        || within(b.address(), a.address()))) {
                    error(f.where(), who + " starts on " + said(b) + " and on " + said(a) + ", and one message may be"
                            + " both: name each thing that starts it once");
                }
            }
        }
    }

    /** Whether every address {@code a} matches is one {@code b} does. */
    private static boolean within(Flow.Address a, Flow.Address b) {
        return b == null || a != null && (a.value().equals(b.value()) || b.family() && a.value().startsWith(b.stem()));
    }

    private static String said(Flow.Start s) {
        return s.address() == null ? "every " + s.trigger().simple()
                : s.trigger().simple() + " at '" + s.address().value() + "'";
    }

    private void trigger(Flow f, String who, Flow.Start start) {
        List<Channel> channels = model.channelsOf(start.trigger());
        if (channels.isEmpty()) {
            error(f.where(), who + " starts on " + start.trigger().simple() + ", which declares no Topic. A trigger is"
                    + " published on its own static final Topic<" + start.trigger().simple() + "> (T4.1)");
        } else if (channels.size() > 1) {
            error(f.where(), who + " starts on " + start.trigger().simple() + ", which declares " + channels.size()
                    + " Topics: a payload declares one (T4.1)");
        } else if (channels.get(0).state() && f.retrigger() != Flow.Retrigger.RESTART && !followsItsOwnStream(f, start)) {
            // A state trigger under RESTART (flows-first P5): a state means its latest value, and the GUI publishes a
            // widget's (a field's text, a tab's selection) as one, folded per address per frame. RESTART agrees: the
            // latest change gets the run and cuts the one before. IGNORE would drop the latest, and QUEUE and MANY
            // would take folded values for things that happened, each promised a run though some never arrive.
            error(f.where(), who + " starts on " + start.trigger().simple() + ", a state, and says "
                    + (f.retrigger() == null ? "no retrigger policy" : f.retrigger()) + ". A state is folded to its"
                    + " latest before it is heard, so only its latest is sure to arrive: a flow starts on one under"
                    + " RESTART, where the latest change cuts the run of the one before (search as you type), or to"
                    + " follow it as a stream, .during(Flow.heardAtTrigger(" + start.trigger().simple() + ".class), ...)"
                    + " (a drag). A change of an owned state is heard with @Changed, which may publish an edge");
        }
    }

    /**
     * Whether the flow's first link is a during over its own trigger (flows-first P3): a slider's drag, which the GUI
     * publishes as a state, the value as it moves (T3.8), started by its first change and followed to its end. Such a
     * flow may start on a state, since no change of it is heard as a thing that happened: every one, the first
     * included, is an item of the stream, folded to the last in a frame as the state is, and nothing decides on one.
     */
    private static boolean followsItsOwnStream(Flow f, Flow.Start start) {
        if (f.links().isEmpty()) {
            return false;
        }
        Flow.Step first = f.links().get(0).alternatives().get(0);
        return first.waits() == Flow.Wait.DURING && first.waiting() != null
                && first.waiting().branches().get(0).message().equals(start.trigger());
    }

    // --- places (§2) ------------------------------------------------------------------------------------------------

    private void place(Flow f, String who, Flow.Step s) {
        String step = who + "'s step '" + s.name() + "'";
        switch (s.place()) {
            case OWNER -> owner(step, s);
            case LEDGER -> ledger(step, s);
            case JOB -> job(step, s);
            case PROFILE -> {
                Environment.Place p = model.environment().place(s.profile());
                if (p == null) {
                    error(s.where(), step + " runs on the place '" + s.profile() + "', which this profile does not"
                            + " have" + (model.environment().places().isEmpty() ? " (it has none)" : ": it has "
                            + model.environment().places().stream().map(Environment.Place::name).toList())
                            + ". A step on the view or the timeline is for a profile that drives them");
                } else if (p.told() && !s.gives().isEmpty()) {
                    error(s.where(), step + " is told on '" + p.name() + "' and gives "
                            + simple(s.gives()) + ". A step there is told and never answers, so nothing waits on"
                            + " it (flows plan §3): let it give nothing, and decide on the coordinator instead");
                }
                if (s.on() != null && !viewed(s.on())) {
                    boolean played = s.profile().equals(Environment.TIMELINE_PLACE);
                    String verb = played ? "played" : s.profile().equals(Environment.READ) ? "read" : "told";
                    error(s.where(), step + " is " + verb + " on " + s.on().simple()
                            + ", which is no view, nor a value one takes that this runtime builds. A step on the "
                            + (played ? "timeline" : "view") + " runs on a @View, or on a provided value one takes, so"
                            + " it is built where views are" + (played ? ", and played on the timeline that draws them"
                            : " drained"));
                }
                if (f.daemon()) {
                    error(s.where(), step + " runs on the profile's place '" + s.profile() + "', and the flow's"
                            + " coordinator is a daemon. A flow on a daemon is one whose steps are all off the"
                            + " profile's places (FQ3): drop daemon = true");
                }
            }
            case PURE, WAIT -> {
            }
        }
    }

    /**
     * Whether {@code type} is a view, or a value one takes that this runtime builds (a provided value, a part): what a
     * step on the view may run on. A host's root is not one: the wiring holds none of its own to hand the step.
     */
    private boolean viewed(Type type) {
        boolean built = model.parts().stream().anyMatch(q -> q.type().equals(type));
        for (Part p : model.parts()) {
            if (p instanceof Part.Component c && c.view()
                    && (c.type().equals(type) || built && c.params().stream().anyMatch(q -> q.type().equals(type)))) {
                return true;
            }
        }
        return false;
    }

    private void owner(String step, Flow.Step s) {
        Type state = s.on();
        List<Part> owners = new ArrayList<>();
        for (Part p : model.parts()) {
            for (Bound b : p.bound()) {
                if (b.kind() == Bound.Kind.OWNS && b.state().equals(state)) {
                    owners.add(p);
                }
            }
        }
        if (!owners.isEmpty()) {
            return;
        }
        for (Model.Spawn sp : model.spawns()) {
            if (sp.surface().sends().contains(state)) {
                error(s.where(), step + " is on " + state.simple() + ", which is owned in the runtime '" + sp.name()
                        + "', behind a link. A flow's steps run in its own runtime (FQ6): ask that runtime with an"
                        + " edge, and take its answer");
                return;
            }
        }
        if (model.complete()) {
            error(s.where(), step + " is on " + state.simple() + ", and nothing in this runtime owns it. A step on"
                    + " a state runs where the state is owned (flows plan §2): give a part an Owned<"
                    + state.simple() + ">");
        }
    }

    /**
     * A ledger's step (flows plan F6): one component in this runtime takes the builder of the ledger of its state, so
     * the wiring knows which ledger to declare it on. Two would leave it two ledgers to choose from.
     */
    private void ledger(String step, Flow.Step s) {
        List<Part> owners = ledgerOwners(model, s.on());
        if (owners.size() > 1) {
            error(s.where(), step + " is a step of the ledger of " + s.on().simple() + ", and "
                    + owners.stream().map(Part::name).toList() + " each take a Ledger.Builder<" + s.on().simple()
                    + ">: a flow's ledger step runs on one ledger. Let one component own it");
        } else if (owners.isEmpty() && model.complete()) {
            error(s.where(), step + " is a step of the ledger of " + s.on().simple() + ", and no component in this"
                    + " runtime takes a Ledger.Builder<" + s.on().simple() + ">. A ledger's step runs on the ledger"
                    + " its owner builds (flows plan F6): let the component whose state it is take the builder");
        }
    }

    /** The components that take the builder of the ledger of {@code state}: each owns one such ledger. */
    static List<Part> ledgerOwners(Model model, Type state) {
        List<Part> owners = new ArrayList<>();
        for (Part p : model.parts()) {
            if (p instanceof Part.Component c && c.params().stream().anyMatch(q -> state.equals(q.ledger()))) {
                owners.add(p);
            }
        }
        return owners;
    }

    private void job(String step, Flow.Step s) {
        Part found = model.partOfClass(s.on());
        if (found instanceof Part.Job j) {
            if (j.job() != Part.Job.Kind.JOB) {
                error(s.where(), step + " works with " + j.name() + ", a " + j.kind() + ". A flow's work step runs a"
                        + " @Job, which answers once");
            } else if (!s.takes().equals(Flow.ANY) && !s.takes().equals(j.request())) {
                error(s.where(), step + " hands " + j.name() + " a " + s.takes().simple() + ", and it runs on "
                        + j.request().simple() + ": decide one into the other first");
            }
        } else if (found != null) {
            error(s.where(), step + " works with " + found.name() + ", a " + found.kind() + ". Work is a @Job's");
        } else if (model.complete()) {
            error(s.where(), step + " works with " + s.on().simple() + ", which is no @Job in this runtime");
        }
    }

    private void bounded(Flow f, String who, Flow.Step s) {
        String step = who + "'s step '" + s.name() + "'";
        if (s.bound() != null && (s.bound().isZero() || s.bound().isNegative())) {
            error(s.where(), step + " is bounded by " + s.bound() + ": a bound is more than zero");
        }
        if (s.place() != Flow.Place.WAIT) {
            return;
        }
        if (s.waiting() != null) {
            branches(step, s);
            for (Flow.Branch b : s.waiting().branches()) {
                if (b.address() != null && b.address().trigger()) {
                    for (Flow.Start start : f.starts()) {
                        if (start.address() == null) {
                            String t = start.trigger().simple();
                            error(s.where(), step + " hears " + b.message().simple() + " at its trigger's address, and "
                                    + who + " starts on every " + t + ", at none: start it on an address,"
                                    + (f.also().isEmpty() ? " Flow.on(" : " (") + t + ".class, \"<tree>.<widget>\")");
                        }
                    }
                }
            }
        }
        boolean closed = s.waiting() != null && s.waiting().before() != null;
        if (closed && s.waits() != Flow.Wait.NONE) {
            error(s.where(), step + " is closed by a message, before(...), and only a NONE's window is");
        }
        if (s.waits() == Flow.Wait.NONE && s.bound() == null && !closed) {
            error(s.where(), step + " waits for nothing to arrive, and says for how long nowhere. A NONE goes on"
                    + " when its bound runs out: give it one, within(...), or close it with a message, before(...)");
        } else if (!s.bounded() && f.bound() == null) {
            error(s.where(), step + " is a wait with no bound, in a flow with none on its run. Bound it,"
                    + " within(...), bound the run, runWithin(...), or say it may wait forever, forever()");
        }
    }

    /**
     * A wait's branches (flows-first P1): each heard on an edge of its own, as a trigger is; an address only on a
     * payload that carries one; an ALL over two or three, joined by a record; two branches on one edge told apart.
     */
    private void branches(String step, Flow.Step s) {
        Flow.Waiting w = s.waiting();
        if (w.branches().isEmpty()) {
            error(s.where(), step + " waits for nothing: name what it waits for");
            return;
        }
        if (s.waits() == Flow.Wait.ALL && (w.branches().size() < 2 || w.branches().size() > 3)) {
            error(s.where(), step + " waits for all of " + w.branches().size() + " branches: an ALL joins two or three"
                    + " into a record");
        }
        if (s.waits() == Flow.Wait.ALL && w.join().isEmpty()) {
            error(s.where(), step + " waits for all of its branches and names no record to join them into");
        }
        if (s.waits() == Flow.Wait.DURING) {
            during(step, s);
        }
        Set<String> plain = new HashSet<>();
        for (Flow.Branch b : w.branches()) {
            List<Channel> channels = model.channelsOf(b.message());
            if (channels.isEmpty()) {
                error(s.where(), step + " waits for " + b.message().simple() + ", which declares no Topic. What a"
                        + " wait hears is published on its own static final Topic<" + b.message().simple() + "> (T4.1)");
            } else if (channels.size() > 1) {
                error(s.where(), step + " waits for " + b.message().simple() + ", which declares " + channels.size()
                        + " Topics: a payload declares one (T4.1)");
            }
            if (b.address() != null && model.environment().addressed().isEmpty()) {
                error(s.where(), step + " waits for " + b.message().simple() + " at '" + b.address().value()
                        + "', and this profile names no address on any payload");
            }
            if (b.address() == null && !plain.add(b.message().name())) {
                error(s.where(), step + " waits for every " + b.message().simple() + " twice: tell its branches"
                        + " apart by address, or wait for it once");
            }
        }
    }

    /**
     * A stream until an end (flows-first P3, FFQ2): an end named, and a step for each item that answers nothing the run
     * waits on, so a move never waits on a round trip: told on a view, or a mutation, whose state after goes nowhere.
     */
    private void during(String step, Flow.Step s) {
        Flow.Waiting w = s.waiting();
        if (w.branches().size() < 2) {
            error(s.where(), step + " hears " + w.branches().get(0).message().simple() + " and names nothing that ends"
                    + " it, so only its bound would: say what does, until(Flow.heard(...))");
        }
        Flow.Step each = w.each();
        if (each == null) {
            error(s.where(), step + " hears a stream and names no step for each item of it");
            return;
        }
        boolean told = each.place() == Flow.Place.PROFILE && Environment.VIEW.equals(each.profile());
        boolean mutates = each.place() == Flow.Place.OWNER && each.writes();
        if (!told && !mutates) {
            error(each.where(), step + " runs '" + each.name() + "' for each item, which is " + what(each) + ". A"
                    + " during's step is told on a view, Flow.tell, or a mutation, Flow.mutate: one that answers would"
                    + " hold a run that is already waiting for its end, and what a decision gives would go nowhere");
        }
        Type item = w.branches().get(0).arrives();
        if (!each.takes().equals(item) && !each.takes().equals(Flow.ANY)) {
            error(each.where(), step + " runs '" + each.name() + "' for each " + item.simple() + ", and it takes "
                    + each.takes().simple());
        }
    }

    private static String what(Flow.Step s) {
        return switch (s.place()) {
            case PURE -> "a decision";
            case OWNER -> "a check";
            case LEDGER -> "a ledger's step";
            case JOB -> "work";
            case PROFILE -> "a step on '" + s.profile() + "'";
            case WAIT -> "a wait";
        };
    }

    // --- outcomes (§5, today's chain check) ------------------------------------------------------------------------

    private void outcomes(Flow f, String who) {
        List<Flow.Link> links = f.links();
        for (Flow.Step s : links.get(0).alternatives()) {
            if (!f.startsOn(s.takes()) && !s.takes().equals(Flow.ANY)) {
                error(s.where(), who + "'s first step '" + s.name() + "' takes " + s.takes().simple()
                        + ", and the flow starts on " + String.join(" or ", f.starts().stream()
                                .map(t -> t.trigger().simple()).distinct().toList()) + ": the first link takes the"
                        + " trigger");
            }
        }
        for (Flow.Start start : f.also().isEmpty() ? List.<Flow.Start>of() : f.starts()) {
            if (!taken(links.get(0), start.trigger())) {
                error(f.where(), who + " starts on " + said(start) + ", and its first link does not take one, so such"
                        + " a run would end as it begins: add .or(" + start.trigger().simple() + ".class, ...) to the"
                        + " first link");
            }
        }
        shadowed(who, links.get(0));
        for (int i = 1; i < links.size(); i++) {
            List<Flow.Step> before = links.get(i - 1).alternatives();
            Flow.Link link = links.get(i);
            Set<Type> given = new LinkedHashSet<>();
            before.forEach(s -> given.addAll(passes(s, before)));
            shadowed(who, link);
            if (given.contains(Flow.ANY)) {
                continue;
            }
            for (Flow.Step s : link.alternatives()) {
                if (!s.takes().equals(Flow.ANY) && !failure(s.takes()) && !given.contains(s.takes())) {
                    error(s.where(), who + "'s step '" + s.name() + "' takes " + s.takes().simple()
                            + ", and no step before it gives one" + (given.isEmpty() ? "" : " (they give "
                            + simple(List.copyOf(given)) + ")") + ", so it never runs");
                }
            }
            for (Flow.Step s : before) {
                for (Type g : passes(s, before)) {
                    if (!taken(link, g)) {
                        ends(f, who, s, g, " is taken by no step of the next link");
                    }
                }
            }
        }
        for (Flow.Step s : links.get(links.size() - 1).alternatives()) {
            for (Type g : s.gives()) {
                ends(f, who, s, g, " is what the last link gives");
            }
        }
    }

    /**
     * What the link after {@code s}, one of {@code link}'s alternatives, takes from it: what it gives; or, for a step
     * told on a profile's place that is its link's only step, what it took, unchanged (flows-first P5): a progress
     * report on the run's way, answered by nothing, which the run goes on past. A told alternative, such as
     * {@code .or(Invalid.class, tell(...))}, is a branch that reports and ends its run.
     */
    private List<Type> passes(Flow.Step s, List<Flow.Step> link) {
        Environment.Place p = s.place() == Flow.Place.PROFILE ? model.environment().place(s.profile()) : null;
        return p != null && p.told() && link.size() == 1 ? List.of(s.takes()) : s.gives();
    }

    /** An alternative that one before it in the same link already takes never runs, as a {@code catch} would not. */
    private void shadowed(String who, Flow.Link link) {
        Set<Type> taken = new HashSet<>();
        boolean any = false;
        for (Flow.Step s : link.alternatives()) {
            if (any || !taken.add(s.takes())) {
                error(s.where(), who + "'s step '" + s.name() + "' takes " + s.takes().simple() + ", which a step"
                        + " before it in the same link already takes, so it never runs");
            }
            any |= s.takes().equals(Flow.ANY);
        }
    }

    private void ends(Flow f, String who, Flow.Step s, Type outcome, String why) {
        if (f.ends().contains(Flow.ANY) || f.ends().contains(outcome) || failure(outcome)) {
            return;
        }
        error(s.where(), who + "'s step '" + s.name() + "' may give " + outcome.simple() + ", which" + why
                + ", so it ends the run, and the flow ends only with " + simple(f.ends()) + ". Take it with a step"
                + " on " + outcome.simple() + ", or let the flow end with it");
    }

    private static boolean taken(Flow.Link link, Type outcome) {
        for (Flow.Step s : link.alternatives()) {
            if (s.takes().equals(outcome) || s.takes().equals(Flow.ANY)) {
                return true;
            }
        }
        return false;
    }

    private static boolean failure(Type t) {
        return Flow.FAILURES.contains(t.name());
    }

    private static String simple(List<Type> types) {
        return types.stream().map(Type::simple).toList().toString();
    }

    private void error(Where where, String message) {
        report.accept(new Problem(true, where, message));
    }
}

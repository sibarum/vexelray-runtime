// Copied in part from vexelray-framework@65fb61e: vexelray-framework-processor/src/main/java/dev/vexelray/framework/processor/Generator.java
// Departs: the decision half only (what is built, in which phase and modes, in which order, from what), over the
// model rather than javac Elements (clean-slate plan §2.10); phases are the environment's names, compared by index;
// writing Java is left to the generator. Daemons are planned as parts.
package dev.vexelray.runtime.model;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Plans the wiring of a complete model that passed its checks.
 *
 * <ul>
 *   <li><b>Phase is inferred, never declared</b>: the latest phase of anything a part takes. The host's values carry
 *       the phase it hands them out from; a part that takes nothing is built in the first phase.</li>
 *   <li><b>One provider wins per type per mode</b>, which {@link Resolution} has checked, so here it is only which one
 *       to call in which mode.</li>
 *   <li><b>A part whose dependency is absent in a mode is absent in that mode</b>: worked out here and said as a note,
 *       rather than left as a null a phase later.</li>
 *   <li><b>Nothing is discovered</b>: a parameter is a host value, a {@code @Setting}, a component's own inbox, a sender
 *       on a declared channel, or exactly one part's. Anything else is an error naming the parameter.</li>
 *   <li><b>What the host takes back</b> has to exist by the phase the host reaches for it.</li>
 * </ul>
 */
final class Planner {

    private final Model model;
    private final Environment env;
    private final Consumer<Problem> report;
    private final List<Node> nodes = new ArrayList<>();
    /** Every type held in a field, and the nodes that may write it: one per mode, at most. */
    private final Map<Type, List<Node>> slots = new LinkedHashMap<>();
    private boolean failed;

    /** One thing the wiring builds. */
    private static final class Node {
        final Part part;
        final Set<String> declared;
        Set<String> modes;
        final List<Plan.Arg> args = new ArrayList<>();
        int phase;
        int visit;

        Node(Part part, Set<String> declared) {
            this.part = part;
            this.declared = declared;
            this.modes = new LinkedHashSet<>(declared);
        }
    }

    Planner(Model model, Consumer<Problem> report) {
        this.model = model;
        this.env = model.environment();
        this.report = report;
    }

    Plan run() {
        Resolution resolution = new Resolution(model, problem -> { });
        List<Part.Provider> providers = model.parts(Part.Provider.class);
        for (Part p : model.parts()) {
            Set<String> declared = Resolution.declared(p, env);
            if (p instanceof Part.Provider provider) {
                declared.removeIf(m -> !Resolution.winsIn(provider, m, providers, env));
                if (declared.isEmpty()) {
                    continue;   // a default backed off in every mode it exists in
                }
            }
            nodes.add(new Node(p, declared));
        }
        Map<Part, Node> byPart = new LinkedHashMap<>();
        for (Node n : nodes) {
            byPart.put(n.part, n);
            if (n.part instanceof Part.Provider provider && provider.effect()) {
                continue;   // provides nothing: no field, and nothing can take it
            }
            Type type = n.part.type();
            if (resolution.isGathered(type)) {
                continue;   // a piece of an All<T> is reached only through it
            }
            slots.computeIfAbsent(type, t -> new ArrayList<>()).add(n);
        }
        for (Node n : nodes) {
            for (Param parameter : n.part.params()) {
                Plan.Arg arg = argument(n, parameter, byPart);
                if (arg != null) {
                    n.args.add(arg);
                }
            }
        }
        if (failed) {
            return null;
        }
        narrowModes(byPart);
        List<Node> order = new ArrayList<>();
        for (Node n : nodes) {
            if (!order(n, order, new ArrayList<>(), byPart)) {
                return null;
            }
        }
        for (Node n : order) {
            handedBackInTime(n);
        }
        if (failed) {
            return null;
        }
        List<Plan.Step> steps = new ArrayList<>();
        for (Node n : order) {
            if (!n.modes.isEmpty()) {
                steps.add(new Plan.Step(n.part, env.phases().get(n.phase), n.modes, n.args));
            }
        }
        return new Plan(steps);
    }

    // --- resolving a parameter -----------------------------------------------------------------------------------

    private Plan.Arg argument(Node n, Param parameter, Map<Part, Node> byPart) {
        if (parameter.setting() != null) {
            return new Plan.Arg.FromSetting(parameter.setting(), parameter.type());
        }
        Type type = parameter.type();
        Environment.Root root = env.root(type);
        if (root != null) {
            return new Plan.Arg.FromHost(root);
        }
        if (parameter.inbox() && n.part instanceof Part.Component c && !c.view()) {
            List<Channel> hears = new ArrayList<>();
            for (Type heard : c.hears()) {
                hears.add(model.channel(heard));
            }
            return new Plan.Arg.OwnInbox(c.lane(), hears);
        }
        Type sent = parameter.sends();
        if (sent != null) {
            return new Plan.Arg.Sends(model.channel(sent), n.part);
        }
        Type down = parameter.peerSends();
        if (down != null) {
            List<String> ends = new ArrayList<>();
            for (Model.End e : model.peersTaking(down)) {
                ends.add(e.name());
            }
            return new Plan.Arg.PeerSends(model.channel(down), ends);
        }
        Type ledger = parameter.ledger();
        if (ledger != null && n.part instanceof Part.Component c && !c.view()) {
            return new Plan.Arg.Ledger(ledger);
        }
        if (ledger != null) {
            failed = true;
            error(parameter.where(), n.part.name() + " takes " + parameter.name() + ", a ledger's builder, which"
                    + " only a @Component that takes its Inbox owns (flows plan F6): the ledger runs on that inbox");
            return null;
        }
        Type bound = parameter.binds();
        if (bound != null) {
            return new Plan.Arg.Binds(bound, parameter.owns());
        }
        Type all = type.piece(Environment.ALL);
        if (all != null) {
            List<Part> pieces = new ArrayList<>();
            for (Node other : nodes) {
                if (other.part instanceof Part.Provider p && p.returns().equals(all)) {
                    pieces.add(p);
                }
            }
            pieces.sort(Comparator.comparing(p -> ((Part.Provider) p).configuration() + "." + ((Part.Provider) p).method()));
            return new Plan.Arg.Every(all, pieces);
        }
        Type optional = type.piece(Environment.OPTIONAL);
        if (optional != null) {
            return new Plan.Arg.Maybe(optional, parts(slots.getOrDefault(optional, List.of())));
        }
        List<Node> writers = slots.get(type);
        if (writers != null) {
            return new Plan.Arg.Built(type, parts(writers));
        }
        failed = true;
        if (type.primitive()) {
            error(parameter.where(), n.part.name() + " takes " + parameter.name() + ", a " + type + ", and nothing"
                    + " supplies a bare value. Bind it with @Setting");
        } else {
            error(parameter.where(), n.part.name() + " takes " + parameter.name() + ", a " + type.simple() + ", and"
                    + " nothing provides one. Write a @Provides method returning " + type.simple() + ", or take"
                    + " something the host supplies");
        }
        return null;
    }

    private static List<Part> parts(List<Node> nodes) {
        List<Part> out = new ArrayList<>();
        for (Node n : nodes) {
            out.add(n.part);
        }
        return out;
    }

    // --- modes ---------------------------------------------------------------------------------------------------

    /** Narrow each node to the modes all of its dependencies exist in, until nothing moves. Monotone, so it stops. */
    private void narrowModes(Map<Part, Node> byPart) {
        boolean moved = true;
        while (moved) {
            moved = false;
            for (Node n : nodes) {
                Set<String> modes = new LinkedHashSet<>(n.declared);
                for (Plan.Arg a : n.args) {
                    if (a instanceof Plan.Arg.Built b) {
                        Set<String> exists = new LinkedHashSet<>();
                        for (Part w : b.writers()) {
                            exists.addAll(byPart.get(w).modes);
                        }
                        modes.retainAll(exists);
                    }
                }
                if (!modes.equals(n.modes)) {
                    n.modes = modes;
                    moved = true;
                }
            }
        }
        for (Node n : nodes) {
            if (n.modes.isEmpty()) {
                failed = true;
                error(n.part.where(), n.part.name() + " is never built: in every mode it would exist in ("
                        + n.declared + "), something it takes does not. Guard its dependency to the same modes, or"
                        + " this one to fewer");
            } else if (!n.modes.equals(n.declared)) {
                note(n.part.where(), n.part.name() + " is built only in " + n.modes + ", because something it takes"
                        + " exists only there");
            }
        }
    }

    // --- phase and order -----------------------------------------------------------------------------------------

    /**
     * Depth first: a node's phase is the latest of its arguments', and it is placed after everything it needs. A node
     * met again while it is still being visited is a cycle, reported with the path that closed it.
     */
    private boolean order(Node n, List<Node> order, List<Node> path, Map<Part, Node> byPart) {
        if (n.visit == 2) {
            return true;
        }
        if (n.visit == 1) {
            StringBuilder cycle = new StringBuilder();
            for (int i = path.indexOf(n); i < path.size(); i++) {
                cycle.append(path.get(i).part.name()).append(" -> ");
            }
            failed = true;
            error(n.part.where(), "A cycle: " + cycle + n.part.name() + ". Something has to be built first, and here"
                    + " everything needs something built after it. Break it with a publish rather than a reference");
            return false;
        }
        n.visit = 1;
        path.add(n);
        int phase = 0;
        for (Plan.Arg a : n.args) {
            for (Part need : needs(a)) {
                Node m = byPart.get(need);
                if (!order(m, order, path, byPart)) {
                    return false;
                }
                phase = Math.max(phase, m.phase);
            }
            if (a instanceof Plan.Arg.FromHost h) {
                phase = Math.max(phase, env.phase(h.root().phase()));
            }
        }
        if (n.part instanceof Part.Component c && c.view() && !env.viewFloor().isEmpty()) {
            phase = Math.max(phase, env.phase(env.viewFloor()));
        }
        n.phase = phase;
        path.remove(path.size() - 1);
        n.visit = 2;
        order.add(n);
        return true;
    }

    private static List<Part> needs(Plan.Arg a) {
        return switch (a) {
            case Plan.Arg.Built b -> b.writers();
            case Plan.Arg.Every e -> e.providers();
            case Plan.Arg.Maybe m -> m.writers();
            default -> List.of();
        };
    }

    /** A value the host takes back is taken at a fixed moment, so what provides it has to be built by then. */
    private void handedBackInTime(Node n) {
        Environment.HandBack handBack = env.handBack(n.part.type());
        if (handBack != null && n.part instanceof Part.Provider && n.phase > env.phase(handBack.lastPhase())) {
            failed = true;
            error(n.part.where(), n.part.name() + " provides the " + n.part.type().simple() + ", and takes something"
                    + " that exists only from " + env.phases().get(n.phase) + ". " + handBack.why() + ", so it can be"
                    + " built only out of values that exist by " + handBack.lastPhase());
        }
    }

    private void error(Where where, String message) {
        report.accept(new Problem(true, where, message));
    }

    private void note(Where where, String message) {
        report.accept(new Problem(false, where, message));
    }
}

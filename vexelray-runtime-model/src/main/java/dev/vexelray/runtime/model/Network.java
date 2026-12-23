// Copied in part from vexelray-framework@65fb61e: vexelray-framework-processor/src/main/java/dev/vexelray/framework/processor/Channels.java
// Departs: reads the model, not javac Elements (clean-slate plan §2.10); the close hearers (CloseRequested) and the
// widget package are GUI and left for its profile; the portability rules (plan §2.5) and the binding rules (bindings
// plan §4.1) are new.
package dev.vexelray.runtime.model;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The message network, as far as declarations reach: every mailbox, every sender a part takes, every job's request
 * and reply, what {@code @Hears} lists, and every bound state, with the rules that need both ends of a channel in view.
 *
 * <ul>
 *   <li><b>T4.1</b>: every channel a part hears or sends is one declared constant, named by its payload; a key filter
 *       is on a state channel (T4.8).</li>
 *   <li><b>T2.4</b>: what a component hears is deeply immutable. A daemon's payloads are held to plan §2.5 instead.</li>
 *   <li>One job per request, and, in a complete model, a reply somebody hears.</li>
 *   <li><b>Portability</b> (clean-slate plan §2.5): what a daemon hears and sends is an intrabuf record; an ask a daemon
 *       makes carries a deadline; an edge a daemon hears carries an idempotency key. On a {@code @Local} topic, which
 *       never crosses a link, none of the three: the payload crosses a lane and nothing else, so it is held to T2.4
 *       instead, with what profiles trust and libraries vouch for (the knowledge engine's G7: a daemon hands a job a
 *       handle it owns).</li>
 *   <li><b>Bindings</b> (bindings plan §4.1): bound state is on a state channel, has one writer, and its derivations
 *       form no cycle; a read has a writer in a complete model; a derivation takes no main-thread value; a diamond
 *       across threads is a note naming its paths (BQ3).</li>
 *   <li><b>Links</b> (clean-slate plan Q7): what each {@code @Spawn} carries, derived from both runtimes' ends; a state
 *       written on both sides of a link, a topic crossing both ways and a crossing payload that is not an intrabuf
 *       record are refused; what a link carries, and what a link does not relay, are notes. A reply, a read or a
 *       derivation a spawned runtime hears or writes counts as heard or written here.</li>
 * </ul>
 */
final class Network {

    private final Model model;
    private final Consumer<Problem> report;
    /** Payloads already judged at a place, so one named in ten places is reported once per place. */
    private final Set<String> judged = new HashSet<>();

    Network(Model model, Consumer<Problem> report) {
        this.model = model;
        this.report = report;
    }

    void run() {
        ends();
        jobs();
        portability();
        bindings();
        daemons();
        links();
        peerEnds();
    }

    // --- accept and connect ends (clean-slate plan Q23, ruled A) ---------------------------------------------------

    /**
     * Each end, against this runtime alone: the peers are other programs, built apart, matched when they connect. A
     * {@code Peer} handler or a {@code PeerSender} needs an accept end, or a connect end declared many; what an end
     * carries is an intrabuf record on a channel; a connect end's lists name what this runtime sends and hears; an accept
     * end that starts closed has a part that can open it.
     */
    private void peerEnds() {
        Set<String> names = new HashSet<>();
        boolean tells = model.parts().stream().flatMap(p -> p.params().stream()).anyMatch(Network::listens);
        for (Model.End e : model.ends()) {
            if (!names.add(e.name())) {
                error(e.where(), "two ends are named '" + e.name() + "'. An end's name keys its setting and its"
                        + " LinkState: give each a name of its own");
            }
            if (e.outbox() < 0) {
                error(e.where(), e.kind() + " declares an outbox of " + e.outbox() + ": 0 or more edges");
            }
            for (Type t : concat(e.up(), e.down())) {
                if (e.up().contains(t) && e.down().contains(t)) {
                    if (!e.peered()) {
                        error(e.where(), e.kind() + " carries " + t.simple() + " both ways. A topic crosses one way,"
                                + " from the runtime that sends it to the one that hears it, but for an edge on an"
                                + " end whose messages name a peer: an accept end, or a connect end with many = true");
                    } else if (model.channelsOf(t).stream().anyMatch(Channel::state)) {
                        error(e.where(), e.kind() + " carries " + t.simple() + ", a state, both ways. A state has one"
                                + " owner across a link as in a runtime: send it one way, and what the other end"
                                + " would say of it as an edge");
                    }
                }
                if (e.codecs().get(t) == null) {
                    error(e.where(), e.kind() + " carries " + t.simple() + ", which is not an intrabuf record. What"
                            + " crosses a link is: annotate it @IntrabufMessage");
                }
                if (model.channel(t) == null && model.channelsOf(t).isEmpty()) {
                    error(e.where(), e.kind() + " carries " + t.simple() + ", which declares no Topic. A carried"
                            + " payload is published on its own static final Topic<" + t.simple() + ">");
                }
            }
            if (!e.accept() && model.complete()) {
                for (Type t : e.up()) {
                    if (e.many() ? !peerSent(t) : !sent(t)) {
                        note(e.where(), e.kind() + " carries " + t.simple() + " up, and nothing in this runtime"
                                + " sends it" + (e.many() ? " with a PeerSender" : ""));
                    }
                }
                for (Type t : e.down()) {
                    if (e.many() ? !peerHeard(t) : !heard(t)) {
                        note(e.where(), e.kind() + " carries " + t.simple() + " down, and nothing in this runtime"
                                + " hears it" + (e.many() ? " with a Peer" : ""));
                    }
                }
            }
            if (!e.open() && model.complete() && !tells) {
                error(e.where(), e.kind() + " has open = false, and nothing in this runtime can open it: a daemon that"
                        + " takes a Sender<Listen> does, with new Listen(\"" + e.name() + "\", true)");
            }
            if (e.accept() && e.up().isEmpty() && e.down().isEmpty()) {
                note(e.where(), e.kind() + " carries nothing: no daemon hears a topic with a Peer, and none takes a"
                        + " PeerSender");
            }
        }
        // A library of parts has no entry to declare an end on: each runtime that lists its parts is held to this.
        for (Part p : model.parts()) {
            for (Mailbox m : p.mailboxes()) {
                if (m.peer() && model.complete() && model.peersBringing(m.payload()).isEmpty()) {
                    error(m.where(), p.name() + "." + m.method() + "() takes the Peer that sent its "
                            + m.payload().simple() + ", and this runtime has no accept end for a peer to come by:"
                            + " declare one on its entry, @Accept(name = ...), or list it in the down of a"
                            + " @Connect(many = true)");
                }
            }
            for (Param param : p.params()) {
                if (model.complete() && listens(param) && model.ends().stream().noneMatch(Model.End::accept)) {
                    error(param.where(), p.name() + " takes " + param.name() + ", a Sender<Listen>, which opens and"
                            + " closes an accept end, and this runtime has none: declare one on its entry,"
                            + " @Accept(name = ...)");
                }
                if (param.peerSends() != null && !param.peerSends().equals(Type.UNKNOWN) && model.complete()
                        && model.peersTaking(param.peerSends()).isEmpty()) {
                    error(param.where(), p.name() + " takes " + param.name() + ", a PeerSender, and this runtime has"
                            + " no accept end to send down: declare one on its entry, @Accept(name = ...), or list"
                            + " its payload in the up of a @Connect(many = true)");
                }
            }
        }
    }

    /** Whether {@code param} sends {@code -link}'s {@code Listen}, which opens and closes an accept end (Q25). */
    private static boolean listens(Param param) {
        return param.sends() != null && param.sends().name().equals("dev.vexelray.runtime.link.Listen");
    }

    /** Whether any daemon sends {@code payload} with a {@code PeerSender}. */
    private boolean peerSent(Type payload) {
        return model.parts().stream().flatMap(p -> p.params().stream()).anyMatch(p -> payload.equals(p.peerSends()));
    }

    /** Whether any daemon hears {@code payload} with the {@code Peer} it came from. */
    private boolean peerHeard(Type payload) {
        return model.parts().stream().flatMap(p -> p.mailboxes().stream())
                .anyMatch(m -> m.peer() && payload.equals(m.payload()));
    }

    /** Whether any part sends {@code payload} with a {@code Sender}. */
    private boolean sent(Type payload) {
        for (Part p : model.parts()) {
            for (Param param : p.params()) {
                if (payload.equals(param.sends())) {
                    return true;
                }
            }
        }
        return false;
    }

    // --- daemons: pacing, bounded mailboxes, loops between them (clean-slate plan Q20, R4) ------------------------

    private static final java.util.regex.Pattern DURATION = java.util.regex.Pattern.compile("0|\\d+(ns|us|ms|s|m)");

    private void daemons() {
        for (Part.Daemon d : model.parts(Part.Daemon.class)) {
            String who = "@Daemon " + d.name();
            Part.Daemon.Pace pace = d.pace();
            duration(d, who, "frame", pace.frame(), true);
            duration(d, who, "stall", pace.stall(), false);
            duration(d, who, "busy", pace.busy(), false);
            if (pace.batch() < Part.Daemon.Pace.MAILBOXES) {
                error(d.where(), who + " limits a batch to " + pace.batch() + " deliveries. A batch is at least one"
                        + " delivery, or MAILBOXES for no limit beyond what its mailboxes hold");
            }
            for (Mailbox m : d.mailboxes()) {
                if (m.capacity() < 0 || m.capacity() == Integer.MAX_VALUE) {
                    error(m.where(), who + "'s mailbox " + m.method() + " has no bound (capacity " + m.capacity()
                            + "). A daemon takes at most what its mailboxes hold in one batch, so each holds a finite"
                            + " number: give it a capacity, or leave the default of 64 (clean-slate plan Q20)");
                }
            }
        }
        loops();
        conflicts();
    }

    private void duration(Part.Daemon d, String who, String what, String written, boolean zeroAllowed) {
        if (written.isEmpty()) {
            return;
        }
        if (!DURATION.matcher(written).matches()) {
            error(d.where(), who + "'s " + what + " is '" + written + "', which is not a duration: a whole number and a"
                    + " unit (ns, us, ms, s or m), such as 50ms or 2s");
        } else if (!zeroAllowed && written.equals("0")) {
            error(d.where(), who + "'s " + what + " is 0, and a watchdog timeout of nothing reports every batch");
        }
    }

    /**
     * Loops of topics between daemons: a daemon that sends what another hears, round to itself. The bus graph is fixed
     * at compile time, so every such loop is known here (Q20, item 5). Each is said once, as a note: paced, a loop
     * answers once a frame and the watchdog reports it busy. One whose every daemon runs back to back would spin its
     * threads flat out, and is refused.
     */
    private void loops() {
        List<Part.Daemon> daemons = model.parts(Part.Daemon.class);
        Map<Part.Daemon, List<Part.Daemon>> to = new LinkedHashMap<>();
        Map<Part.Daemon, Map<Part.Daemon, Type>> via = new HashMap<>();
        for (Part.Daemon from : daemons) {
            List<Part.Daemon> next = new ArrayList<>();
            for (Param p : from.params()) {
                Type sent = p.sends();
                if (sent == null || sent.equals(Type.UNKNOWN)) {
                    continue;
                }
                for (Part.Daemon hearer : daemons) {
                    for (Mailbox m : hearer.mailboxes()) {
                        if (m.payload().equals(sent) && !next.contains(hearer)) {
                            next.add(hearer);
                            via.computeIfAbsent(from, k -> new HashMap<>()).put(hearer, sent);
                        }
                    }
                }
            }
            to.put(from, next);
        }
        Set<Part.Daemon> said = new HashSet<>();
        for (Part.Daemon start : daemons) {
            if (said.contains(start)) {
                continue;
            }
            List<Part.Daemon> loop = shortestLoop(start, to);
            if (loop == null) {
                continue;
            }
            said.addAll(loop);
            StringBuilder chain = new StringBuilder(loop.get(0).name());
            for (int i = 0; i < loop.size(); i++) {
                Part.Daemon a = loop.get(i);
                Part.Daemon b = loop.get((i + 1) % loop.size());
                chain.append(" -").append(via.get(a).get(b).simple()).append("-> ").append(b.name());
            }
            chain.append(turn(loop));
            if (loop.stream().allMatch(d -> d.pace().backToBack())) {
                error(start.where(), "Daemons answer each other in a loop, " + chain + ", and every one runs back to"
                        + " back (frame = \"0\"), so nothing paces the loop and it can spin their threads flat out:"
                        + " let one of them keep a frame (clean-slate plan Q20)");
            } else {
                note(start.where(), "Daemons answer each other in a loop, " + chain + ". It is paced to their"
                        + " frames, and the watchdog reports a daemon found busy at every frame (clean-slate plan Q20)");
            }
        }
    }

    /**
     * What one turn of {@code loop} writes, for its note: each state a daemon of it publishes, by owning, deriving or
     * sending it, with who does (Q20, item 5: "what kinds of updates happen during the loop"). Empty when it writes no
     * state, only edges: then a turn changes nothing a reader keeps.
     */
    private String turn(List<Part.Daemon> loop) {
        List<String> said = new ArrayList<>();
        for (Part.Daemon d : loop) {
            for (Type state : states(d)) {
                said.add(state.simple() + " (" + d.name() + ")");
            }
        }
        return said.isEmpty() ? "" : "; each turn writes " + String.join(", ", said);
    }

    /** The states {@code p} publishes: those it owns or derives, then those it is given a sender of, each once. */
    private Set<Type> states(Part p) {
        Set<Type> out = new LinkedHashSet<>();
        for (Bound b : p.bound()) {
            if (b.writes()) {
                out.add(b.state());
            }
        }
        for (Param param : p.params()) {
            Type sent = param.sends();
            Channel c = sent == null ? null : model.channel(sent);
            if (c != null && c.state()) {
                out.add(sent);
            }
        }
        return out;
    }

    /**
     * Where a part writes from, in words: a daemon its own thread, a component its lane (one delivery at a time, in
     * order), a job its job lane, whose pool runs jobs side by side, and a recipe wherever its sender was handed to.
     * Which writers share a thread is {@link #thread}'s, as the binding rules decide it.
     */
    private static String from(Part p) {
        return switch (p) {
            case Part.Daemon d -> "its own thread";
            case Part.Component c -> "lane " + c.lane();
            case Part.Job j -> "its job lane";
            case Part.Provider r -> "wherever its sender is used";
        };
    }

    /** Whether two parts can be in one build: one of them is in every mode, or they share one. */
    private static boolean together(Part a, Part b) {
        if (a.modes().isEmpty() || b.modes().isEmpty()) {
            return true;
        }
        Set<String> both = new HashSet<>(a.modes());
        both.retainAll(b.modes());
        return !both.isEmpty();
    }

    /**
     * Conflicting writes (Q20, item 5: "how they might conflict with others"): a state keeps the latest message sent
     * on it, so one that parts on two threads write holds whichever arrived last, and which that is depends on timing,
     * not on the program. The binding rules already refuse two writers of a bound state (bindings plan §4.1); this is
     * the same rule for every state a part publishes, by binding it or by a sender.
     *
     * <ul>
     *   <li>Unkeyed, it is refused at the second writer: its value is a race.</li>
     *   <li>Keyed, it is a note: each writer may keep to keys of its own, which the declarations cannot show.</li>
     * </ul>
     * Two parts on one thread (two components on one lane) write in that thread's order, and parts that are never
     * in one build (in modes that do not meet) never race, so neither is said.
     */
    private void conflicts() {
        Map<Type, List<Part>> writers = new LinkedHashMap<>();
        for (Part p : model.parts()) {
            for (Type state : states(p)) {
                writers.computeIfAbsent(state, k -> new ArrayList<>()).add(p);
            }
        }
        for (Map.Entry<Type, List<Part>> e : writers.entrySet()) {
            List<Part> ps = e.getValue();
            for (int i = 1; i < ps.size(); i++) {
                Part second = ps.get(i);
                for (int j = 0; j < i; j++) {
                    Part first = ps.get(j);
                    if (!together(first, second) || bothBound(e.getKey(), first, second)
                            || oneThread(first, second)) {
                        continue;
                    }
                    race(e.getKey(), first, second);
                    j = i;      // one report per later writer
                }
            }
        }
    }

    /** Two components on one lane, which delivers one at a time, in order: the only writers that share a thread. */
    private static boolean oneThread(Part a, Part b) {
        return a instanceof Part.Component && b instanceof Part.Component && thread(a).equals(thread(b));
    }

    /** Both bind it as a writer: already refused by the binding rules, so not said twice. */
    private static boolean bothBound(Type state, Part a, Part b) {
        return a.bound().stream().anyMatch(x -> x.writes() && x.state().equals(state))
                && b.bound().stream().anyMatch(x -> x.writes() && x.state().equals(state));
    }

    private void race(Type state, Part first, Part second) {
        Channel c = model.channel(state);
        String said = state.simple() + " is written by " + first.name() + " (" + from(first) + ") and by "
                + second.name() + " (" + from(second) + "), and a state keeps the latest message sent on it";
        if (c != null && c.keyed()) {
            note(second.where(), said + ". It is keyed, so they do not conflict while each writes keys of its own;"
                    + " a key both write holds whichever arrived last (clean-slate plan Q20)");
        } else {
            error(second.where(), said + ": which one it holds depends on which thread got there last, not on the"
                    + " program. Keep one writer and have the other send it a message, or key the state so each"
                    + " writes its own (clean-slate plan Q20)");
        }
    }

    /** The shortest loop from {@code start} back to it, in order from it, or null. Breadth first. */
    private static List<Part.Daemon> shortestLoop(Part.Daemon start, Map<Part.Daemon, List<Part.Daemon>> to) {
        Map<Part.Daemon, Part.Daemon> parent = new HashMap<>();
        java.util.ArrayDeque<Part.Daemon> queue = new java.util.ArrayDeque<>(to.get(start));
        for (Part.Daemon n : to.get(start)) {
            parent.putIfAbsent(n, start);
        }
        while (!queue.isEmpty()) {
            Part.Daemon at = queue.poll();
            if (at == start) {
                List<Part.Daemon> loop = new ArrayList<>();
                Part.Daemon back = parent.get(start);
                loop.add(start);
                while (back != start) {
                    loop.add(1, back);
                    back = parent.get(back);
                }
                return loop;
            }
            for (Part.Daemon n : to.get(at)) {
                if (!parent.containsKey(n)) {
                    parent.put(n, at);
                    queue.add(n);
                }
            }
        }
        return null;
    }

    // --- T4.1, T4.8, T2.4 ----------------------------------------------------------------------------------------

    private void ends() {
        for (Part p : model.parts()) {
            for (Mailbox m : p.mailboxes()) {
                Channel c = declared(p.name() + "." + m.method() + "() hears " + m.payload().simple(), m.payload(),
                        m.where());
                if (c != null && !c.state() && !m.keys().isEmpty()) {
                    error(m.where(), "T4.8: " + p.name() + "." + m.method() + "() filters by key " + m.keys()
                            + ", and " + c.expression() + " is an edge channel. A key names the latest value of a"
                            + " state; an edge has no latest to keep");
                }
                // A view's mailbox on its driver's own message has crossed nothing: the widgets publish it on the
                // thread the view is drained on (T7.4). What else a view hears is checked as any payload.
                boolean home = p instanceof Part.Component viewer && viewer.view()
                        && model.environment().viewOwns(m.payload());
                if (!(p instanceof Part.Daemon) && !home) {
                    Value v = model.value(m.payload());
                    if (v != null && v.uncrossable() != null) {
                        error(m.where(), "T2.4: " + p.name() + "." + m.method() + "() receives "
                                + m.payload().simple() + ", and it cannot cross a lane as itself: " + v.uncrossable());
                    }
                }
            }
            for (Param parameter : p.params()) {
                Type sent = parameter.sends();
                if (sent == null) {
                    continue;
                }
                if (sent.equals(Type.UNKNOWN)) {
                    error(parameter.where(), parameter.name() + " is a Sender with no declared type argument. A"
                            + " sender is declared by what it sends: Sender<Payload>");
                    continue;
                }
                declared(p.name() + " sends " + sent.simple(), sent, parameter.where());
            }
            if (p instanceof Part.Component c) {
                for (Type heard : c.hears()) {
                    declared(c.name() + " hears " + heard.simple(), heard, c.where());
                }
                for (Type sent : c.publishes()) {
                    declared("@Publishes on " + c.name() + " lists " + sent.simple(), sent, c.where());
                }
            }
            if (p instanceof Part.Job j) {
                if (j.request() != null) {
                    declared(j.kind() + " " + j.name() + " runs on " + j.request().simple(), j.request(), j.where());
                }
                if (j.stop() != null) {
                    declared(j.kind() + " " + j.name() + " stops on " + j.stop().simple(), j.stop(), j.where());
                }
                if (j.reply() != null) {
                    declared(j.kind() + " " + j.name() + " answers with " + j.reply().simple(), j.reply(), j.where());
                }
            }
            for (Bound b : p.bound()) {
                declared(p.name() + " binds " + b.state().simple(), b.state(), b.where());
                for (Type in : b.inputs()) {
                    declared(p.name() + " derives from " + in.simple(), in, b.where());
                }
            }
        }
        for (Channel c : model.channels()) {
            if (!c.payload().declared()) {
                error(c.where(), "T4.1: the channel " + c.expression() + " carries " + c.payload() + ", which cannot"
                        + " name a channel. A message is a class or record");
            }
        }
    }

    /** The one channel of {@code payload}, or {@code null} after saying why there is none to use. */
    private Channel declared(String what, Type payload, Where at) {
        List<Channel> found = model.channelsOf(payload);
        if (found.size() == 1) {
            return found.get(0);
        }
        if (!judged.add(at.name() + "|" + payload)) {
            return null;
        }
        if (found.isEmpty()) {
            error(at, "T4.1: " + what + ", and no channel of it is declared. Declare one beside the payload or in the type enclosing it, as a"
                    + " static final Topic, state or edge");
        } else {
            List<String> names = new ArrayList<>();
            for (Channel c : found) {
                names.add(c.expression());
            }
            error(at, "T4.1: " + what + ", and " + found.size() + " channels of it are declared ("
                    + String.join(", ", names) + "). A channel is named by its payload, so a payload has one");
        }
        return null;
    }

    // --- jobs ----------------------------------------------------------------------------------------------------

    private void jobs() {
        Map<Type, Part.Job> byRequest = new LinkedHashMap<>();
        for (Part.Job j : model.parts(Part.Job.class)) {
            Part.Job first = j.request() == null ? null : byRequest.putIfAbsent(j.request(), j);
            if (first != null) {
                error(j.where(), j.kind() + " " + j.name() + " and " + first.kind() + " " + first.name() + " both run"
                        + " on " + j.request().simple() + ". A request has one part that answers it: give each a"
                        + " request type of its own");
            }
            if (model.complete() && j.reply() != null && !heard(j.reply()) && !across(j.reply(), false)) {
                String said = j.kind() + " " + j.name() + " answers with " + j.reply().simple() + ", and nothing"
                        + " in this runtime hears it";
                if (model.spawned()) {
                    note(j.where(), said + ". It runs only as a spawned runtime, so the runtime that spawns it must hear"
                            + " it, and is held to that where it spawns it");
                } else {
                    error(j.where(), said + ". A reply nobody hears is work thrown away: subscribe to it where the"
                            + " request was sent from, or answer with nothing; or, if a parent hears it and this runs"
                            + " only as a spawned runtime, say so: @VexelRuntime(spawned = true)");
                }
            }
        }
    }

    /**
     * Whether any part hears {@code payload}: a mailbox, a {@code @Hears}, a bound read or a derivation's input; or
     * whether it is the reply of a job a flow runs, which the flow's coordinator hears (flows plan §5).
     */
    private boolean heard(Type payload) {
        for (Flow f : model.flows()) {
            for (Flow.Link l : f.links()) {
                for (Flow.Step s : l.alternatives()) {
                    if (s.place() == Flow.Place.JOB && model.partOfClass(s.on()) instanceof Part.Job j
                            && payload.equals(j.reply())) {
                        return true;
                    }
                }
            }
        }
        for (Part p : model.parts()) {
            for (Mailbox m : p.mailboxes()) {
                if (m.payload().equals(payload)) {
                    return true;
                }
            }
            if (p instanceof Part.Component c && c.hears().contains(payload)) {
                return true;
            }
            for (Bound b : p.bound()) {
                if (b.reads() && b.state().equals(payload) || b.inputs().contains(payload)) {
                    return true;
                }
            }
        }
        return false;
    }

    // --- portability (clean-slate plan §2.5) ---------------------------------------------------------------------

    private void portability() {
        for (Part.Daemon d : model.parts(Part.Daemon.class)) {
            String who = "@Daemon " + d.name();
            for (Mailbox m : d.mailboxes()) {
                Channel c = model.channel(m.payload());
                if (c != null && c.local()) {
                    lane(who + " hears " + m.payload().simple(), m.payload(), m.where());
                    continue;
                }
                Value v = wire(who + " hears " + m.payload().simple(), m.payload(), m.where());
                if (v != null && c != null && !c.state() && !v.idempotencyKey()) {
                    error(m.where(), who + " hears the edge " + m.payload().simple() + ", which carries no"
                            + " idempotency key. An edge sent to a daemon is work of its own, and a retry over the"
                            + " wire must be the same request and not a second: give the record a key component"
                            + " (clean-slate plan §2.5)");
                }
            }
            for (Param parameter : d.params()) {
                Type sent = parameter.sends();
                if (sent == null || sent.equals(Type.UNKNOWN)) {
                    continue;
                }
                Channel local = model.channel(sent);
                if (local != null && local.local()) {
                    lane(who + " sends " + sent.simple(), sent, parameter.where());
                    continue;
                }
                Value v = wire(who + " sends " + sent.simple(), sent, parameter.where());
                Part.Job asked = jobOn(sent);
                if (v != null && asked != null && asked.reply() != null && !v.deadline()) {
                    error(parameter.where(), who + " asks " + asked.kind() + " " + asked.name() + " with "
                            + sent.simple() + ", which carries no deadline. Every ask a daemon makes may cross a link,"
                            + " and an ask across a link has a deadline, so a dead peer is an answer and not a wait:"
                            + " give the record a deadline component (clean-slate plan §2.5)");
                }
            }
            for (Bound b : d.bound()) {
                wire(who + " binds " + b.state().simple(), b.state(), b.where());
            }
        }
    }

    /**
     * A daemon's payload on a {@code @Local} topic: it never crosses a link, so it need not be an intrabuf record, but it
     * crosses a lane, so it is deeply immutable, or trusted, or an intrabuf record, which a daemon already shares.
     */
    private void lane(String what, Type payload, Where at) {
        Value v = model.value(payload);
        if (v == null || v.intrabuf() || v.uncrossable() == null) {
            return;
        }
        if (judged.add("lane|" + at.name() + "|" + payload)) {
            error(at, what + " on a @Local topic, so it never crosses a link, but it crosses a lane, and it cannot as"
                    + " itself: " + v.uncrossable() + ". Make it deeply immutable, or have its library vouch for the"
                    + " handle in it (dev.vexelray.runtime.spi.Vouch; T2.4)");
        }
    }

    /** What is known of a daemon's payload, or {@code null} after saying it is not an intrabuf record. */
    private Value wire(String what, Type payload, Where at) {
        Value v = model.value(payload);
        if (v != null && v.intrabuf()) {
            return v;
        }
        if (judged.add("wire|" + at.name() + "|" + payload)) {
            error(at, what + ", which is not an intrabuf record. A daemon's runtime may be another process, so what"
                    + " it hears and sends crosses a link as it is: annotate the record @IntrabufMessage (clean-slate"
                    + " plan §2.5)");
        }
        return null;
    }

    private Part.Job jobOn(Type request) {
        for (Part.Job j : model.parts(Part.Job.class)) {
            if (request.equals(j.request())) {
                return j;
            }
        }
        return null;
    }

    // --- links (clean-slate plan Q7, ruled 2026-11-29) ----------------------------------------------------------------

    /**
     * What each spawn's link carries, and what makes it wrong. Down: what a part here sends and a part of the child
     * hears; up: the reverse. A topic marked {@code @Local} is in neither runtime's surface, so it never crosses.
     */
    private void links() {
        if (model.spawns().isEmpty()) {
            return;
        }
        Surface own = Surface.of("", model);
        Set<String> names = new HashSet<>();
        for (Model.Spawn s : model.spawns()) {
            String who = "@Spawn " + s.name();
            if (!names.add(s.name())) {
                error(s.where(), "two spawns are named '" + s.name() + "'. A link has a name of its own, in its"
                        + " thread and its LinkState: give one of them @Spawn(name = ...)");
            }
            if (s.childProcess() && s.over().equals("LOCAL")) {
                error(s.where(), who + " runs as a child process, and the in-VM transport does not leave the JVM:"
                        + " over = UDS or over = TCP");
            }
            if (!s.childProcess() && s.restarts() > 0) {
                error(s.where(), who + " runs in its parent's JVM and asks for " + s.restarts() + " restart(s). An"
                        + " in-JVM runtime fails with its parent and is not restarted (clean-slate plan Q14): run it"
                        + " in = CHILD_PROCESS, or leave restarts at 0");
            }
            if (s.restarts() < 0) {
                error(s.where(), who + " asks for " + s.restarts() + " restarts; a count of restarts is 0 or more");
            }
            if (s.count() < 1) {
                error(s.where(), who + " declares a count of " + s.count() + ". A spawn runs at least once: 1 for one"
                        + " child, more to make it counted (clean-slate plan Q22)");
            }
            Surface child = s.surface();
            List<Type> down = own.carried(child);
            List<Type> up = child.carried(own);
            // The child's half of Q7: a runtime spawned only leaves to its parent what it reads and nothing in it owns,
            // and the replies nothing in it hears. Its own compilation could only note them; here they are decided.
            for (Type t : child.fromParent()) {
                if (!own.sends().contains(t)) {
                    error(s.where(), child.runtime() + " reads " + t.simple() + ", and nothing in it owns it: it runs"
                            + " only as a spawned runtime, so the runtime that spawns it must, and nothing here"
                            + " writes " + t.simple() + ". Own it here (an Owned<" + t.simple() + "> or a"
                            + " derivation), or have " + child.runtime() + " own it");
                }
            }
            for (Type t : child.toParent()) {
                if (!own.hears().contains(t)) {
                    error(s.where(), child.runtime() + " answers with " + t.simple() + ", and nothing in it hears it: it"
                            + " runs only as a spawned runtime, so the runtime that spawns it must, and nothing here"
                            + " hears " + t.simple() + ". Hear it here, where the request is sent from");
                }
            }
            Set<Type> refused = new HashSet<>();
            for (Type t : own.sends()) {
                Channel c = model.channel(t);
                if (c != null && c.state() && child.sends().contains(t) && (down.contains(t) || up.contains(t))) {
                    refused.add(t);
                    error(s.where(), t.simple() + " is written here and in " + child.runtime() + ", and " + who
                            + " carries it across. A state has one owner across a link as in a runtime, so its value"
                            + " is never a race: keep one writer, and have the other send it a message, or mark "
                            + c.expression() + " @Local so each runtime keeps its own");
                }
            }
            for (Type t : down) {
                if (up.contains(t) && refused.add(t)) {
                    Channel c = model.channel(t);
                    error(s.where(), t.simple() + " would cross " + who + " both ways: it is sent and heard here and in "
                            + child.runtime() + ". Who hears a send must not depend on where a runtime runs: split it"
                            + " into a topic for each way, or mark " + (c == null ? "its topic" : c.expression())
                            + " @Local so each runtime keeps its own");
                }
            }
            for (Type t : concat(down, up)) {
                if (refused.contains(t)) {
                    continue;
                }
                Value v = model.value(t);
                if (v != null && v.intrabuf() && !s.codecs().containsKey(t)) {
                    error(s.where(), t.simple() + " crosses " + who + ", and its intrabuf codec is not on the class"
                            + " path. The intrabuf processor writes it where the record is compiled: add"
                            + " intrabuf-processor to that module's annotation processors");
                } else if (v == null || !v.intrabuf()) {
                    error(s.where(), t.simple() + " crosses " + who + ", and is not an intrabuf record. What crosses"
                            + " a link is carried as it is: annotate the record @IntrabufMessage, or mark its topic"
                            + " @Local");
                }
            }
            if (s.isCounted()) {
                counted(s, who, up, refused);
            }
            if (down.isEmpty() && up.isEmpty()) {
                note(s.where(), who + " carries nothing: no part here sends what a part of " + child.runtime()
                        + " hears, or hears what it sends" + (s.required() ? ". A required runtime with no link to"
                        + " speak of is likely a mistake" : ""));
            } else {
                note(s.where(), who + " carries " + (down.isEmpty() ? "nothing down" : "down " + simple(down)
                        + (s.isCounted() ? " to every instance" : "")) + ", and "
                        + (up.isEmpty() ? "nothing up" : "up " + simple(up)));
            }
            relays(s, own, child.spawns(), new HashSet<>());
        }
    }

    /**
     * A counted spawn (clean-slate plan Q22): its instances each write what the spawn carries up, so a state carried
     * up has as many writers here as there are instances. Unkeyed, it holds whichever instance spoke last, the race R4
     * refuses within one runtime (Q20, item 5), and is refused here, at the spawn; keyed, each instance writes its own.
     */
    private void counted(Model.Spawn s, String who, List<Type> up, Set<Type> refused) {
        for (Type t : up) {
            Channel c = model.channel(t);
            if (c != null && c.state() && !c.keyed() && refused.add(t)) {
                error(s.where(), t.simple() + " is a state " + who + " carries up, and the spawn is counted, so each"
                        + " instance writes it and it holds whichever spoke last. Key it, by the instance or by what"
                        + " each writes (Topic.state(" + t.simple() + ".class, " + t.simple() + "::instance)), so"
                        + " each instance writes its own (clean-slate plan Q22)");
            }
        }
    }

    /** A topic between this runtime and one further away is not carried by the runtime between: links do not relay. */
    private void relays(Model.Spawn s, Surface own, List<Surface> further, Set<String> seen) {
        Surface middle = s.surface();
        for (Surface far : further) {
            if (!seen.add(far.runtime())) {
                continue;
            }
            for (Type t : concat(common(far.sends(), own.hears()), common(own.sends(), far.hears()))) {
                if (!middle.sends().contains(t) && !middle.hears().contains(t)) {
                    note(s.where(), t.simple() + " is sent in one of this runtime and " + far.runtime()
                            + " and heard in the other, and a link does not relay: " + middle.runtime()
                            + ", between them, neither hears nor sends it. Have a part of " + middle.runtime()
                            + " hear it and send it on");
                }
            }
            relays(s, own, far.spawns(), seen);
        }
    }

    /**
     * Whether a spawned runtime hears {@code payload} ({@code written} false) or writes it ({@code written} true), so
     * that it counts as heard or written here.
     */
    private boolean across(Type payload, boolean written) {
        for (Channel c : model.channelsOf(payload)) {
            if (c.local()) {
                return false;
            }
        }
        for (Model.Spawn s : model.spawns()) {
            if ((written ? s.surface().sends() : s.surface().hears()).contains(payload)) {
                return true;
            }
        }
        for (Model.End e : model.ends()) {      // a peer's, across an accept or connect end (Q23)
            if (written ? e.bringsIn(payload) : e.takesOut(payload)) {
                return true;
            }
        }
        return false;
    }

    private static List<Type> common(List<Type> a, List<Type> b) {
        List<Type> out = new ArrayList<>();
        for (Type t : a) {
            if (b.contains(t) && !out.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }

    private static List<Type> concat(List<Type> a, List<Type> b) {
        Set<Type> out = new LinkedHashSet<>(a);
        out.addAll(b);
        return List.copyOf(out);
    }

    private static String simple(List<Type> types) {
        return String.join(", ", types.stream().map(Type::simple).toList());
    }

    // --- bindings (bindings plan §4.1) ---------------------------------------------------------------------------

    private void bindings() {
        Map<Type, Part> writers = new LinkedHashMap<>();
        Map<Type, Bound> writes = new LinkedHashMap<>();
        Map<Type, List<Type>> derivedFrom = new LinkedHashMap<>();
        Resolution colour = new Resolution(model, problem -> { });
        for (Part p : model.parts()) {
            Set<Type> own = new HashSet<>();
            for (Bound b : p.bound()) {
                own.add(b.state());
            }
            for (Bound b : p.bound()) {
                Channel c = model.channel(b.state());
                if (c != null && !c.state()) {
                    error(b.where(), p.name() + " binds " + b.state().simple() + ", and " + c.expression() + " is an"
                            + " edge channel. A binding keeps a value, and only a state has one to keep: an edge is"
                            + " heard in a @Subscribe method");
                } else if (c != null && c.keyed()) {
                    error(b.where(), p.name() + " binds " + b.state().simple() + ", and " + c.expression() + " is"
                            + " keyed, so it holds one value per key. Bindings are unkeyed in v1 (bindings plan BQ1):"
                            + " hear it in a @Subscribe method, or bind an unkeyed state");
                }
                if (c == null) {
                    error(b.where(), p.name() + " binds " + b.state().simple() + ", which declares no Topic. A"
                            + " bound state is published on its own static final Topic<" + b.state().simple() + ">");
                }
                if (b.writes()) {
                    Part first = writers.putIfAbsent(b.state(), p);
                    if (first != null) {
                        error(b.where(), b.state().simple() + " has two writers, " + first.name()
                                + (writes.get(b.state()).kind() == Bound.Kind.DERIVES ? " (derived)" : "") + " and "
                                + p.name() + (b.kind() == Bound.Kind.DERIVES ? " (derived)" : "") + ". A bound state"
                                + " has one owner, so its value is never a race: keep one, and have the other send"
                                + " it a message");
                    } else {
                        writes.put(b.state(), b);
                    }
                }
                if (b.kind() == Bound.Kind.DERIVES) {
                    derivedFrom.put(b.state(), b.inputs());
                    for (Type in : b.inputs()) {
                        if (!own.contains(in) || in.equals(b.state())) {
                            error(b.where(), p.name() + " derives " + b.state().simple() + " from " + in.simple()
                                    + ", which is not one of its own bound values. A derivation reads what its part"
                                    + " binds: add a Live<" + in.simple() + "> to " + p.name());
                        }
                        String main = colour.whyOnMain(in);
                        if (main != null) {
                            error(b.where(), "T2.2: " + p.name() + " derives " + b.state().simple() + " from "
                                    + in.simple() + ", a main-thread value (" + main + "). A derivation runs in its"
                                    + " part's batch, off the main thread");
                        }
                    }
                }
            }
        }
        cycles(derivedFrom, writes);
        diamonds(derivedFrom, writers, writes);
        if (!model.complete()) {
            return;
        }
        for (Part p : model.parts()) {
            for (Bound b : p.bound()) {
                if (b.reads() && !writers.containsKey(b.state())
                        && !across(b.state(), true)) {
                    String said = p.name() + " reads " + b.state().simple() + ", and nothing in this runtime owns it";
                    if (model.spawned()) {
                        note(b.where(), said + ". It runs only as a spawned runtime, so the runtime that spawns it must"
                                + " own it, and is held to that where it spawns it");
                    } else {
                        error(b.where(), said + ". A Live<" + b.state().simple() + "> with no Owned<"
                                + b.state().simple() + "> or derivation is a value that never changes from its initial"
                                + " one; or, if a parent owns it and this runs only as a spawned runtime, say so:"
                                + " @VexelRuntime(spawned = true)");
                    }
                }
            }
        }
        for (Map.Entry<Type, Bound> e : writes.entrySet()) {
            if (e.getValue().kind() == Bound.Kind.DERIVES && e.getValue().changed().isEmpty() && !heard(e.getKey())
                    && !across(e.getKey(), false)) {
                note(e.getValue().where(), writers.get(e.getKey()).name() + " derives " + e.getKey().simple()
                        + ", and nothing in this runtime reads it");
            }
        }
    }

    /**
     * Diamonds across threads (bindings plan §3, §4.1; BQ3, ruled eventually consistent): a derivation whose inputs
     * depend on one state by two ways that reach its part on different deliveries from another thread. For a batch the
     * part can hold one way's new value and the other's old one, and derive from both. Each is a note naming both
     * paths, as an orphan is; it settles at the next batch, and consistent inputs wait for Q18.
     *
     * <p>What a part's thread computes from one delivery is consistent within its batch: an input it derives itself, or
     * another component on its lane derives (flushed in the order of their reads), is followed back to what arrived
     * from elsewhere. Two inputs that arrive as one value are one delivery, and are not a diamond.
     */
    private void diamonds(Map<Type, List<Type>> derivedFrom, Map<Type, Part> writers, Map<Type, Bound> writes) {
        for (Part p : model.parts()) {
            for (Bound b : p.bound()) {
                if (b.kind() != Bound.Kind.DERIVES) {
                    continue;
                }
                Set<String> said = new HashSet<>();
                List<Type> in = b.inputs();
                for (int i = 0; i < in.size(); i++) {
                    for (int j = i + 1; j < in.size(); j++) {
                        for (Type x : arrivals(in.get(i), p, writers, writes, derivedFrom, new HashSet<>())) {
                            for (Type y : arrivals(in.get(j), p, writers, writes, derivedFrom, new HashSet<>())) {
                                if (x.equals(y)) {
                                    continue;
                                }
                                Type source = common(x, y, derivedFrom);
                                if (source == null || !said.add(source + "|" + x + "|" + y)
                                        || said.contains(source + "|" + y + "|" + x)) {
                                    continue;
                                }
                                note(b.where(), p.name() + " derives " + b.state().simple() + " from "
                                        + in.get(i).simple() + " and " + in.get(j).simple() + ", which both follow"
                                        + " from " + source.simple() + " by two ways: "
                                        + path(source, x, derivedFrom, writers) + " -> " + p.name() + ", and "
                                        + path(source, y, derivedFrom, writers) + " -> " + p.name() + ". They reach "
                                        + p.name() + " as separate deliveries from another thread, so for a batch "
                                        + b.state().simple() + " can be derived from one new and one old (bindings"
                                        + " plan BQ3: eventually consistent, settled at the next batch). If it must"
                                        + " see them agree, derive it where both are written");
                            }
                        }
                    }
                }
            }
        }
    }

    /** The thread a part's bindings flush on: a daemon's own, or a component's lane. */
    private static String thread(Part p) {
        if (p instanceof Part.Daemon d) {
            return "daemon " + d.id();
        }
        return p instanceof Part.Component c ? "lane " + c.lane() : "part " + p.name();
    }

    /**
     * What {@code input} of {@code part} follows from that arrives from another thread: the input itself when another
     * thread writes it (or nothing in view does), what it is derived from when {@code part}'s own thread derives it,
     * and nothing when that thread owns it.
     */
    private static Set<Type> arrivals(Type input, Part part, Map<Type, Part> writers, Map<Type, Bound> writes,
                                      Map<Type, List<Type>> derivedFrom, Set<Type> seen) {
        Set<Type> out = new java.util.LinkedHashSet<>();
        if (!seen.add(input)) {
            return out;
        }
        Part writer = writers.get(input);
        if (writer == null || !thread(writer).equals(thread(part))) {
            out.add(input);
        } else if (writes.get(input).kind() == Bound.Kind.DERIVES) {
            for (Type from : derivedFrom.getOrDefault(input, List.of())) {
                out.addAll(arrivals(from, part, writers, writes, derivedFrom, seen));
            }
        }
        return out;
    }

    /** The nearest state both {@code x} and {@code y} are, or are derived from, or {@code null}. */
    private static Type common(Type x, Type y, Map<Type, List<Type>> derivedFrom) {
        Set<Type> fromY = upstream(y, derivedFrom);
        for (Type t : upstream(x, derivedFrom)) {
            if (fromY.contains(t)) {
                return t;
            }
        }
        return null;
    }

    /** {@code t} and every state it is derived from, nearest first. */
    private static Set<Type> upstream(Type t, Map<Type, List<Type>> derivedFrom) {
        Set<Type> out = new java.util.LinkedHashSet<>();
        List<Type> queue = new ArrayList<>(List.of(t));
        while (!queue.isEmpty()) {
            Type next = queue.remove(0);
            if (out.add(next)) {
                queue.addAll(derivedFrom.getOrDefault(next, List.of()));
            }
        }
        return out;
    }

    /** The derivations from {@code source} to {@code to}, each state with its writer: {@code Doc (Editor) -> ...}. */
    private static String path(Type source, Type to, Map<Type, List<Type>> derivedFrom, Map<Type, Part> writers) {
        List<Type> chain = chain(source, to, derivedFrom, new HashSet<>());
        StringBuilder s = new StringBuilder();
        for (Type t : chain == null ? List.of(to) : chain) {
            Part w = writers.get(t);
            s.append(s.isEmpty() ? "" : " -> ").append(t.simple()).append(w == null ? "" : " (" + w.name() + ")");
        }
        return s.toString();
    }

    private static List<Type> chain(Type source, Type to, Map<Type, List<Type>> derivedFrom, Set<Type> seen) {
        if (to.equals(source)) {
            return new ArrayList<>(List.of(source));
        }
        if (!seen.add(to)) {
            return null;
        }
        for (Type from : derivedFrom.getOrDefault(to, List.of())) {
            List<Type> c = chain(source, from, derivedFrom, seen);
            if (c != null) {
                c.add(to);
                return c;
            }
        }
        return null;
    }

    /** Derivations are a DAG through any parts: a cycle is reported once, with the path that closed it. */
    private void cycles(Map<Type, List<Type>> derivedFrom, Map<Type, Bound> writes) {
        Map<Type, Integer> visit = new LinkedHashMap<>();
        for (Type start : derivedFrom.keySet()) {
            List<Type> path = new ArrayList<>();
            if (cycle(start, derivedFrom, visit, path)) {
                StringBuilder chain = new StringBuilder();
                for (Type t : path) {
                    chain.append(chain.isEmpty() ? "" : " <- ").append(t.simple());
                }
                error(writes.get(path.get(0)).where(), "Derivations form a cycle, " + chain + ". A derivation's"
                        + " inputs settle before it runs, and here each waits on itself: break the cycle with an"
                        + " Owned value written in a @Changed hook");
                return;
            }
        }
    }

    private boolean cycle(Type at, Map<Type, List<Type>> derivedFrom, Map<Type, Integer> visit, List<Type> path) {
        Integer state = visit.get(at);
        if (state != null && state == 2) {
            return false;
        }
        if (state != null) {
            path.subList(0, path.indexOf(at)).clear();
            path.add(at);
            return true;
        }
        visit.put(at, 1);
        path.add(at);
        for (Type in : derivedFrom.getOrDefault(at, List.of())) {
            if (cycle(in, derivedFrom, visit, path)) {
                return true;
            }
        }
        path.remove(path.size() - 1);
        visit.put(at, 2);
        return false;
    }

    private void error(Where where, String message) {
        report.accept(new Problem(true, where, message));
    }

    private void note(Where where, String message) {
        report.accept(new Problem(false, where, message));
    }
}

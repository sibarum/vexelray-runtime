// Copied in part from vexelray-framework@65fb61e: vexelray-framework-processor/src/main/java/dev/vexelray/framework/processor/Channels.java
// Departs: reads the model, not javac Elements (clean-slate plan §2.10); the close hearers (CloseRequested) and the
// widget package are GUI and left for its profile; the portability rules (plan §2.5) and the binding rules (bindings
// plan §4.1) are new.
package dev.vexelray.runtime.model;

import java.util.ArrayList;
import java.util.HashSet;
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
 *       makes carries a deadline; an edge a daemon hears carries an idempotency key.</li>
 *   <li><b>Bindings</b> (bindings plan §4.1): bound state is on a state channel, has one writer, and its derivations
 *       form no cycle; a read has a writer in a complete model; a derivation takes no main-thread value.</li>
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
                if (!(p instanceof Part.Daemon)) {
                    Value v = model.value(m.payload());
                    if (v != null && v.unshareable() != null) {
                        error(m.where(), "T2.4: " + p.name() + "." + m.method() + "() receives "
                                + m.payload().simple() + ", and it cannot cross a lane as itself: " + v.unshareable());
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
            error(at, "T4.1: " + what + ", and no channel of it is declared. Declare one beside the payload, as a"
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
            if (model.complete() && j.reply() != null && !heard(j.reply())) {
                error(j.where(), j.kind() + " " + j.name() + " answers with " + j.reply().simple() + ", and nothing"
                        + " in this runtime hears it. A reply nobody hears is work thrown away: subscribe to it where"
                        + " the request was sent from, or answer with nothing");
            }
        }
    }

    /** Whether any part hears {@code payload}: a mailbox, a {@code @Hears}, a bound read or a derivation's input. */
    private boolean heard(Type payload) {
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
                if (b.kind() == Bound.Kind.READS && b.state().equals(payload) || b.inputs().contains(payload)) {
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
                Value v = wire(who + " hears " + m.payload().simple(), m.payload(), m.where());
                Channel c = model.channel(m.payload());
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
        if (!model.complete()) {
            return;
        }
        for (Part p : model.parts()) {
            for (Bound b : p.bound()) {
                if (b.kind() == Bound.Kind.READS && !writers.containsKey(b.state())) {
                    error(b.where(), p.name() + " reads " + b.state().simple() + ", and nothing in this runtime owns"
                            + " it. A Live<" + b.state().simple() + "> with no Owned<" + b.state().simple() + "> or"
                            + " derivation is a value that never changes from its initial one");
                }
            }
        }
        for (Map.Entry<Type, Bound> e : writes.entrySet()) {
            if (e.getValue().kind() == Bound.Kind.DERIVES && !heard(e.getKey())) {
                note(e.getValue().where(), writers.get(e.getKey()).name() + " derives " + e.getKey().simple()
                        + ", and nothing in this runtime reads it");
            }
        }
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

package dev.vexelray.runtime.model;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * What a runtime's parts send and hear, as far as a link is concerned (clean-slate plan Q7, ruled 2026-11-29): the
 * generated wiring carries it as {@code @Surface}, and a parent's model reads a child's from there.
 *
 * <p>A topic marked {@code @Local} is in neither list. The runtime's own topics (its link states, its lifecycle stages)
 * are not ends of any part, so they are in neither either.
 *
 * @param runtime the runtime's name
 * @param sends   what a part sends: a {@code Sender<T>}, a job's reply, a bound state it owns or derives
 * @param hears   what a part hears: a mailbox, {@code @Hears}, a job's request or stop, a bound state it reads
 * @param spawns     the surfaces of the runtimes it spawns in turn
 * @param fromParent for a runtime spawned only: the states it reads that nothing in it (or below it) owns, which its
 *                   parent must write (Q7, the child's half)
 * @param toParent   for a runtime spawned only: the replies it gives that nothing in it (or below it) hears, which its
 *                   parent must hear
 */
public record Surface(String runtime, List<Type> sends, List<Type> hears, List<Surface> spawns, List<Type> fromParent,
                      List<Type> toParent) {

    public Surface {
        Objects.requireNonNull(runtime, "runtime");
        sends = List.copyOf(sends);
        hears = List.copyOf(hears);
        spawns = List.copyOf(spawns);
        fromParent = List.copyOf(fromParent);
        toParent = List.copyOf(toParent);
    }

    /** A surface that needs nothing of a parent. */
    public Surface(String runtime, List<Type> sends, List<Type> hears, List<Surface> spawns) {
        this(runtime, sends, hears, spawns, List.of(), List.of());
    }

    /** A surface that spawns nothing. */
    public Surface(String runtime, List<Type> sends, List<Type> hears) {
        this(runtime, sends, hears, List.of());
    }

    /** {@code model}'s own surface, its spawns' included, in the order the model met each end. */
    public static Surface of(String runtime, Model model) {
        Set<Type> sends = new LinkedHashSet<>();
        Set<Type> hears = new LinkedHashSet<>();
        for (Part p : model.parts()) {
            for (Param param : p.params()) {
                Type sent = param.sends();
                if (sent != null && sent.declared()) {
                    sends.add(sent);
                }
            }
            for (Mailbox m : p.mailboxes()) {
                hears.add(m.payload());
            }
            if (p instanceof Part.Component c) {
                hears.addAll(c.hears());
                sends.addAll(c.publishes());
            }
            if (p instanceof Part.Job j) {
                if (j.request() != null) {
                    hears.add(j.request());
                }
                if (j.stop() != null) {
                    hears.add(j.stop());
                }
                if (j.reply() != null) {
                    sends.add(j.reply());
                }
            }
            for (Bound b : p.bound()) {
                (b.writes() ? sends : hears).add(b.state());
                hears.addAll(b.inputs());
            }
        }
        sends.removeIf(t -> local(model, t));
        hears.removeIf(t -> local(model, t));
        List<Surface> spawns = new ArrayList<>();
        for (Model.Spawn s : model.spawns()) {
            spawns.add(s.surface());
        }
        List<Type> fromParent = new ArrayList<>();
        List<Type> toParent = new ArrayList<>();
        if (model.spawned()) {
            Set<Type> below = new LinkedHashSet<>();
            Set<Type> heardBelow = new LinkedHashSet<>();
            for (Surface s : spawns) {
                below.addAll(s.sends());
                heardBelow.addAll(s.hears());
            }
            for (Part p : model.parts()) {
                for (Bound b : p.bound()) {
                    if (b.kind() == Bound.Kind.READS && !sends.contains(b.state()) && !below.contains(b.state())
                            && !local(model, b.state()) && !fromParent.contains(b.state())) {
                        fromParent.add(b.state());
                    }
                }
                if (p instanceof Part.Job j && j.reply() != null && !hears.contains(j.reply())
                        && !heardBelow.contains(j.reply()) && !local(model, j.reply()) && !toParent.contains(j.reply())) {
                    toParent.add(j.reply());
                }
            }
        }
        return new Surface(runtime, List.copyOf(sends), List.copyOf(hears), spawns, fromParent, toParent);
    }

    private static boolean local(Model model, Type payload) {
        for (Channel c : model.channelsOf(payload)) {
            if (c.local()) {
                return true;
            }
        }
        return false;
    }

    /** What crosses from this runtime to {@code to}: what a part here sends and a part there hears. */
    public List<Type> carried(Surface to) {
        List<Type> out = new ArrayList<>();
        for (Type t : sends) {
            if (to.hears().contains(t) && !out.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }

    /** Whether it sends or hears nothing. */
    public boolean empty() {
        return sends.isEmpty() && hears.isEmpty();
    }
}

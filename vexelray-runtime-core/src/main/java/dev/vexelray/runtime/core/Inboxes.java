// Copied from vexelray-framework 3aded73:vexelray-framework-shell/src/main/java/dev/vexelray/framework/shell/Inboxes.java
// Departs: the CloseRequested addressing is cut until clean-slate plan Q5 settles a generic shutdown question.
package dev.vexelray.runtime.core;

import dev.vexelray.runtime.core.Answer;
import sibarum.atchung.Inbox;
import sibarum.atchung.Sender;
import sibarum.atchung.Subscriber;
import sibarum.atchung.Topic;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * What the generated wiring calls to put a component on the logic lane ({@link Logic}): its inbox, its
 * {@code @Subscribe} methods' mailboxes, and its senders. An application does not call it: a component asks for its
 * inbox by taking an {@link Inbox} in its constructor, declares a mailbox with {@code @Subscribe}, and declares a send by
 * taking a {@link Sender} in its constructor, and the processor writes each call.
 *
 * <p><b>Not for application code, and that is a convention rather than a wall.</b> Java has no visibility between
 * "this package" and "everyone", and the generated wiring lives in the application's package, so the one door it needs
 * has to be public. It is this class: {@code Shell#inbox} is not, because an inbox an application makes by hand is
 * decided later than the wiring, and the processor cannot see it (T1.3).
 *
 * <p>Each call names the component's inbox and its lane, {@code Component.DEFAULT_LANE} for the logic lane's own share.
 * One component, one inbox, one lane: asking for it again on another lane is refused.
 */
public final class Inboxes {

    private Inboxes() {
    }

    /**
     * The inbox named {@code name} on {@code shell}'s logic lane, on {@code lane}, made the first time it is asked for.
     * {@code hears} is what the component declared it hears ({@code @Hears}, its payloads' topics); when the lane
     * starts, the inbox must be subscribed to exactly those, as well as its ledgers' own topics, or the application
     * does not start.
     *
     */
    public static Inbox of(Host shell, String name, String lane, Topic<?>... hears) {
        List<String> names = new ArrayList<>(hears.length);
        for (Topic<?> t : hears) {
            names.add(t.name());
        }
        Inbox inbox = shell.inbox(name, lane, names);
        // And the answers to its own questions, and no other part's: an Ask names its asker, and each part counts its
        // own ids, so another part's answer with the same id would be acted on as this one's.
        if (names.contains(Answer.TOPIC.name())) {
            inbox.only(Answer.TOPIC, Set.of(name));
        }
        return inbox;
    }

    /**
     * A mailbox for a component: {@code topic} delivered to {@code subscriber} on the component's inbox, at most
     * {@code capacity} edges queued (a state topic holds one message per key and cannot overflow). {@code keys}, when
     * any, are the keys of a state topic the subscription hears and the only ones it is handed (T4.8). The topic
     * is the payload's own declared constant, the one the {@code @Subscribe} method's parameter names, so its kind is the
     * one its declaration chose. {@code mailbox} is its name in the bus graph, {@code class#method}, which each
     * delivery's {@code receive} row says, so a reader following a message's cause sees which method it reached.
     */
    public static <T> void mailbox(Host shell, String component, String lane, String mailbox, Topic<T> topic,
                                   Subscriber<T> subscriber, int capacity, String... keys) {
        shell.inbox(component, lane).subscribe(mailbox, topic, subscriber, capacity,
                keys.length == 0 ? null : Set.of(keys));
    }

    /**
     * The inbox a {@code @Flows} class's coordinators share, on {@code lane} (flows plan F2). It declares nothing it
     * hears: everything it is subscribed to is its flows' own ledgers' (each trigger, each answer, each run's chain),
     * which the generated wiring wrote, so the {@code @Hears} check has nothing to hold it to.
     */
    public static Inbox coordinator(Host shell, String name, String lane) {
        return shell.inbox(name, lane);
    }

    /**
     * A flow's step on a component that owns the state it is on (flows plan F2): {@code topic}, the step's own, heard
     * on the component's inbox. Like a bound state's, it is the wiring's subscription and not one {@code @Hears}
     * lists, so a component that declares what it hears is not held to it.
     */
    public static <T> void step(Host shell, String component, String lane, String mailbox, Topic<T> topic,
                                Subscriber<T> subscriber) {
        mailbox(shell, component, lane, mailbox, topic, subscriber, Daemons.CAPACITY);
        shell.wiringHears(component, topic.name());
    }

    /**
     * A component's hook for {@code stage}, handed its payload: the generated call for a hook method on a component
     * that takes the stage's payload. For a stage that fires once it is registered with the lifecycle, run on the
     * thread that fires it. For one that fires each time it is a mailbox on the component's inbox: heard on its lane in
     * arrival order with the rest of its mail, one delivery at a time, and a hook that throws is a fault, as a delivery
     * that throws is (clean-slate plan §2.9.1, A4).
     */
    public static <P> void hook(Host shell, String component, String lane, String stage, Class<P> payload,
                                java.util.function.Consumer<P> hook) {
        Lifecycle lifecycle = shell.lifecycle();
        if (lifecycle.stage(stage).fires() == Lifecycle.Fires.EACH) {
            mailbox(shell, component, lane, component + "#stage:" + stage, lifecycle.topic(stage, payload),
                    hook::accept, Daemons.CAPACITY);
        } else {
            lifecycle.on(stage, component, payload, hook);
        }
    }

    /** As {@link #hook(Host, String, String, String, Class, java.util.function.Consumer)}, for a hook that takes nothing. */
    public static void hook(Host shell, String component, String lane, String stage, Runnable hook) {
        Lifecycle lifecycle = shell.lifecycle();
        Lifecycle.Stage s = lifecycle.stage(stage);
        if (s.fires() == Lifecycle.Fires.EACH) {
            each(shell, component, lane, s, hook);
        } else {
            lifecycle.on(stage, component, hook);
        }
    }

    private static <P> void each(Host shell, String component, String lane, Lifecycle.Stage s, Runnable hook) {
        @SuppressWarnings("unchecked")
        Class<P> payload = (Class<P>) s.payload();
        mailbox(shell, component, lane, component + "#stage:" + s.name(), shell.lifecycle().topic(s.name(), payload),
                p -> hook.run(), Daemons.CAPACITY);
    }

    /**
     * A sender on {@code topic} for a component: what it sends through it is its own, queued for the round after the
     * one it was sent in, in the order it sent (ROADMAP fork 5: a send is declared by taking the sender). The topic is
     * the payload's own declared constant, which is how the processor found it from the sender's type.
     */
    public static <T> Sender<T> sender(Host shell, String component, String lane, Topic<T> topic) {
        return shell.inbox(component, lane).sender(topic);
    }
}

// Copied from vexelray-gui 4e5555ae:vexelray-gui-automation/src/main/java/dev/vexelray/gui/automation/Hearing.java
// Departs: its wait is its own constant rather than the GUI driver's await, which it equals; what the GUI's verbs
// call from another package is public.
package dev.vexelray.runtime.automation;

import sibarum.atchung.Atchung;
import sibarum.atchung.Subscriber;
import sibarum.atchung.Subscription;
import sibarum.atchung.Topic;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * The reactive half of automation: {@code hear}, {@code heard}, {@code await heard} and {@code unhear}, over the
 * messages a program sends on its bus (vexelray-framework docs/TODO.md, <i>One seam carries three of the four
 * differentiators</i>, ruled 2026-11-16).
 *
 * <p>{@code await} waits on a landmark's accessible name, which is what an application <em>shows</em>. That is the
 * right thing to wait on when the state is shown, and the wrong one when it is not: a save that finished, an answer
 * a job sent back, a message one part sent another. Those are messages, and a script waits on a message by hearing its
 * topic before doing what provokes it, and then waiting for it to arrive:
 *
 * {@snippet :
 * hear Saved
 * key CTRL+S
 * await heard Saved notes.txt      // ok Saved[path=C:\work\notes.txt, bytes=1210]
 * }
 *
 * <p><b>Only a channel the program declares can be named.</b> The names are the {@code topic} lines of the bus graph
 * the processor wrote ({@link BusGraph}), and the topics are the constants the generated wiring hands over beside it,
 * so a misspelt name is refused at once, naming the close ones, rather than heard forever and never arriving. A name
 * is the payload's canonical name, or any whole tail of it that picks out one topic: {@code Saved},
 * {@code Messages.Saved}, {@code dev.example.Messages.Saved}.
 *
 * <p><b>The recorder is the driver's mailbox.</b> Each topic heard has one, bounded at {@link #CAPACITY} messages,
 * that drops its oldest when full and counts what it dropped, so a reply can say how many. A pumped mailbox
 * ({@code Pump}) would put the hand-off in atchung, but its lossy policies are silent by design
 * ({@code Backpressure.DROP_OLDEST}: "nothing reports how many were dropped"), and the alternatives to losing are
 * stopping the application ({@code FAIL}) or making it wait on an agent ({@code BLOCK}), neither of which an instrument
 * may do. So the subscription is an inline one whose whole body is the enqueue a mailbox does on the sender's thread:
 * a lock, a store into a ring allocated when hearing began, and a counter. Nothing is rendered, matched or allocated
 * there. A keyed hearing tests the key there too, as atchung's own {@code Inbox} filters by key before it queues, so a
 * message for another key never takes room.
 *
 * <p><b>Everything else runs on the asking connection's thread</b>, the driver's: rendering, matching and waiting.
 * A message is rendered with its own {@code toString}, which for a record is its fields, so nothing reflects. It is
 * rendered when it is read rather than when it is sent, which for a record, immutable, is the same text; a line
 * break in it is written as {@code \n}, since a line that is only {@code .} would end the reply.
 *
 * <p><b>Process-wide, like the flight recorder.</b> The bus is the program's, not a connection's, so what one
 * connection began hearing another can read: {@code ottermate hear X} and a later {@code ottermate await heard X} are
 * two connections. {@link #close} tears every subscription down, and the framework's driver closes this when it
 * closes. Reading is not driving, so none of these verbs needs the hand; they are remote control's, beside
 * {@code await}, because they are how a script waits.
 */
public final class Hearing implements AutoCloseable {

    /**
     * How many unread messages one topic's recorder holds before it drops its oldest.
     *
     * <p>Enough for a burst a script provokes with one gesture (a folder listed into rows, a drag's every step), and
     * few enough that a recorder left running holds little: each slot keeps a message, and a message may carry a file's
     * contents. A topic that sends more than this between two reads is one to hear with a key, or to read sooner.
     */
    public static final int CAPACITY = 256;

    /**
     * How long {@code await heard} waits: what {@code await} waits for a landmark, for the same reason. It is waiting
     * on application work, a job's answer, and that can be seconds.
     */
    public static final long AWAIT_TIMEOUT_MS = 30_000L;

    /** A program that declared nothing to hear: every verb says so. */
    public static final Hearing NONE = new Hearing();

    public static final String HELP = String.join("\n",
            "hear                     what is being heard: each topic, its key, unread and dropped",
            "hear <topic> [key]       record every message sent on a topic the bus graph declares, from now on;",
            "                         a key narrows an addressed topic to one key. Holds " + CAPACITY
                    + ", dropping the oldest",
            "heard <topic>            the messages heard and not yet read, oldest first, and how many were dropped",
            "await heard <topic> [text]",
            "                         wait for a message whose rendering contains text (any, with none); it and",
            "                         those before it are read",
            "unhear [topic]           stop hearing a topic, or every one");

    private final Atchung bus;
    /** Every topic the graph declares, by name, sorted; mapped to its constant, or {@code null} for one not handed over. */
    private final Map<String, Topic<?>> declared;
    /** Why there is nothing to hear, when {@link #bus} is {@code null}. */
    private final String none;
    private final long awaitTimeoutMs;
    /** What is being heard, by topic name, in the order hearing began. Guarded by itself. */
    private final Map<String, Recording<?>> hearing = new LinkedHashMap<>();
    /** Guarded by {@link #hearing}. */
    private boolean closed;

    /**
     * The topics {@code busGraph} declares, heard on {@code bus}.
     *
     * @param busGraph the bus-graph text the processor wrote ({@link BusGraph#HEADER} first): its {@code topic} lines
     *                 are the names that can be heard
     * @param topics   the constants of those topics, as the generated wiring hands them over. A topic the graph
     *                 declares and this does not hold is refused when named, saying so; one this holds and the graph
     *                 does not declare cannot be named
     * @throws IllegalArgumentException when {@code busGraph} is not a version-2 graph ({@link BusGraph#declare})
     */
    public Hearing(Atchung bus, String busGraph, Collection<? extends Topic<?>> topics) {
        this(bus, busGraph, topics, AWAIT_TIMEOUT_MS);
    }

    /** With a shorter wait, so a test of a wait that runs out does not take thirty seconds. */
    Hearing(Atchung bus, String busGraph, Collection<? extends Topic<?>> topics, long awaitTimeoutMs) {
        this.bus = Objects.requireNonNull(bus, "bus");
        Objects.requireNonNull(topics, "topics");
        Map<String, Topic<?>> byName = new TreeMap<>();
        for (Topic<?> t : topics) {
            byName.put(t.name(), t);
        }
        Map<String, Topic<?>> names = new TreeMap<>();
        for (String line : BusGraph.parse(busGraph)) {
            // "topic <name> kind=<kind>": the one line per channel the graph has (vexelray-inspector docs/bus-graph.md).
            if (line.startsWith("topic ")) {
                String[] words = line.split(" ", 3);
                if (words.length >= 2 && !words[1].isEmpty()) {
                    names.put(words[1], byName.get(words[1]));
                }
            }
        }
        this.declared = java.util.Collections.unmodifiableMap(names);
        this.none = null;
        this.awaitTimeoutMs = awaitTimeoutMs;
    }

    private Hearing() {
        this.bus = null;
        this.declared = Map.of();
        this.none = "this program declares no topics to hear (an application built by vexelray-framework's "
                + "processor declares them at startup, from its bus graph)";
        this.awaitTimeoutMs = AWAIT_TIMEOUT_MS;
    }

    /** Whether there is anything that could be heard: a bus and a graph were handed over. */
    public boolean declared() {
        return bus != null;
    }

    /** Whether {@code verb} is one of these. {@code await} is, only when followed by {@code heard}: see {@link #awaits}. */
    public static boolean owns(String verb) {
        return switch (verb) {
            case "hear", "heard", "unhear" -> true;
            default -> false;
        };
    }

    /**
     * Whether an {@code await} line is {@code await heard ...}, and so this class's rather than a landmark's: the
     * word after {@code await} is {@code heard}. A landmark called {@code heard} is shadowed by it, which the
     * ruling's grammar accepts; {@code await <window>/heard} still reaches one.
     */
    public static boolean awaits(String rest) {
        String first = rest.trim().split("\\s+", 2)[0];
        return first.equalsIgnoreCase("heard");
    }

    /** The reply to {@code verb rest}, for a verb this {@link #owns}, or to {@code await rest} when it {@link #awaits}. */
    public String answer(String asked, String rest) {
        String verb = asked.toLowerCase(Locale.ROOT);
        if (bus == null) {
            return "err " + verb + ": " + none;
        }
        try {
            return switch (verb) {
                case "hear" -> rest.isBlank() ? list() : hear(rest.trim());
                case "heard" -> rest.isBlank()
                        ? "err heard needs a topic; hear alone lists what is being heard"
                        : heard(rest.trim());
                case "unhear" -> unhear(rest.trim());
                case "await" -> awaitHeard(rest.trim().substring("heard".length()).trim());
                default -> "err no hearing verb '" + verb + "'";
            };
        } catch (IllegalArgumentException e) {
            return "err " + e.getMessage();
        }
    }

    // --- the verbs ---------------------------------------------------------

    /** {@code hear}: what is being heard, one line a topic. */
    private String list() {
        List<Recording<?>> all;
        synchronized (hearing) {
            all = List.copyOf(hearing.values());
        }
        if (all.isEmpty()) {
            return "ok (hearing nothing)";
        }
        StringBuilder sb = new StringBuilder("ok ").append(all.size());
        for (Recording<?> r : all) {
            sb.append('\n').append(r.describe());
        }
        return sb.toString();
    }

    /** {@code hear <topic> [key]}: begin recording, or say it already is, from now on. */
    private String hear(String rest) {
        String[] parts = rest.split("\\s+", 2);
        Topic<?> topic = resolve(parts[0]);
        String key = parts.length > 1 ? parts[1].trim() : null;
        if (key != null && !topic.keyed()) {
            throw new IllegalArgumentException(topic.name() + " is not addressed: its topic names no key, so every"
                    + " message on it is the same channel; hear it without '" + key + "'");
        }
        synchronized (hearing) {
            if (closed) {
                return "err hear: the driver has closed";
            }
            Recording<?> now = hearing.get(topic.name());
            if (now != null) {
                if (!Objects.equals(now.key, key)) {
                    return "err already hearing " + now.named() + "; unhear " + topic.name()
                            + " first to hear it " + (key == null ? "with no key" : "with key=" + key);
                }
                return "ok hearing " + now.named() + " capacity=" + CAPACITY + " (already, " + now.unread()
                        + " unread)";
            }
            Recording<?> r = start(topic, key);
            hearing.put(topic.name(), r);
            return "ok hearing " + r.named() + " capacity=" + CAPACITY;
        }
    }

    private <T> Recording<T> start(Topic<T> topic, String key) {
        Recording<T> r = new Recording<>(topic, key);
        // Inline, and that is the point: see the class javadoc. The subscriber is the mailbox's enqueue.
        r.subscription = bus.subscribe(topic, r);
        return r;
    }

    /** {@code heard <topic>}: every unread message, oldest first, and how many were dropped; all of them now read. */
    private String heard(String rest) {
        Recording<?> r = hearingOf(rest);
        Recording.Taken taken = r.takeAll();
        StringBuilder sb = new StringBuilder("ok ").append(taken.messages().length).append(" dropped=")
                .append(taken.dropped());
        if (taken.unkeyed() > 0) {
            sb.append(" unkeyed=").append(taken.unkeyed());
        }
        for (Object m : taken.messages()) {
            sb.append('\n').append(render(m));
        }
        return sb.toString();
    }

    /**
     * {@code await heard <topic> [text]}: wait until an unread message whose rendering contains {@code text},
     * case-insensitively, is there, and answer with it; any message, with no text. It and every message before it are
     * then read. Answers at once when one already is, since hearing began before the action that sends it.
     *
     * <p>A wait that runs out leaves what it passed over unread, so {@code heard} can show what came instead, and its
     * reply says the latest. Bounded by {@link #AWAIT_TIMEOUT_MS}, and it says so when it gives up.
     */
    private String awaitHeard(String rest) {
        if (rest.isBlank()) {
            return "err await heard needs a topic, and optionally the text to wait for";
        }
        String[] parts = rest.split("\\s+", 2);
        Recording<?> r = hearingOf(parts[0]);
        String text = parts.length > 1 ? parts[1] : "";
        String needle = text.toLowerCase(Locale.ROOT);
        long deadline = System.nanoTime() + awaitTimeoutMs * 1_000_000L;
        long next = Long.MIN_VALUE;          // the first message not yet looked at, by sequence
        int passed = 0;
        long missed = 0;
        String latest = null;
        while (true) {
            Recording.Batch batch;
            try {
                batch = r.after(next, deadline);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "err interrupted";
            }
            if (batch == null) {
                return "err stopped hearing " + r.topic.name() + " while waiting";
            }
            if (next != Long.MIN_VALUE && batch.from() > next) {
                missed += batch.from() - next;   // dropped before this wait could look at them
            }
            for (int i = 0; i < batch.messages().length; i++) {
                String rendering = render(batch.messages()[i]);
                if (rendering.toLowerCase(Locale.ROOT).contains(needle)) {
                    r.readThrough(batch.from() + i);
                    return "ok " + rendering;
                }
                passed++;
                latest = rendering;
            }
            next = batch.from() + batch.messages().length;
            if (batch.messages().length == 0) {
                StringBuilder sb = new StringBuilder("err nothing heard on ").append(r.topic.name());
                if (!text.isEmpty()) {
                    sb.append(" containing '").append(text).append('\'');
                }
                sb.append(" within ").append(awaitTimeoutMs).append("ms");
                if (passed > 0) {
                    sb.append("; heard ").append(passed).append(passed == 1 ? " other" : " others")
                            .append(", the latest ").append(latest).append(" (heard lists them)");
                }
                if (missed > 0) {
                    sb.append("; ").append(missed).append(" dropped unread before they could be looked at");
                }
                return sb.toString();
            }
        }
    }

    /** {@code unhear [topic]}: stop hearing one topic, or every one, and drop what was unread. */
    private String unhear(String rest) {
        if (rest.isEmpty()) {
            List<Recording<?>> all;
            synchronized (hearing) {
                all = List.copyOf(hearing.values());
                hearing.clear();
            }
            all.forEach(Recording::stop);
            return all.isEmpty() ? "ok nothing was heard" : "ok unheard " + all.size();
        }
        Recording<?> r = hearingOf(rest);
        synchronized (hearing) {
            hearing.remove(r.topic.name(), r);
        }
        int unread = r.unread();
        r.stop();
        return "ok unheard " + r.topic.name() + ", " + unread + " unread discarded";
    }

    /** Stop hearing everything, for good: every subscription closed, every wait ended. What the driver's close does. */
    @Override
    public void close() {
        List<Recording<?>> all;
        synchronized (hearing) {
            closed = true;
            all = List.copyOf(hearing.values());
            hearing.clear();
        }
        all.forEach(Recording::stop);
    }

    // --- naming ------------------------------------------------------------

    /** The recorder for the topic {@code name} names, or a refusal saying to hear it first. */
    private Recording<?> hearingOf(String name) {
        Topic<?> topic = resolve(name);
        synchronized (hearing) {
            Recording<?> r = hearing.get(topic.name());
            if (r == null) {
                throw new IllegalArgumentException("not hearing " + topic.name() + "; hear " + name
                        + " first, before what sends it");
            }
            return r;
        }
    }

    /**
     * The topic {@code name} picks out: the declared name exactly, else the one declared name it is a whole tail of
     * ({@code Saved} of {@code dev.example.Messages.Saved}), else the same ignoring case. A name picking out more than
     * one, or none, is refused, naming them or the close ones.
     */
    Topic<?> resolve(String name) {
        String chosen = declared.containsKey(name) ? name : tail(name, false);
        if (chosen == null) {
            chosen = tail(name, true);
        }
        if (chosen == null) {
            List<String> close = close(name);
            throw new IllegalArgumentException("no topic '" + name + "' in this program's bus graph"
                    + (close.isEmpty() ? "; bus graph lists them (the topic lines)"
                                       : "; did you mean " + String.join(", ", close) + "?"));
        }
        Topic<?> topic = declared.get(chosen);
        if (topic == null) {
            throw new IllegalArgumentException(chosen + " is in the bus graph, but the wiring cannot reach its topic"
                    + " constant to hear it: it is not visible from the application's package");
        }
        return topic;
    }

    /** The one declared name {@code name} is a whole tail of, or {@code null} for none; a refusal for several. */
    private String tail(String name, boolean ignoreCase) {
        String suffix = "." + name;
        List<String> found = new ArrayList<>();
        for (String d : declared.keySet()) {
            boolean whole = ignoreCase ? d.equalsIgnoreCase(name) : d.equals(name);
            boolean ends = ignoreCase
                    ? d.length() > suffix.length() && d.regionMatches(true, d.length() - suffix.length(), suffix, 0,
                            suffix.length())
                    : d.endsWith(suffix);
            if (whole || ends) {
                found.add(d);
            }
        }
        if (found.size() > 1) {
            throw new IllegalArgumentException("'" + name + "' names more than one topic: " + String.join(", ", found)
                    + "; write more of the name");
        }
        return found.isEmpty() ? null : found.getFirst();
    }

    /**
     * The declared names that look like {@code name}: whose last part contains it, or it theirs, or is within two edits
     * of it, ignoring case. At most five, for a reply a person reads.
     */
    private List<String> close(String name) {
        String asked = last(name).toLowerCase(Locale.ROOT);
        List<String> found = new ArrayList<>();
        for (String d : declared.keySet()) {
            String simple = last(d).toLowerCase(Locale.ROOT);
            if (!asked.isEmpty() && (simple.contains(asked) || asked.contains(simple) || edits(simple, asked) <= 2)) {
                found.add(d);
                if (found.size() == 5) {
                    break;
                }
            }
        }
        return found;
    }

    private static String last(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }

    /** The Levenshtein distance between {@code a} and {@code b}. Names are short, so the plain table is fine. */
    static int edits(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int swap = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + swap);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }

    /**
     * A message as one line of a reply: its own {@code toString}, with a line break written {@code \n} (and a carriage
     * return {@code \r}) so a message can never end a reply early. A {@code toString} that throws is said, not passed
     * on: it is the application's, and the connection asking is not where it should fail.
     */
    static String render(Object message) {
        String s;
        try {
            s = String.valueOf(message);
        } catch (RuntimeException e) {
            return "(" + message.getClass().getName() + ".toString threw " + e.getClass().getSimpleName() + ": "
                    + e.getMessage() + ")";
        }
        if (s.indexOf('\n') < 0 && s.indexOf('\r') < 0) {
            return s;
        }
        return s.replace("\r", "\\r").replace("\n", "\\n");
    }

    /** {@code hello}'s word for this: whether a bus and a graph were handed over. */
    public String word() {
        return bus == null ? "no" : "yes";
    }

    // --- one topic's recorder ----------------------------------------------

    /**
     * One topic's mailbox: the unread messages, oldest first, in a ring allocated once. Every message has a sequence
     * number, the count heard before it, so a wait can say where it got to while the ring moves under it.
     *
     * <p>{@link #on} runs on whichever thread sent the message and does only what a mailbox's enqueue does. Everything
     * else runs on the connections' threads. All of it holds this object's lock, briefly; nothing waits holding it but
     * {@link #after}, which releases it to wait.
     */
    private static final class Recording<T> implements Subscriber<T> {

        final Topic<T> topic;
        /** The key heard, or {@code null} for every message. */
        final String key;
        Subscription subscription;

        private final Object[] ring = new Object[CAPACITY];
        /** The sequence number of the oldest unread message; the ring's slot for sequence {@code s} is {@code s % CAPACITY}. */
        private long first;
        private int size;
        /** Messages dropped unread since the last {@code heard}. */
        private long dropped;
        /** Messages whose key could not be read since the last {@code heard}: not heard, and counted. */
        private long unkeyed;
        /** The last key object seen, and whether it was the key heard: so a key is turned to text once, not per message. */
        private Object lastKey;
        private boolean lastKeyHeard;
        /** How many connections wait in {@link #after}: a message wakes them only when there are any. */
        private int waiting;
        private boolean stopped;

        Recording(Topic<T> topic, String key) {
            this.topic = topic;
            this.key = key;
        }

        /**
         * A message, on the sender's thread: keep it, dropping the oldest if the ring is full. Never throws, because a
         * throw here would be the sender's.
         */
        @Override
        public synchronized void on(T message) {
            if (stopped) {
                return;
            }
            if (key != null) {
                try {
                    if (!heard(topic.keyFor(message))) {
                        return;
                    }
                } catch (RuntimeException e) {
                    unkeyed++;
                    return;
                }
            }
            long end = first + size;
            ring[(int) (end % CAPACITY)] = message;
            if (size == CAPACITY) {
                first++;
                dropped++;
            } else {
                size++;
            }
            if (waiting > 0) {
                notifyAll();
            }
        }

        /** Whether {@code k}, a message's key, is the one heard. Its text is made only when the key changes. */
        private boolean heard(Object k) {
            if (k == null) {
                return false;
            }
            if (k == lastKey || k.equals(lastKey)) {
                return lastKeyHeard;
            }
            lastKey = k;
            lastKeyHeard = key.equals(k instanceof String s ? s : String.valueOf(k));
            return lastKeyHeard;
        }

        /** Every unread message, oldest first, and the counts since the last time; all of them now read. */
        synchronized Taken takeAll() {
            Object[] out = new Object[size];
            for (int i = 0; i < size; i++) {
                int slot = (int) ((first + i) % CAPACITY);
                out[i] = ring[slot];
                ring[slot] = null;
            }
            Taken taken = new Taken(out, dropped, unkeyed);
            first += size;
            size = 0;
            dropped = 0;
            unkeyed = 0;
            return taken;
        }

        /**
         * The unread messages from sequence {@code next} on, waiting until {@code deadline} for one when there are none:
         * an empty batch when none came, {@code null} when hearing stopped. Left unread: {@link #readThrough} reads.
         */
        synchronized Batch after(long next, long deadline) throws InterruptedException {
            waiting++;
            try {
                while (!stopped && first + size <= Math.max(next, first)) {
                    long left = deadline - System.nanoTime();
                    if (left <= 0) {
                        break;
                    }
                    wait(Math.max(1, left / 1_000_000L));
                }
            } finally {
                waiting--;
            }
            if (stopped) {
                return null;
            }
            long from = Math.max(next, first);
            int n = (int) (first + size - from);
            Object[] out = new Object[Math.max(0, n)];
            for (int i = 0; i < out.length; i++) {
                out[i] = ring[(int) ((from + i) % CAPACITY)];
            }
            return new Batch(from, out);
        }

        /** Read every message up to and including sequence {@code seq}, as far as they are still unread. */
        synchronized void readThrough(long seq) {
            while (size > 0 && first <= seq) {
                ring[(int) (first % CAPACITY)] = null;
                first++;
                size--;
            }
        }

        synchronized int unread() {
            return size;
        }

        /** Close the subscription, drop what is held, and end any wait. */
        void stop() {
            Subscription s = subscription;
            if (s != null) {
                s.close();
            }
            synchronized (this) {
                stopped = true;
                java.util.Arrays.fill(ring, null);
                size = 0;
                notifyAll();
            }
        }

        /** {@code dev.example.Saved}, with {@code key=<k>} when it hears one key. */
        String named() {
            return topic.name() + (key == null ? "" : " key=" + key);
        }

        /** {@code hear}'s line for it. */
        synchronized String describe() {
            return named() + " unread=" + size + " dropped=" + dropped + (unkeyed > 0 ? " unkeyed=" + unkeyed : "");
        }

        record Taken(Object[] messages, long dropped, long unkeyed) {
        }

        record Batch(long from, Object[] messages) {
        }
    }
}

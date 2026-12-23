package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Wiring;
import sibarum.atchung.Topic;
import sibarum.elektro.queue.message.ArrayMessageRegistry;
import sibarum.elektro.queue.message.MessageRegistry;
import sibarum.elektro.queue.message.MessageType;
import sibarum.intrabuf.MessageCodec;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Runtimes spawning runtimes (clean-slate plan R5, §2.6, ruled in §5.1): a parent declares a child by its wiring, and
 * the child runs with its own host, lanes, daemons and watchdog, its bus bridged to the parent's by atchung's
 * {@code ElektroBridge} over an elektro-Q transport. In the parent's JVM (R5a), or as a process of its own (R5b).
 *
 * <pre>{@code
 * // in the parent's wiring, while it is built
 * Child worker = Link.child(host, "worker", new WorkerWiring())
 *         .over(Link.Transport.UDS)
 *         .down(Job.TOPIC, JobCodec.CODEC)        // the parent publishes, the child hears
 *         .up(Done.TOPIC, DoneCodec.CODEC)        // the child publishes, the parent hears
 *         .spawn();
 * }</pre>
 *
 * <h2>The child's life</h2>
 *
 * <ol>
 *   <li><b>It starts in the parent's {@code started} stage</b>, as a hook of its own ({@code link:<name>}): the link is
 *       opened, the child built and bridged, started, and waited for until it runs and the link is connected, at most
 *       {@link #START_BOUND}. A required child that does not start fails the parent's {@code started}, so the parent
 *       does not start either.</li>
 *   <li><b>While it runs</b>, what the link carries crosses as it is: payloads are intrabuf records (§2.5), each carried
 *       topic given its codec. The link's state is {@link LinkState} on the parent's bus.</li>
 *   <li><b>When it ends by itself</b>, the parent hears {@link ChildExited}, and {@link LinkState#LOST} once it is lost
 *       for good. A child process with {@link Spawn#restartOnFailure} is started again after a failure, while it has
 *       restarts left. A required child (the default) lost for good closes the parent in order, with the child's
 *       status, or {@link #LOST} for a child that closed cleanly; {@code required(false)} only reports it.</li>
 *   <li><b>When the parent closes</b>, its children close first, before its daemons are superseded and before its
 *       {@code stopping}, so the parent's daemons hear their last state. A child process is asked to close over its
 *       link ({@link CloseChild}) and waited for.</li>
 *   <li><b>A child process whose link is lost</b>, because its parent ended without asking, closes in order by itself
 *       and exits {@link #LOST}. It does not wait to be orphaned.</li>
 *   <li><b>A halt is shared in one JVM.</b> An in-JVM child's watchdog halts the process on a stall, as the parent's
 *       does (Q14). A child process fails alone.</li>
 * </ol>
 *
 * <h2>A child process</h2>
 *
 * <p>It is the parent's own executable, run with {@code --runtime=<name>} (Q13): on a JVM, this JVM's {@code java} with
 * its class path and the binary's entry class; in a native image, the image itself. The link's address reaches it as
 * the environment variable {@link #ADDRESS}. The binary's {@code main} runs the entry's wiring, whose
 * {@link Wiring#runtime} answers for the child's name with {@link Spawn#attached}: the child's wiring, linked back.
 *
 * <p>The topics a link carries are listed here per direction; the processor derives them from both runtimes' ends (Q7)
 * and writes this call. Nothing is held while the link is down: there is no outbox yet.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Link {

    /** The elektro-Q transport a link runs over. Each is native-clean; the layer above cannot tell them apart. */
    public enum Transport {
        /** In the JVM: bounded queues, no sockets. Not for a child process. */
        LOCAL,
        /** A Unix domain socket in the temporary directory. */
        UDS,
        /** TCP on the loopback address, on a port the system picks. */
        TCP
    }

    /** Where a child runs (Q12, ruled 2026-11-29). */
    public enum In {
        /** In the parent's JVM, on a thread of its own: cheap, and fails with its parent. */
        SAME_PROCESS,
        /** As a process of its own, from the parent's executable: isolated, and may be restarted. */
        CHILD_PROCESS
    }

    /** The status a required child's loss closes its parent with, when the child itself ended cleanly: 69. */
    public static final int LOST = 69;

    /** How long a parent's {@code started} waits for a child to run and its link to connect. */
    public static final Duration START_BOUND = Duration.ofSeconds(30);

    /**
     * The environment variable a child process finds its link's address in: {@code uds:<path>} or
     * {@code tcp:<host>:<port>}. A runtime run with {@code --runtime} and no address runs unlinked.
     */
    public static final String ADDRESS = "VEXEL_LINK";

    /**
     * The environment variable naming the entry class a JVM child was launched from, so a child spawning in turn uses
     * the same one: the whole tree is one binary.
     */
    public static final String MAIN = "VEXEL_MAIN";

    private static final sibarum.probe.Log LOG = sibarum.probe.Log.of("runtime.link");

    /**
     * The setting that moves a child: {@code spawn.<name>.in}, {@code same} or {@code child}, on the parent's command
     * line ({@code --spawn.worker.in=child}) or as {@code -D}, over what its spawn says (clean-slate plan Q12).
     */
    public static String placementKey(String name) {
        return "spawn." + name + ".in";
    }

    /**
     * The setting that sets how many of a counted child run: {@code spawn.<name>.count}, a whole number from 1 up, over
     * what its spawn declares (clean-slate plan Q22). Refused for a spawn declared single.
     */
    public static String countKey(String name) {
        return "spawn." + name + ".count";
    }

    /** The setting an instance of a counted child is passed its name in, when it declares it: {@code shard-3}. */
    public static final String INSTANCE = "spawn.instance";

    /** The setting an instance of a counted child is passed its number in, when it declares it: {@code 3}. */
    public static final String INDEX = "spawn.index";

    /**
     * {@code value} with {@code {index}} and {@code {instance}} filled in for one instance of a counted child, and
     * <code>&#123;&#123;</code> written as a brace: how each instance gets a value of its own from one setting (Q22).
     */
    static String fill(String value, int index, String instance) {
        return value.replace("{{", "\u0000").replace("{index}", Integer.toString(index))
                .replace("{instance}", instance).replace('\u0000', '{');
    }

    private Link() {
    }

    /** Declare a child of {@code parent}, named {@code name}, built from {@code wiring}. Call while the parent is built. */
    public static Spawn child(Host parent, String name, Wiring wiring) {
        return new Spawn(Objects.requireNonNull(parent, "parent"), name, wiring);
    }

    /**
     * Describe a child with no parent yet: what a generated wiring writes once, and uses both to {@link Spawn#spawn
     * spawn} it and to {@link Spawn#attached run as it}.
     */
    public static Spawn child(String name, Wiring wiring) {
        return new Spawn(null, name, wiring);
    }

    /**
     * What a spawning wiring's {@link Wiring#runtime} answers for a name that is not its own: a child's, linked back to
     * its parent; or a runtime one of them spawns, as that child's wiring answers. {@code null} for none.
     */
    public static Wiring runtime(String name, Spawn... spawns) {
        for (Spawn s : spawns) {
            if (s.name.equals(name)) {
                return s.attached();
            }
            int index = s.indexOf(name);
            if (index >= 0) {
                return s.instance(index).attached();      // a counted child's instance, launched as <name>-<i>
            }
        }
        for (Spawn s : spawns) {
            Wiring further = s.wiring.runtime(name);
            if (further != null && !further.info().name().equals(s.wiring.info().name())) {
                return further;
            }
        }
        return null;
    }

    /** {@code own}, then each child's name and what each child can be in turn: what {@link Wiring#runtimes} lists. */
    public static List<String> runtimes(List<String> own, Spawn... spawns) {
        List<String> all = new ArrayList<>(own);
        for (Spawn s : spawns) {
            if (!all.contains(s.name)) {
                all.add(s.name);
            }
            for (String further : s.wiring.runtimes()) {
                if (!further.equals(s.wiring.info().name()) && !all.contains(further)) {
                    all.add(further);
                }
            }
        }
        return List.copyOf(all);
    }

    /**
     * {@code own}, every setting key of each child, as its wiring gives them (its own spawns' included), and each
     * child's {@link #placementKey} and {@link #countKey}: what a spawning wiring's {@link Wiring#settingKeys} gives, so
     * the parent's command line may set its children's settings, move them and count them, and each child is passed
     * those it declares. A single child's count key is listed too, so that setting it is refused with the reason
     * rather than as an unknown key.
     */
    public static java.util.Set<String> settingKeys(java.util.Set<String> own, Spawn... spawns) {
        java.util.Set<String> all = new java.util.TreeSet<>(own);
        for (Spawn s : spawns) {
            all.addAll(s.wiring.settingKeys());
            all.add(placementKey(s.name));
            all.add(countKey(s.name));
        }
        return java.util.Set.copyOf(all);
    }

    /** Wraps an end's raw transport: {@code server} for the parent's end. */
    interface Wrap {
        sibarum.elektro.queue.transport.Transport apply(sibarum.elektro.queue.transport.Transport raw, boolean server);
    }

    /** A carried topic and its wire type. */
    record Carried<T>(Topic<T> topic, MessageType<T> type) {
    }

    /** A child being declared: what it is launched with, how it is linked, what the link carries. */
    public static final class Spawn {
        final Host parent;
        final String name;
        final Wiring wiring;
        String[] args = new String[0];
        Transport transport = Transport.LOCAL;
        In in = In.SAME_PROCESS;
        boolean required = true;
        int restarts;
        String entry;
        List<String> command;
        int outbox = Outbox.CAPACITY;
        Wrap wrap;
        /** How many, as declared: 1 is one child; any other count is a counted spawn (Q22). */
        int count = 1;
        /** For an instance of a counted spawn, its number; -1 for anything else. */
        int index = -1;
        /** For an instance of a counted spawn, its family's name, whose settings move and count it; null otherwise. */
        String family;
        final List<Carried<?>> down = new ArrayList<>();
        final List<Carried<?>> up = new ArrayList<>();

        private Spawn(Host parent, String name, Wiring wiring) {
            this.parent = parent;
            this.name = Objects.requireNonNull(name, "name");
            this.wiring = Objects.requireNonNull(wiring, "wiring");
            if (name.isBlank()) {
                throw new IllegalArgumentException("a child needs a name");
            }
        }

        /**
         * Run {@code count} of the child (clean-slate plan Q22): 1, the default, is one child; any other count makes the
         * spawn counted, spawned with {@link #spawnAll}, its instances named {@code <name>-0} on, and their number set
         * at launch by {@link #countKey}.
         */
        public Spawn count(int count) {
            if (count < 1) {
                throw new IllegalArgumentException("a spawn runs at least once: " + count);
            }
            this.count = count;
            return this;
        }

        /** Whether it may run more than once: declared with a count other than 1. */
        boolean counted() {
            return count != 1;
        }

        /** The number of {@code <this name>-<i>}, when this is a counted spawn and that is one of its names; else -1. */
        int indexOf(String instanceName) {
            String prefix = name + "-";
            if (!counted() || !instanceName.startsWith(prefix)) {
                return -1;
            }
            String digits = instanceName.substring(prefix.length());
            if (digits.isEmpty() || !digits.chars().allMatch(Character::isDigit) || digits.length() > 9
                    || (digits.length() > 1 && digits.charAt(0) == '0')) {
                return -1;
            }
            return Integer.parseInt(digits);
        }

        /**
         * Instance {@code i} of this counted spawn: a single child named {@code <name>-<i>}, launched and linked as this
         * one is, its arguments filled in for it ({@link #fill}), and built from a wiring of its own: a generated wiring
         * holds its parts in fields, so instances in one JVM sharing one would build into each other's
         * ({@link Wiring#again}; a wiring that answers none is taken to keep nothing, as a hand-written one may).
         */
        Spawn instance(int i) {
            Wiring own = wiring.again();
            Spawn one = new Spawn(parent, name + "-" + i, own != null ? own : wiring);
            one.args = new String[args.length];
            for (int a = 0; a < args.length; a++) {
                one.args[a] = fill(args[a], i, one.name);
            }
            one.transport = transport;
            one.in = in;
            one.required = required;
            one.restarts = restarts;
            one.entry = entry;
            one.command = command;
            one.outbox = outbox;
            one.wrap = wrap;
            one.index = i;
            one.family = name;
            one.down.addAll(down);
            one.up.addAll(up);
            return one;
        }

        /**
         * Declare every instance of this spawn, in {@code parent}: as many as {@link #countKey} says, or as declared, for
         * a counted spawn; the one child, for a single one. What the generated wiring calls for a counted spawn.
         */
        public List<Child> spawnAll(Host parent) {
            Objects.requireNonNull(parent, "parent");
            if (!counted()) {
                return List.of(spawn(parent));
            }
            String said = parent.setting(countKey(name), "").strip();
            int n = count;
            if (!said.isEmpty()) {
                try {
                    n = Integer.parseInt(said);
                } catch (NumberFormatException e) {
                    n = 0;
                }
                if (n < 1) {
                    throw new IllegalArgumentException(countKey(name) + " is '" + said + "': how many of " + name
                            + " to run, a whole number from 1 up");
                }
                LOG.info("{} runs {} of {} by its setting {} (declared {})", parent.info().name(), n, name,
                        countKey(name), count);
            }
            List<Child> children = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                children.add(instance(i).spawn(parent));
            }
            return List.copyOf(children);
        }

        /** The child's command line, read against its own {@code @Setting} keys. */
        public Spawn args(String... args) {
            this.args = args.clone();
            return this;
        }

        /** The transport the link runs over; {@link Transport#LOCAL} unless set. */
        public Spawn over(Transport transport) {
            this.transport = Objects.requireNonNull(transport, "transport");
            return this;
        }

        /** Where the child runs; {@link In#SAME_PROCESS} unless set. A child process runs over {@code UDS} or {@code TCP}. */
        public Spawn in(In in) {
            this.in = Objects.requireNonNull(in, "in");
            return this;
        }

        /**
         * Whether the parent closes when this child is lost for good: true unless set (clean-slate plan §5.1, Q14).
         * False only reports it, as {@link LinkState#LOST} and {@link ChildExited}.
         */
        public Spawn required(boolean required) {
            this.required = required;
            return this;
        }

        /**
         * Start a child process again when it ends with a non-zero status while running, at most {@code times} times,
         * after a backoff that doubles from {@link Child#BACKOFF}. Zero, the default, never does. An in-JVM child is not
         * restarted (Q14).
         */
        public Spawn restartOnFailure(int times) {
            if (times < 0) {
                throw new IllegalArgumentException("a restart count is not negative: " + times);
            }
            this.restarts = times;
            return this;
        }

        /**
         * The entry class a child process is launched from on a JVM: the binary's, whose {@code main} runs a wiring that
         * answers for this child's name. Unused in a native image, which is its own entry, and by a child that was
         * itself launched so ({@link #MAIN}).
         */
        public Spawn entry(String className) {
            this.entry = Objects.requireNonNull(className, "className");
            return this;
        }

        /**
         * How many edges the parent holds for a child process while it is down, as between a failure and its restart
         * ({@link Outbox}): {@value Outbox#CAPACITY} unless set. States are held latest per key, and do not count.
         */
        public Spawn outbox(int capacity) {
            if (capacity < 0) {
                throw new IllegalArgumentException("an outbox holds 0 or more edges: " + capacity);
            }
            this.outbox = capacity;
            return this;
        }

        /** For tests: each end's raw in-VM transport wrapped, as in an impaired link under a reliable layer. */
        Spawn wrapped(Wrap wrap) {
            this.wrap = Objects.requireNonNull(wrap, "wrap");
            return this;
        }

        /** The command a child process is launched with, before {@code --runtime}: in place of the binary itself. */
        public Spawn command(List<String> command) {
            this.command = List.copyOf(command);
            return this;
        }

        /** Carry {@code topic} from the parent to the child: published in the parent, heard in the child. */
        public <T> Spawn down(Topic<T> topic, MessageCodec<T> codec) {
            down.add(carried(topic, codec));
            return this;
        }

        /** Carry {@code topic} from the child to the parent: published in the child, heard in the parent. */
        public <T> Spawn up(Topic<T> topic, MessageCodec<T> codec) {
            up.add(carried(topic, codec));
            return this;
        }

        private <T> Carried<T> carried(Topic<T> topic, MessageCodec<T> codec) {
            Objects.requireNonNull(topic, "topic");
            Objects.requireNonNull(codec, "codec");
            for (Carried<?> c : down) {
                refuseTwice(c, topic);
            }
            for (Carried<?> c : up) {
                refuseTwice(c, topic);
            }
            return new Carried<>(topic, MessageType.of(codec, topic.payloadType()));
        }

        private void refuseTwice(Carried<?> c, Topic<?> topic) {
            if (c.topic().name().equals(topic.name())) {
                throw new IllegalArgumentException(name + "'s link carries " + topic.name() + " already: a topic"
                        + " crosses one way, from the runtime that publishes it to the one that hears it");
            }
        }

        /** Declare it: the child starts in the parent's {@code started}, and closes first when the parent closes. */
        public Child spawn() {
            if (parent == null) {
                throw new IllegalStateException(name + " was described with no parent: spawn(host)");
            }
            return spawn(parent);
        }

        /** Declare it, in {@code parent}. */
        public Child spawn(Host parent) {
            Objects.requireNonNull(parent, "parent");
            if (counted()) {
                throw new IllegalStateException(name + " is counted (" + count + "): spawn its instances with"
                        + " spawnAll(host)");
            }
            if (family == null && !parent.setting(countKey(name), "").isBlank()) {
                throw new IllegalArgumentException(countKey(name) + " is set, and " + name + " is declared single: a"
                        + " count setting is for a counted spawn. Declare a count to make it counted (@Spawn(count ="
                        + " ...), or count(n)), since what crosses its link is checked knowing whether it may be"
                        + " many (clean-slate plan Q22)");
            }
            String key = family != null ? family : name;    // an instance moves with its family's setting
            placed(key, parent.setting(placementKey(key), "").strip().toLowerCase(java.util.Locale.ROOT));
            if (in == In.CHILD_PROCESS && transport == Transport.LOCAL) {
                throw new IllegalArgumentException(name + " runs as a child process, and the in-VM transport does not"
                        + " leave the JVM: over(UDS) or over(TCP)");
            }
            if (in == In.SAME_PROCESS && restarts > 0) {
                throw new IllegalArgumentException(name + " runs in its parent's JVM, and an in-JVM runtime is not"
                        + " restarted (clean-slate plan Q14): run it as a child process, or do not restart it");
            }
            Child child = new Child(parent, this);
            child.register();
            return child;
        }

        /**
         * Where the setting {@code spawn.<name>.in} puts the child, if it is set (clean-slate plan Q12: the compiled
         * placement is a default a setting overrides): {@code same} or {@code child}. A child moved out of the JVM over
         * the in-VM transport runs over {@code UDS}; one moved in runs over the in-VM transport, and is not restarted.
         */
        private void placed(String key, String setting) {
            if (setting.isEmpty()) {
                return;
            }
            In chosen = switch (setting) {
                case "same", "same_process" -> In.SAME_PROCESS;
                case "child", "child_process" -> In.CHILD_PROCESS;
                default -> throw new IllegalArgumentException(placementKey(key) + " is '" + setting + "': same, to"
                        + " run " + name + " in this JVM, or child, to run it as a process of its own");
            };
            if (chosen == in) {
                return;
            }
            in = chosen;
            if (in == In.CHILD_PROCESS) {
                if (transport == Transport.LOCAL) {
                    transport = Transport.UDS;
                }
            } else {
                transport = Transport.LOCAL;
                if (restarts > 0) {
                    LOG.warn("{} runs in its parent's JVM by its setting, so its {} restart(s) do not apply", name,
                            restarts);
                    restarts = 0;
                }
            }
            LOG.info("{} runs {} by its setting {}, over {}", name, in == In.CHILD_PROCESS ? "as a child process"
                    : "in its parent's JVM", placementKey(key), transport);
        }

        /**
         * The child's wiring, linked back to the parent that launched this process ({@link #ADDRESS}); unlinked when
         * there is no address, as a runtime run by hand with {@code --runtime}.
         */
        public Wiring attached() {
            return new Attached(this);
        }

        /** The wire types both ends register, in one order: what is carried down, up, then the link's own. */
        MessageRegistry registry() {
            MessageRegistry registry = new ArrayMessageRegistry();
            for (Carried<?> c : down) {
                registry.register(c.type());
            }
            for (Carried<?> c : up) {
                registry.register(c.type());
            }
            registry.register(READY);       // both ends, whichever placement each was described with
            registry.register(CLOSE);
            return registry;
        }
    }

    static final MessageType<ChildReady> READY = MessageType.of(ChildReadyIntrabuf.CODEC, ChildReady.class);
    static final MessageType<CloseChild> CLOSE = MessageType.of(CloseChildIntrabuf.CODEC, CloseChild.class);
    static final MessageType<Hello> HELLO = MessageType.of(HelloIntrabuf.CODEC, Hello.class);
    static final MessageType<Answer> ANSWER = MessageType.of(AnswerIntrabuf.CODEC, Answer.class);

    // ---- accept and connect ends (clean-slate plan Q23, ruled A) ---------------------------------------------------

    /**
     * The largest frame an accept or connect end sends, envelope and payload: elektro-Q's socket transports read at most
     * 64 MiB in one frame. A larger message is refused as it is sent ({@link Overflow#TOO_LARGE}), not fragmented: no
     * application of the stack sends one yet (the engine's G4).
     */
    public static final int MAX_FRAME = 64 * 1024 * 1024;

    /**
     * How long an accept or connect end over TCP sends its peer nothing before it sends a beat, a frame with nothing in
     * it, which no daemon hears. Often enough that a proxy or router between, which may close a connection idle for a
     * minute, keeps it.
     */
    public static final Duration BEAT = Duration.ofSeconds(10);

    /**
     * How long an accept or connect end over TCP goes without a byte from the other before it drops the link: the
     * other's machine, or something between, has gone without closing it. Three beats, so a late one costs nothing.
     */
    public static final Duration SILENCE = Duration.ofSeconds(30);

    /**
     * How long a connect end over TCP waits for a machine to answer its dial, before it tries again or tries its next
     * address. One that is gone answers nothing, and the system would wait for it 20 s or more.
     */
    public static final Duration DIAL_BOUND = Duration.ofSeconds(2);

    /** How long a connect end waits, once connected, for the accept end to welcome or refuse it. */
    public static final Duration ANSWER_BOUND = Duration.ofSeconds(5);

    /** The setting an accept end listens at: {@code accept.<name>.address}, {@code tcp:0.0.0.0:7400} say. */
    public static String acceptKey(String name) {
        return "accept." + name + ".address";
    }

    /**
     * The setting a connect end connects to: {@code connect.<name>.address}, or several split on commas, tried in turn
     * until one welcomes it.
     */
    public static String connectKey(String name) {
        return "connect." + name + ".address";
    }

    /**
     * The setting for the longest a connect end waits before it tries again: {@code connect.<name>.backoff}, such as
     * {@code 500ms}, and {@link Child#BACKOFF_MAX} without it. The first wait is {@link Child#BACKOFF}, or this if it is
     * shorter, and each after it is double the last.
     */
    public static String backoffKey(String name) {
        return "connect." + name + ".backoff";
    }

    /** The longest wait between attempts, in milliseconds, as {@link #backoffKey} sets it. */
    static long longestBackoff(Host host, String name) {
        String given = host.setting(backoffKey(name), (String) null);
        if (given == null) {
            return Child.BACKOFF_MAX.toMillis();
        }
        long millis;
        try {
            millis = dev.vexelray.runtime.core.Pacing.duration(given.strip()).toMillis();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(backoffKey(name) + ": " + e.getMessage());
        }
        if (millis < 1) {
            throw new IllegalArgumentException(backoffKey(name) + " is " + given + ": it is 1ms or more, so an end does not"
                    + " try without a pause");
        }
        return millis;
    }

    /** The setting a connect end declared many connects to: {@code connect.<name>.addresses}, split on commas (Q24). */
    public static String connectsKey(String name) {
        return "connect." + name + ".addresses";
    }

    /**
     * Declare an accept end of {@code host}, named {@code name}: it listens for peers it did not spawn, each a link of
     * its own ({@link Acceptor}). Call while the runtime is built.
     */
    public static Accept accept(Host host, String name) {
        return new Accept(Objects.requireNonNull(host, "host"), name);
    }

    /**
     * Declare a connect end of {@code host}, named {@code name}: it connects to an accept end of another runtime
     * ({@link Connector}). Call while the runtime is built.
     */
    public static Connect connect(Host host, String name) {
        return new Connect(Objects.requireNonNull(host, "host"), name);
    }

    /** What both kinds of end are declared with: a name, a transport or address, and the topics carried. */
    abstract static class End<E extends End<E>> {
        final Host host;
        final String name;
        Transport transport = Transport.LOCAL;
        String address;
        int outbox = Outbox.CAPACITY;
        Duration beat = BEAT;
        Duration silence = SILENCE;
        final List<Carried<?>> down = new ArrayList<>();
        final List<Carried<?>> up = new ArrayList<>();

        End(Host host, String name) {
            this.host = host;
            this.name = Objects.requireNonNull(name, "name");
            if (name.isBlank() || name.contains(" ")) {
                throw new IllegalArgumentException("an end needs a name, without spaces: '" + name + "'");
            }
        }

        @SuppressWarnings("unchecked")
        private E self() {
            return (E) this;
        }

        /**
         * The transport of the default address, when neither {@link #at} nor the end's setting gives one:
         * {@link Transport#LOCAL} unless set.
         */
        public E over(Transport transport) {
            this.transport = Objects.requireNonNull(transport, "transport");
            return self();
        }

        /** The address, {@code local:<endpoint>}, {@code uds:<path>} or {@code tcp:<host>:<port>}; its setting wins. */
        public E at(String address) {
            Address.parse(address, name + "'s address");
            this.address = address;
            return self();
        }

        /** How many edges each link queues before refusing: {@value Outbox#CAPACITY} unless set. */
        public E outbox(int capacity) {
            if (capacity < 0) {
                throw new IllegalArgumentException("an outbox holds 0 or more edges: " + capacity);
            }
            this.outbox = capacity;
            return self();
        }

        /** Another {@link #BEAT} and {@link #SILENCE}, for tests: both ends of a link need the same. */
        E alive(Duration beat, Duration silence) {
            this.beat = beat;
            this.silence = silence;
            return self();
        }

        /** Carry {@code topic} from the accept end to its peers. */
        public <T> E down(Topic<T> topic, MessageCodec<T> codec) {
            down.add(carried(down, topic, codec));
            return self();
        }

        /** Carry {@code topic} from the peers to the accept end. */
        public <T> E up(Topic<T> topic, MessageCodec<T> codec) {
            up.add(carried(up, topic, codec));
            return self();
        }

        private <T> Carried<T> carried(List<Carried<?>> way, Topic<T> topic, MessageCodec<T> codec) {
            Objects.requireNonNull(topic, "topic");
            Objects.requireNonNull(codec, "codec");
            for (Carried<?> c : way) {
                if (c.topic().name().equals(topic.name())) {
                    throw new IllegalArgumentException(name + " carries " + topic.name() + " already");
                }
            }
            return new Carried<>(topic, MessageType.of(codec, topic.payloadType()));
        }

        /**
         * Refuse a topic carried both ways, but for an edge on an end whose messages name a peer: those are on topics of
         * the end's own, where what came in cannot be sent out again (clean-slate plan Q24).
         */
        void checkWays(boolean peered) {
            for (Carried<?> u : up) {
                for (Carried<?> d : down) {
                    if (u.topic().name().equals(d.topic().name())
                            && !(peered && u.topic().kind() == Topic.Kind.EDGE)) {
                        throw new IllegalArgumentException(name + " carries " + u.topic().name() + " already: a "
                                + (peered ? "state has one owner, and" : "topic") + " crosses one way");
                    }
                }
            }
        }

        /** The wire types both ends register: what is carried, and the hello and its answer. */
        MessageRegistry registry() {
            MessageRegistry registry = new ArrayMessageRegistry();
            for (Carried<?> c : down) {
                registry.register(c.type());
            }
            for (Carried<?> c : up) {
                if (down.stream().noneMatch(d -> d.topic().name().equals(c.topic().name()))) {
                    registry.register(c.type());        // once, for one that goes both ways
                }
            }
            registry.register(HELLO);
            registry.register(ANSWER);
            return registry;
        }
    }

    /** An accept end being declared. Up is from its peers, down to them. */
    public static final class Accept extends End<Accept> {
        boolean openAtStart = true;

        private Accept(Host host, String name) {
            super(host, name);
        }

        /**
         * Whether it listens from the runtime's {@code started}, which it does unless set. False waits for a
         * {@link Listen} that opens it (clean-slate plan Q25). Either may be closed and opened by one after.
         */
        public Accept openAtStart(boolean openAtStart) {
            this.openAtStart = openAtStart;
            return this;
        }

        /** Declare it: it listens in the runtime's {@code started}, and closes in its close. */
        public Acceptor open() {
            checkWays(true);
            Acceptor acceptor = new Acceptor(host, this);
            acceptor.register();
            return acceptor;
        }
    }

    /** A connect end being declared. Up is to the accept end, down from it: the accept end's directions. */
    public static final class Connect extends End<Connect> {
        boolean required = true;
        String end = "";
        List<String> others = List.of();

        private Connect(Host host, String name) {
            super(host, name);
        }

        /**
         * Whether the runtime needs the link to start: true unless set, and then a runtime not welcomed within
         * {@link #START_BOUND}, or refused, does not start. False goes on trying in the background.
         */
        public Connect required(boolean required) {
            this.required = required;
            return this;
        }

        /**
         * The name of the accept end it expects, which refuses it if it is another; any, unless set. Also what the
         * default address is made from, in place of this end's own name.
         */
        public Connect to(String acceptEnd) {
            this.end = Objects.requireNonNull(acceptEnd, "acceptEnd");
            return this;
        }

        /**
         * Several addresses for one link, tried in turn from the first until one welcomes it; the end's setting wins, and
         * may give several too.
         */
        public Connect at(String first, String... others) {
            at(first);
            for (String other : others) {
                Address.parse(other, name + "'s address");
            }
            this.others = List.of(others);
            return this;
        }

        /** Declare it: it connects in the runtime's {@code started}, and closes in its close. */
        public Connector open() {
            checkWays(false);
            Connector connector = new Connector(host, this);
            connector.register();
            return connector;
        }

        /**
         * Declare it many (clean-slate plan Q24): a link to each address in the setting {@code connect.<name>.addresses},
         * or to {@code addresses} without it, each spoken to alone as an accept end's peers are. {@link #at} and
         * {@link #over} say nothing here.
         */
        public Connectors openMany(String... addresses) {
            checkWays(true);
            Connectors connectors = new Connectors(host, this, List.of(addresses));
            connectors.register();
            return connectors;
        }
    }
}

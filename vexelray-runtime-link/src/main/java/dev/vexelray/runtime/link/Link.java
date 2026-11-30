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
     * child's {@link #placementKey}: what a spawning wiring's {@link Wiring#settingKeys} gives, so the parent's command
     * line may set its children's settings and move them, and each child is passed those it declares.
     */
    public static java.util.Set<String> settingKeys(java.util.Set<String> own, Spawn... spawns) {
        java.util.Set<String> all = new java.util.TreeSet<>(own);
        for (Spawn s : spawns) {
            all.addAll(s.wiring.settingKeys());
            all.add(placementKey(s.name));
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
            placed(parent.setting(placementKey(name), "").strip().toLowerCase(java.util.Locale.ROOT));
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
        private void placed(String setting) {
            if (setting.isEmpty()) {
                return;
            }
            In chosen = switch (setting) {
                case "same", "same_process" -> In.SAME_PROCESS;
                case "child", "child_process" -> In.CHILD_PROCESS;
                default -> throw new IllegalArgumentException(placementKey(name) + " is '" + setting + "': same, to"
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
                    : "in its parent's JVM", placementKey(name), transport);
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
}

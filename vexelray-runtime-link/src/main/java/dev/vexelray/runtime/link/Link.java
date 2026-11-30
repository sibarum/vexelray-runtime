package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Wiring;
import sibarum.atchung.Topic;
import sibarum.elektro.queue.message.MessageType;
import sibarum.intrabuf.MessageCodec;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Runtimes spawning runtimes (clean-slate plan R5, §2.6, ruled in §5.1): a parent declares a child by its wiring, and
 * the child runs in the parent's JVM with its own host, lanes, daemons and watchdog, its bus bridged to the parent's by
 * atchung's {@code ElektroBridge} over an elektro-Q transport.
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
 *       opened, the child built on a thread of its own ({@code vexel-runtime-<name>}), bridged once built, started, and
 *       waited for until it runs and the link is connected, at most {@link #START_BOUND}. A required child that does not
 *       start fails the parent's {@code started}, so the parent does not start either.</li>
 *   <li><b>While it runs</b>, what the link carries crosses as it is: payloads are intrabuf records (§2.5), each carried
 *       topic given its codec. The link's state is {@link LinkState} on the parent's bus.</li>
 *   <li><b>When it ends by itself</b>, the parent hears {@link LinkState#LOST} and then {@link ChildExited}. A required
 *       child (the default) then closes the parent in order, with the child's status, or {@link #LOST} for a child
 *       that closed cleanly; {@code required(false)} only reports it. An in-JVM child is not restarted.</li>
 *   <li><b>When the parent closes</b>, its children close first, before its daemons are superseded and before its
 *       {@code stopping}, so the parent's daemons hear their last state.</li>
 *   <li><b>A halt is shared.</b> The child's watchdog halts the process on a stall, as the parent's does: an in-JVM
 *       child fails with its parent (Q14). Isolation is a child process (R5b).</li>
 * </ol>
 *
 * <p>What a link carries is listed here by hand, per direction. Deriving it from what each runtime publishes and hears
 * is Q7, and waits for its ruling. Nothing is held while the link is down: there is no outbox yet.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Link {

    /** The elektro-Q transport a link runs over. Each is native-clean; the layer above cannot tell them apart. */
    public enum Transport {
        /** In the JVM: bounded queues, no sockets. */
        LOCAL,
        /** A Unix domain socket in the temporary directory. */
        UDS,
        /** TCP on the loopback address, on a port the system picks. */
        TCP
    }

    /** The status a required child's loss closes its parent with, when the child itself ended cleanly: 69. */
    public static final int LOST = 69;

    /** How long a parent's {@code started} waits for a child to run and its link to connect. */
    public static final Duration START_BOUND = Duration.ofSeconds(30);

    private Link() {
    }

    /** Declare a child of {@code parent}, named {@code name}, built from {@code wiring}. Call while the parent is built. */
    public static Spawn child(Host parent, String name, Wiring wiring) {
        return new Spawn(parent, name, wiring);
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
        boolean required = true;
        final List<Carried<?>> down = new ArrayList<>();
        final List<Carried<?>> up = new ArrayList<>();

        private Spawn(Host parent, String name, Wiring wiring) {
            this.parent = Objects.requireNonNull(parent, "parent");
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

        /**
         * Whether the parent closes when this child is lost for good: true unless set (clean-slate plan §5.1, Q14).
         * False only reports it, as {@link LinkState#LOST} and {@link ChildExited}.
         */
        public Spawn required(boolean required) {
            this.required = required;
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
            Child child = new Child(this);
            child.register();
            return child;
        }
    }
}

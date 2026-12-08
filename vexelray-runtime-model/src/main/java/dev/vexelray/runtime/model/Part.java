package dev.vexelray.runtime.model;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * One thing the wiring builds: a recipe's call, or a component's, job's or daemon's construction. Each takes
 * {@link #params()}, exists in {@link #modes()} (empty for every mode), and came from {@link #where()}.
 *
 * <p>Only live parts are in a model: a front end leaves out what a failed {@code @ConditionalOnType} guard removed,
 * since that is code that does not exist in this build.
 */
public sealed interface Part permits Part.Provider, Part.Component, Part.Job, Part.Daemon {

    /** How a message names it. */
    String name();

    /** What it is, for a part held in a field: the type it provides, or its own class. */
    Type type();

    List<Param> params();

    /** The modes it is declared for; empty means every mode. */
    Set<String> modes();

    Where where();

    /** Its lifecycle hooks; a recipe and a job have none. */
    default List<Hook> hooks() {
        return List.of();
    }

    /** Its bound state; only a component or a daemon has any. */
    default List<Bound> bound() {
        return List.of();
    }

    /** Its {@code @Subscribe} mailboxes. */
    default List<Mailbox> mailboxes() {
        return List.of();
    }

    /** What a message calls this kind of part. */
    String kind();

    /**
     * A {@code @Provides} method.
     *
     * @param configuration its configuration's canonical name
     * @param method        the method's name
     * @param returns       what it provides; {@link Type#VOID} for a recipe run for its effect
     * @param isDefault     {@code @Default}: backs off when anything else provides the type in a mode
     * @param mainThread    {@code @MainThread} on the method, or on the type it returns
     * @param isStatic      a static method, called on its class rather than on the configuration's instance
     */
    record Provider(String configuration, String method, Type returns, List<Param> params, boolean isDefault,
                    boolean mainThread, Set<String> modes, Where where, boolean isStatic) implements Part {

        /** An instance method. */
        public Provider(String configuration, String method, Type returns, List<Param> params, boolean isDefault,
                        boolean mainThread, Set<String> modes, Where where) {
            this(configuration, method, returns, params, isDefault, mainThread, modes, where, false);
        }

        public Provider {
            Objects.requireNonNull(configuration, "configuration");
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(returns, "returns");
            params = List.copyOf(params);
            modes = Set.copyOf(modes);
            Objects.requireNonNull(where, "where");
        }

        @Override
        public String name() {
            return configuration.substring(configuration.lastIndexOf('.') + 1) + "." + method + "()";
        }

        @Override
        public Type type() {
            return returns;
        }

        /** A recipe run for its effect: called in its phase, providing nothing. */
        public boolean effect() {
            return returns.equals(Type.VOID);
        }

        @Override
        public String kind() {
            return "@Provides";
        }
    }

    /**
     * A {@code @Component}, or a {@code @View}.
     *
     * @param lane  its lane: {@link #DEFAULT_LANE} for the logic lane's own share
     * @param view  a {@code @View}: presentation, driven by the profile's view driver
     * @param hears what {@code @Hears} lists, for a component that takes its inbox
     * @param publishes what {@code @Publishes} lists, on the class or a method of it: what its ledger's steps send
     *                  through their {@code Out}, which no sender it takes shows
     */
    record Component(Type type, String lane, boolean view, List<Type> hears, List<Param> params,
                     List<Mailbox> mailboxes, List<Bound> bound, List<Hook> hooks, Set<String> modes, Where where,
                     List<Type> publishes)
            implements Part {

        /** The logic lane's own share, as {@code Component.DEFAULT_LANE}: what a component that names no lane is on. */
        public static final String DEFAULT_LANE = "<default>";

        /** A component that lists nothing in {@code @Publishes}. */
        public Component(Type type, String lane, boolean view, List<Type> hears, List<Param> params,
                         List<Mailbox> mailboxes, List<Bound> bound, List<Hook> hooks, Set<String> modes, Where where) {
            this(type, lane, view, hears, params, mailboxes, bound, hooks, modes, where, List.of());
        }

        public Component {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(lane, "lane");
            hears = List.copyOf(hears);
            publishes = List.copyOf(publishes);
            params = List.copyOf(params);
            mailboxes = List.copyOf(mailboxes);
            bound = List.copyOf(bound);
            hooks = List.copyOf(hooks);
            modes = Set.copyOf(modes);
            Objects.requireNonNull(where, "where");
        }

        @Override
        public String name() {
            return type.simple();
        }

        @Override
        public String kind() {
            return view ? "@View" : "@Component";
        }
    }

    /**
     * A {@code @Job}, {@code @Source} or {@code @Destination}: built by its one constructor, held by nothing, reached
     * by its request's channel.
     *
     * @param job     which of the three
     * @param request what it runs on; for a destination, what opens a connection per key, or {@code null} for one
     *                connection opened at start
     * @param reply   what it answers with, or {@code null}
     * @param fields  its instance fields, held to what a parameter would be: a job keeps no state of its own
     * @param lane    the named job lane it runs on, or {@link #SHARED_LANE}
     * @param stop    for a source or destination, the payload whose message stops its key ({@code stop = ...}), or
     *                {@code null}
     * @param closer  for a source, whether its {@code run} takes a {@code Closer} after the request
     * @param connection for a destination, its connection; {@code null} otherwise
     */
    record Job(Type type, Kind job, Type request, Type reply, List<Param> params, List<Param> fields,
               List<Hook> hooks, Set<String> modes, Where where, String lane, Type stop, boolean closer,
               Connection connection) implements Part {

        public enum Kind { JOB, SOURCE, DESTINATION }

        /**
         * A destination's connection: what its {@code open} returns, what it writes to it ({@code write(C, M)}, one
         * mailbox per message type), and whether it also reads from it ({@code @Source}'s {@code run(Q, C)},
         * answering with the job's reply).
         *
         * @param type   the connection's type
         * @param writes each {@code write} method, by the message it writes
         * @param reads  whether the part is also a source
         */
        public record Connection(Type type, List<Mailbox> writes, boolean reads) {
            public Connection {
                Objects.requireNonNull(type, "type");
                writes = List.copyOf(writes);
            }
        }

        /** On a named lane, with no stop, closer or connection. */
        public Job(Type type, Kind job, Type request, Type reply, List<Param> params, List<Param> fields,
                   List<Hook> hooks, Set<String> modes, Where where, String lane) {
            this(type, job, request, reply, params, fields, hooks, modes, where, lane, null, false, null);
        }

        /** The shared job lane, as {@code Job.SHARED_LANE}. */
        public static final String SHARED_LANE = "<jobs>";

        /** On the shared job lane. */
        public Job(Type type, Kind job, Type request, Type reply, List<Param> params, List<Param> fields,
                   List<Hook> hooks, Set<String> modes, Where where) {
            this(type, job, request, reply, params, fields, hooks, modes, where, SHARED_LANE, null, false, null);
        }

        public Job {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(job, "job");
            if (request == null && !(job == Kind.DESTINATION && connection != null)) {
                throw new IllegalArgumentException(type + ": only a destination opened at start has no request");
            }
            if ((job == Kind.DESTINATION) != (connection != null)) {
                throw new IllegalArgumentException(type + ": a destination, and only a destination, has a connection");
            }
            params = List.copyOf(params);
            fields = List.copyOf(fields);
            hooks = List.copyOf(hooks);
            Objects.requireNonNull(lane, "lane");
            modes = Set.copyOf(modes);
            Objects.requireNonNull(where, "where");
        }

        @Override
        public String name() {
            return type.simple();
        }

        /** A destination's {@code write} methods: what it hears. */
        @Override
        public List<Mailbox> mailboxes() {
            return connection == null ? List.of() : connection.writes();
        }

        /** Whether it sends as it goes: a source, or a destination that also reads. */
        public boolean sends() {
            return job == Kind.SOURCE || connection != null && connection.reads();
        }

        @Override
        public String kind() {
            return switch (job) {
                case JOB -> "@Job";
                case SOURCE -> "@Source";
                case DESTINATION -> "@Destination";
            };
        }
    }

    /**
     * A {@code @Daemon}: one thread for the life of its runtime, a mailbox drained in arrival order (plan §2.4).
     *
     * @param mainThread {@code @MainThread}: the host runs its mailbox on the main thread (plan §2.3)
     * @param id         its name in the runtime: its thread is {@code vexel-daemon-<id>}
     * @param pace       how it is paced, as its {@code @Daemon} changes the runtime's shared pacing (Q20)
     * @param after      the daemons whose hooks run before its own on a forward stage, and after on a reverse one
     *                   ({@code @Daemon(after)}, plan §2.9.1, B1)
     */
    record Daemon(Type type, boolean mainThread, List<Param> params, List<Mailbox> mailboxes, List<Bound> bound,
                  List<Hook> hooks, Set<String> modes, Where where, String id, Pace pace, List<Type> after)
            implements Part {

        /** Named as {@code @Daemon} names one by default: its class's simple name in lower case. */
        public Daemon(Type type, boolean mainThread, List<Param> params, List<Mailbox> mailboxes, List<Bound> bound,
                      List<Hook> hooks, Set<String> modes, Where where) {
            this(type, mainThread, params, mailboxes, bound, hooks, modes, where,
                    type.simple().toLowerCase(java.util.Locale.ROOT));
        }

        /** Paced by the runtime's shared pacing. */
        public Daemon(Type type, boolean mainThread, List<Param> params, List<Mailbox> mailboxes, List<Bound> bound,
                      List<Hook> hooks, Set<String> modes, Where where, String id) {
            this(type, mainThread, params, mailboxes, bound, hooks, modes, where, id, Pace.SHARED);
        }

        /** Following no other daemon. */
        public Daemon(Type type, boolean mainThread, List<Param> params, List<Mailbox> mailboxes, List<Bound> bound,
                      List<Hook> hooks, Set<String> modes, Where where, String id, Pace pace) {
            this(type, mainThread, params, mailboxes, bound, hooks, modes, where, id, pace, List.of());
        }

        public Daemon {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(id, "id");
            params = List.copyOf(params);
            mailboxes = List.copyOf(mailboxes);
            bound = List.copyOf(bound);
            hooks = List.copyOf(hooks);
            modes = Set.copyOf(modes);
            Objects.requireNonNull(where, "where");
            Objects.requireNonNull(pace, "pace");
            after = List.copyOf(after);
        }

        /** This daemon, paced so. */
        public Daemon paced(Pace pace) {
            return new Daemon(type, mainThread, params, mailboxes, bound, hooks, modes, where, id, pace, after);
        }

        /** This daemon, its hooks after those of {@code after}. */
        public Daemon after(List<Type> after) {
            return new Daemon(type, mainThread, params, mailboxes, bound, hooks, modes, where, id, pace, after);
        }

        @Override
        public String name() {
            return type.simple();
        }

        @Override
        public String kind() {
            return "@Daemon";
        }

        /**
         * What a {@code @Daemon} changes of the runtime's shared pacing, as written: a duration is a whole number and a
         * unit ({@code "50ms"}), {@code "0"} for a frame of none (back to back); empty keeps the shared one. A batch of
         * {@link #SHARED_BATCH} keeps the shared one, {@link #MAILBOXES} is no limit beyond the mailboxes.
         */
        public record Pace(String frame, int batch, String stall, String busy) {

            /** A batch that keeps the shared pacing's. */
            public static final int SHARED_BATCH = 0;

            /** A batch of no limit beyond what the daemon's mailboxes hold. */
            public static final int MAILBOXES = -1;

            /** Nothing changed: the shared pacing. */
            public static final Pace SHARED = new Pace("", SHARED_BATCH, "", "");

            public Pace {
                Objects.requireNonNull(frame, "frame");
                Objects.requireNonNull(stall, "stall");
                Objects.requireNonNull(busy, "busy");
            }

            /** Whether it takes its batches back to back, with no frame between. */
            public boolean backToBack() {
                return frame.equals("0");
            }
        }
    }
}

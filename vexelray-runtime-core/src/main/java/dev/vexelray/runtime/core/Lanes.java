// Copied from vexelray-framework 3aded73:vexelray-framework-core/src/main/java/dev/vexelray/framework/core/Lanes.java
// Departs: named job lanes added (jobs(String), components.md section 14, question 2), not yet in vexelray-framework.
package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Job;
import dev.vexelray.runtime.api.Stability;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Where this application's threads come from — all of them that are not the main thread and not the timeline.
 *
 * <p>Three kinds of lane live here: the <b>logic lane's</b> thread ({@link #logic}), each <b>declared lane's</b>
 * ({@link #thread}), and the <b>job lane</b> ({@link #jobs}). The other two are not this class's to make: the main
 * thread is the one the process started on, and the timeline is single-threaded by construction inside Kronometer,
 * entered from {@code FrameStage.CLOCK}. A further lane is a design change argued in {@code docs/architecture.md}, not
 * a pool added at a call site (T1.1). 0.1's handler lane, an unbounded pool every click ran on, is gone: a widget's
 * event is a message, so there is no handler to run.
 *
 * <p><b>Why a type rather than a field on the container.</b> The point of owning the threads is that placement
 * is decided in the wiring rather than by how many trees an application happens to hold, and that is only true
 * if there is one answer to <i>which lane</i> for the whole application. Before this, a {@code Gui} built a
 * cached pool of its own whatever it was handed, so an application's thread count was a property of its window
 * count. One of these exists per application, the container makes it before anything else, and it is closed
 * last.
 *
 * <p><b>Platform threads, never virtual.</b> Measured rather than stylistic, and the reason is not about
 * blocking. An application following Kronometer's advice sets
 * {@code -Djdk.virtualThreadScheduler.parallelism=1}, worth 3x on the baton handoff; that is a global JVM
 * property with <i>no public per-thread scheduler</i> in JDK 25, so there is no second carrier to give these
 * lanes. A virtual lane would land on the one carrier the baton needs and deadlock against the serialization
 * that makes it fast, rather than merely running slowly. The flag is the application's to set and correctness
 * may not depend on it, so the default here has to be the one that is still right when it <em>is</em> set.
 *
 * <p>Every thread is a daemon, so a lane that is still working cannot hold the process open past the loop
 * ending. {@link #close} is the orderly path and it is bounded — see it for why stopping is on a timer.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public final class Lanes implements AutoCloseable {

    /**
     * How long {@link #close} lets work in flight finish before it stops asking.
     *
     * <p>Bounded rather than patient, because shutdown is where an application with a wedged lane hangs on the
     * way out instead of on the way in — and a process that will not quit is worse than one that quits having
     * abandoned a file write. The framework's own answer to a bus fault makes the same trade for the same
     * reason: <i>a lost placement is the cheaper loss</i>.
     */
    private static final long STOP_NANOS = TimeUnit.SECONDS.toNanos(2);

    /**
     * Threads on the job lane. Bounded, because a pool that answers a full queue by growing has chosen the
     * one policy the rest of this model refuses: the lane exists to absorb a stall, and an unbounded one
     * answers a wedged network mount by making a thread per blocked call, so the lane meant to absorb the
     * stall is what multiplies it.
     *
     * <p>Bounded in <em>threads</em>, not in queue. A full lane makes work wait behind the work already on it,
     * which is backpressure. A bounded queue would make it <em>fail</em>, and choosing loss is a decision taken
     * per channel by whoever knows what that channel carries — not a default a pool takes on their behalf.
     */
    private static final int JOB_THREADS = Math.max(4, Runtime.getRuntime().availableProcessors());

    private final ExecutorService jobs;
    /** Component threads, in the order they were placed. Stopped in reverse, like everything else. */
    private final List<Thread> components = new ArrayList<>();
    /** Parent of every component's own group, so the lanes are one subtree in a thread dump. */
    private final ThreadGroup componentGroups = new ThreadGroup("vexel-lanes");
    /** Each placed component's group by name, held here because an empty group is not kept alive by the JDK. */
    private final Map<String, ThreadGroup> groups = new ConcurrentHashMap<>();
    private final Map<String, Busy> gauges = new ConcurrentHashMap<>();
    private volatile boolean closed;

    /**
     * The job lane's name to {@link #interruptLane}: {@code "job"}. Its threads are in a group of their own under the
     * lanes', so one interrupt reaches every job in flight, and a worker the pool happens to create while a lane is
     * submitting to it does not join that lane's group instead (a thread joins its creator's group by default, which
     * put job workers inside the logic lane's sweep).
     */
    public static final String JOB_LANE = "job";

    /** The lanes an ordinary application gets. */
    public Lanes() {
        ThreadGroup group = new ThreadGroup(componentGroups, "vexel-lane-" + JOB_LANE);
        groups.put(JOB_LANE, group);
        this.jobs = boundedJobs(group);
    }

    /**
     * The lanes, with the job lane supplied: for a test that wants a job run where it can see it. The supplied pool's
     * threads are its own, so {@link #interruptLane} of {@link #JOB_LANE} reaches nothing.
     */
    public Lanes(ExecutorService jobs) {
        this.jobs = jobs;
    }

    /**
     * The job lane, {@code vexel-job-<n>}: where a {@code @Job} runs, for work that is genuinely unbounded (file I/O,
     * network, an image decode) and which may outlast any number of frames (T5.8).
     *
     * <p><b>A pool here does not contradict static placement.</b> A component is placed statically because it
     * is stateful and ordered; a job is stateless and unordered, so there is nothing to confine and
     * no sequence to keep. What polices the edge is the shareable set rather than the placement: a task that
     * captures a component's state is the thing that must not compile.
     *
     * <p><b>A result never lands in place.</b> A job's reply is published, and every subscriber hears it on its own
     * lane. What a thread from this lane must never do is touch the tree or the timeline directly.
     *
     * <p>The framework's, as every lane is: an application declares a job and never takes this pool (T2.5).
     */
    public ExecutorService jobs() {
        return jobs;
    }

    /**
     * Threads on each named job lane: the cores, since a named lane is for computation a daemon hands out in waves
     * (components.md section 14, question 2), where more threads than cores is only contention.
     */
    static final int NAMED_JOB_THREADS = Math.max(1, Runtime.getRuntime().availableProcessors());

    private static final Pattern LANE_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9._-]*");

    /** The named job lanes, in the order first asked for, so they close in reverse. */
    private final Map<String, ExecutorService> namedJobs = new LinkedHashMap<>();

    /**
     * The job lane {@code lane} names ({@code @Job(lane = ...)}): {@link Job#SHARED_LANE} is {@link #jobs()}; any other
     * name is a bounded pool of its own, {@code vexel-job-<lane>-<n>}, made the first time it is asked for, so tiles a
     * daemon hands out do not make a file open wait behind them on the shared lane.
     *
     * <p>Bounded in threads and not in queue, as the shared lane is, and for the same reason. Its threads are let go
     * after idling, as the shared lane's are; whether a named lane should keep them alive, as a daemon keeps its one,
     * is not yet ruled. Its group is a child of the job lane's, so {@link #interruptLane} of {@link #JOB_LANE} reaches
     * it too, and {@code interruptLane("job:<lane>")} reaches it alone.
     *
     * @throws IllegalArgumentException for a name that is not one
     * @throws IllegalStateException    once the lanes are closed
     */
    public synchronized ExecutorService jobs(String lane) {
        if (Job.SHARED_LANE.equals(lane)) {
            return jobs;
        }
        if (lane == null || !LANE_NAME.matcher(lane).matches()) {
            throw new IllegalArgumentException("a job lane's name is a letter, then letters, digits, '.', '_' or '-': '"
                    + lane + "'");
        }
        ExecutorService pool = namedJobs.get(lane);
        if (pool != null) {
            return pool;
        }
        if (closed) {
            throw new IllegalStateException("lanes are closed; job lane " + lane + " cannot be made");
        }
        String key = JOB_LANE + ":" + lane;
        ThreadGroup parent = groups.getOrDefault(JOB_LANE, componentGroups);
        ThreadGroup group = new ThreadGroup(parent, "vexel-lane-" + key);
        groups.put(key, group);
        ThreadPoolExecutor named = new ThreadPoolExecutor(NAMED_JOB_THREADS, NAMED_JOB_THREADS, 30L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), named(JOB_LANE + "-" + lane, group));
        named.allowCoreThreadTimeOut(true);
        namedJobs.put(lane, named);
        return named;
    }

    /**
     * Mint a component's own platform thread, started immediately, running {@code body} until it returns.
     *
     * <p>One component, one thread: the thread is the confinement domain, and the component's state is its
     * own thread's in the sense that nothing else reads it, writes it, or holds a reference to it. Which
     * component gets which thread is decided in the wiring and never at runtime — there is no work stealing
     * and no placement decision, and that one restriction is what lets the colour of a value be known while
     * compiling.
     *
     * <p>The {@code body} is expected to loop on its own mailbox and to return once {@link #closed} is true —
     * that flag is the stop signal, and the interrupt {@link #close} sends only shortens the park it may be
     * sitting in. A body that ignores both is joined until the shutdown timeout and then left to the process,
     * which is what being a daemon thread is for.
     *
     * @param name what the thread is called in a dump and in a report — the component's name, not a number
     */
    public Thread thread(String name, Runnable body) {
        return mint(name, "vexel-component-" + name, body);
    }

    /**
     * Mint the logic lane's thread, {@code vexel-logic} (T1.2), on the same terms as a component's: started now, a
     * platform thread, stopped by {@link #closed}, and interrupted as the lane called {@code logic}. It runs the tick
     * that drains every component without a lane of its own.
     */
    public Thread logic(Runnable body) {
        return mint("logic", "vexel-logic", body);
    }

    private Thread mint(String name, String threadName, Runnable body) {
        if (closed) {
            throw new IllegalStateException("lanes are closed; " + name + " cannot be placed on one");
        }
        // Its own group, so that a thread the body creates joins it without being told to and one interrupt
        // reaches all of them. See interruptLane.
        ThreadGroup group = new ThreadGroup(componentGroups, "vexel-lane-" + name);
        if (groups.putIfAbsent(name, group) != null) {
            // Two lanes under one name would be one interrupt for both, and the second would take the first's group.
            throw new IllegalStateException("a lane called " + name + " is already placed");
        }
        Thread t = new Thread(group, body, threadName);
        t.setDaemon(true);
        components.add(t);
        t.start();
        return t;
    }

    /**
     * The gauge for the lane called {@code lane}: whether its thread is inside a delivery, and since when.
     *
     * <p>Whoever runs application code on a lane brackets each delivery with {@link Busy#enter} and
     * {@link Busy#exit}. A lane parked on an empty mailbox is idle and never stalls, so what {@link #stalled}
     * finds is a lane that has been <em>inside one delivery</em> too long — which is what a component that
     * loops, blocks or deadlocks looks like from outside, and is not what a quiet one looks like.
     */
    public Busy busy(String lane) {
        return gauges.computeIfAbsent(lane, l -> new Busy());
    }

    /**
     * The lanes that have been inside a single delivery for at least {@code thresholdNanos}.
     *
     * <p>Safe from any thread; the watchdog calls it from one that belongs to no lane.
     */
    public List<Stall> stalled(long thresholdNanos) {
        long now = System.nanoTime();
        List<Stall> found = new ArrayList<>(0);
        for (Map.Entry<String, Busy> e : gauges.entrySet()) {
            Busy busy = e.getValue();
            long since = busy.since;
            if (since != Busy.IDLE && now - since >= thresholdNanos) {
                found.add(new Stall(e.getKey(), now - since, busy.deliveries));
            }
        }
        return found;
    }

    /**
     * A lane that has been inside one delivery for {@code nanos}.
     *
     * @param delivery which delivery, so a watcher can tell one long stall from a second one on the same lane
     */
    public record Stall(String lane, long nanos, long delivery) {
    }

    /** One lane's busy flag. Written by the lane's own thread and read by the watchdog, so nothing locks. */
    public static final class Busy {

        private static final long IDLE = Long.MIN_VALUE;

        private volatile long since = IDLE;
        private volatile long deliveries;

        private Busy() {
        }

        /** The lane's thread is starting a delivery. Only that thread calls this. */
        public void enter() {
            // Count before stamping: a reader that sees the new stamp then sees the new count.
            deliveries++;
            since = System.nanoTime();
        }

        /** The delivery is over, however it ended. */
        public void exit() {
            since = IDLE;
        }

        /** Whether the lane's thread is inside a delivery now. Any thread. */
        boolean inside() {
            return since != IDLE;
        }
    }

    /**
     * Interrupt every live thread in the lane placed under {@code name}: the component's own thread and any
     * thread its code created, including the workers of an executor it built.
     *
     * <p>A request, not a kill. An interrupt wakes an interruptible blocking call and sets a flag; a thread
     * spinning in a loop that never checks it ignores this, and Java cannot safely stop such a thread. What it
     * cannot reach is threads made outside the group — a library's shared executor, the common pool — and
     * threads blocked on a monitor or in a native call. Ending the process is the watchdog's job, not this.
     *
     * <p>The names are {@code "logic"} for the logic lane, a declared lane's own name, and {@link #JOB_LANE} for every
     * job in flight at once: a job is stateless and unordered, so there is no one job to name, and an interrupted job
     * that throws goes to the fault policy as any job that throws does.
     *
     * @return whether a lane by that name has been placed
     */
    public boolean interruptLane(String name) {
        ThreadGroup group = groups.get(name);
        if (group == null) {
            return false;
        }
        group.interrupt();
        return true;
    }

    /**
     * Stop everything, giving work in flight a bounded chance to finish first.
     *
     * <p>Drain then stop, in that order and on a timer. Not cosmetic: {@code FAIL} is the default backpressure
     * and it resolves through a process-wide fault, so getting shutdown ordering wrong kills the process rather
     * than dropping a message. Component threads are asked first and interrupted only if they outstay
     * {@link #STOP_NANOS}, because a component that is mid-publish has somewhere to put its result and an
     * interrupted one does not.
     *
     * <p>Reverse placement order, which is the same rule the container's {@code Disposer} uses everywhere else.
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        long deadline = System.nanoTime() + STOP_NANOS;

        // The interrupt is how a component is *asked*: closed is already true, and a component's drain loop
        // reads it, does its last drain and returns. The interrupt only shortens the park it may be sitting
        // in, so a stop costs one drain period rather than the whole of one mailbox timeout.
        for (int i = components.size() - 1; i >= 0; i--) {
            components.get(i).interrupt();
        }
        for (int i = components.size() - 1; i >= 0; i--) {
            join(components.get(i), deadline);
        }
        components.clear();

        List<ExecutorService> named;
        synchronized (this) {
            named = new ArrayList<>(namedJobs.values());
        }
        for (ExecutorService pool : named) {
            pool.shutdown();
        }
        jobs.shutdown();
        for (int i = named.size() - 1; i >= 0; i--) {
            awaitOrStop(named.get(i), deadline);
        }
        awaitOrStop(jobs, deadline);
    }

    /** Whether {@link #close} has run. A component checks this to know an interrupt was a shutdown. */
    public boolean closed() {
        return closed;
    }

    private static void join(Thread t, long deadline) {
        long left = deadline - System.nanoTime();
        if (left <= 0) {
            return;
        }
        try {
            t.join(TimeUnit.NANOSECONDS.toMillis(left) + 1);
        } catch (InterruptedException e) {
            // The thread closing the lanes was itself interrupted. Stop waiting, keep the flag, and let the
            // daemon threads go with the process — the alternative is swallowing an interrupt during shutdown,
            // which is how a quit turns into a hang.
            Thread.currentThread().interrupt();
        }
    }

    private static void awaitOrStop(ExecutorService lane, long deadline) {
        long left = deadline - System.nanoTime();
        try {
            if (left > 0 && lane.awaitTermination(left, TimeUnit.NANOSECONDS)) {
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        lane.shutdownNow();
    }

    private static ExecutorService boundedJobs(ThreadGroup group) {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(JOB_THREADS, JOB_THREADS, 30L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), named(JOB_LANE, group));
        // An idle application should not sit on threads it is not using, and letting the core time out makes
        // the bound a ceiling rather than a floor.
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /**
     * Daemon platform threads, named for their lane and made in its group.
     *
     * <p>The name is load-bearing rather than decorative: "worker thread" used to mean 0.1's handler lane and its
     * offload lane both, which is one name for two lanes with different rules in the documentation applications
     * read — and in the thread dump they reach for when one of them is the problem.
     */
    private static ThreadFactory named(String lane, ThreadGroup group) {
        AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(group, r, "vexel-" + lane + "-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }
}

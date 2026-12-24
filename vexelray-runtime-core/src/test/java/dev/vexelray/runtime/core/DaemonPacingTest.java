package dev.vexelray.runtime.core;

import org.junit.jupiter.api.Test;
import sibarum.atchung.Sender;
import sibarum.atchung.Topic;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A daemon's pacing (clean-slate plan Q20, R4): a lone message heard at once, a storm a batch a frame, a batch limit,
 * two daemons answering each other paced to the frame, and the watchdog's per-daemon timeouts.
 */
final class DaemonPacingTest {

    record Ping(int n) {
        static final Topic<Ping> TOPIC = Topic.edge(Ping.class);
    }

    record Pong(int n) {
        static final Topic<Pong> TOPIC = Topic.edge(Pong.class);
    }

    private static Host host() {
        return new Host(Launch.parse(new String[0], "demo", Set.of()), new RuntimeInfo("demo"), status -> { });
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(5, TimeUnit.SECONDS), "timed out");
    }

    private static long ms(long nanos) {
        return TimeUnit.NANOSECONDS.toMillis(nanos);
    }

    @Test
    void aLoneMessageIsHeardAtOnceAndAgainAfterAQuietFrame() throws Exception {
        try (Host host = host()) {
            Daemons d = host.daemons();
            Daemons.Daemon lone = d.daemon("lone", false, d.pacing().frame("300ms"));
            List<Long> heardAt = Collections.synchronizedList(new ArrayList<>());
            CountDownLatch first = new CountDownLatch(1);
            CountDownLatch second = new CountDownLatch(2);
            d.mailbox(lone, "Lone#ping", Ping.TOPIC, (p, s) -> {
                heardAt.add(System.nanoTime());
                first.countDown();
                second.countDown();
            }, 64);
            host.start();

            long sent = System.nanoTime();
            host.bus().publish(Ping.TOPIC, new Ping(1));
            await(first);
            assertTrue(ms(heardAt.get(0) - sent) < 150, "heard at once: " + ms(heardAt.get(0) - sent) + " ms");

            Thread.sleep(700);              // its frame passes with nothing queued: it parks on its mailbox
            sent = System.nanoTime();
            host.bus().publish(Ping.TOPIC, new Ping(2));
            await(second);
            assertTrue(ms(heardAt.get(1) - sent) < 150, "at once again: " + ms(heardAt.get(1) - sent) + " ms");
        }
    }

    /** A frame shorter than any park is still that short: a daemon that wakes itself goes round about once in it. */
    @Test
    void aFrameBelowAMillisecondIsKept() throws Exception {
        try (Host host = host()) {
            Daemons d = host.daemons();
            Daemons.Daemon quick = d.daemon("quick", false, d.pacing().frame("100us"));
            long[] at = new long[1_001];
            CountDownLatch done = new CountDownLatch(1);
            d.mailbox(quick, "Quick#ping", Ping.TOPIC, (p, s) -> {
                at[p.n()] = System.nanoTime();
                if (p.n() + 1 < at.length) {
                    host.bus().publish(Ping.TOPIC, new Ping(p.n() + 1));
                } else {
                    done.countDown();
                }
            }, 64);
            host.start();
            host.bus().publish(Ping.TOPIC, new Ping(0));
            await(done);
            long[] gaps = new long[at.length - 1];
            for (int i = 0; i < gaps.length; i++) {
                gaps[i] = at[i + 1] - at[i];
            }
            java.util.Arrays.sort(gaps);
            long median = gaps[gaps.length / 2] / 1_000;
            assertTrue(median >= 90 && median < 500, "a frame of 100 us took " + median + " us");
        }
    }

    /** What arrives while a batch runs waits for the next frame, and is then taken whole, in one batch. */
    @Test
    void aStormIsTakenABatchAFrame() throws Exception {
        try (Host host = host()) {
            Daemons d = host.daemons();
            Daemons.Daemon busy = d.daemon("busy", false, d.pacing().frame("200ms"));
            CountDownLatch inFirst = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch all = new CountDownLatch(31);
            List<long[]> seen = Collections.synchronizedList(new ArrayList<>());   // {batch, nanos}
            d.mailbox(busy, "Busy#ping", Ping.TOPIC, (p, s) -> {
                seen.add(new long[] {busy.batches(), System.nanoTime()});
                if (p.n() == 0) {
                    inFirst.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                all.countDown();
            }, 64);
            host.start();

            host.bus().publish(Ping.TOPIC, new Ping(0));
            await(inFirst);
            for (int i = 1; i <= 30; i++) {
                host.bus().publish(Ping.TOPIC, new Ping(i));
            }
            release.countDown();
            await(all);

            long firstBatch = seen.get(0)[0];
            assertTrue(seen.subList(1, 31).stream().allMatch(s -> s[0] == firstBatch + 1),
                    "the thirty in the one next batch");
            long gap = ms(seen.get(1)[1] - seen.get(0)[1]);
            assertTrue(gap >= 180, "the next batch waited for the frame: " + gap + " ms");
        }
    }

    @Test
    void aBatchLimitLeavesTheRestForTheNextFrameInOrder() throws Exception {
        try (Host host = host()) {
            Daemons d = host.daemons();
            Daemons.Daemon limited = d.daemon("limited", false, d.pacing().frame("50ms").batch(10));
            CountDownLatch inFirst = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch all = new CountDownLatch(26);
            List<long[]> seen = Collections.synchronizedList(new ArrayList<>());   // {n, batch}
            d.mailbox(limited, "Limited#ping", Ping.TOPIC, (p, s) -> {
                seen.add(new long[] {p.n(), limited.batches()});
                if (p.n() == 0) {
                    inFirst.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                all.countDown();
            }, 64);
            host.start();

            host.bus().publish(Ping.TOPIC, new Ping(0));
            await(inFirst);
            for (int i = 1; i <= 25; i++) {
                host.bus().publish(Ping.TOPIC, new Ping(i));
            }
            release.countDown();
            await(all);

            long base = seen.get(0)[1];
            for (int i = 0; i < seen.size(); i++) {
                assertEquals(i, seen.get(i)[0], "in order");
            }
            for (int i = 1; i <= 25; i++) {
                assertEquals(base + 1 + (i - 1) / 10, seen.get(i)[1], "ten a batch: message " + i);
            }
        }
    }

    /**
     * Two daemons answering each other forever: paced, each answer waits for its receiver's frame; back to back, they
     * spin. The pace is what keeps a feedback loop from taking the process.
     */
    @Test
    void twoDaemonsAnsweringEachOtherArePacedToTheFrame() throws Exception {
        int paced = exchanges(Pacing.HEADLESS.frame("50ms"), 600);
        int spun = exchanges(Pacing.HEADLESS.frame("0"), 600);
        assertTrue(paced <= 2 * (600 / 50) + 6, "paced to the frame: " + paced + " in 600 ms");
        assertTrue(paced >= 8, "but still answering: " + paced);
        assertTrue(spun > 10 * paced, "back to back spins: " + spun + " against " + paced);
    }

    private static int exchanges(Pacing pacing, long millis) throws Exception {
        AtomicInteger count = new AtomicInteger();
        try (Host host = host()) {
            Daemons d = host.daemons();
            Daemons.Daemon a = d.daemon("a", false, pacing);
            Daemons.Daemon b = d.daemon("b", false, pacing);
            Sender<Pong> pong = d.sender(a, Pong.TOPIC);
            Sender<Ping> ping = d.sender(b, Ping.TOPIC);
            d.mailbox(a, "A#ping", Ping.TOPIC, (p, s) -> {
                count.incrementAndGet();
                pong.send(new Pong(p.n() + 1));
            }, 64);
            d.mailbox(b, "B#pong", Pong.TOPIC, (p, s) -> {
                count.incrementAndGet();
                ping.send(new Ping(p.n() + 1));
            }, 64);
            host.start();
            host.bus().publish(Ping.TOPIC, new Ping(0));
            Thread.sleep(millis);
            return count.get();
        }
    }

    @Test
    void theWatchdogIsToldOfALongBatchByTheDaemonsOwnTimeout() throws Exception {
        try (Host host = host()) {
            Daemons d = host.daemons();
            Daemons.Daemon slow = d.daemon("slow", false, d.pacing().stall("100ms"));
            d.daemon("patient", false, d.pacing());
            CountDownLatch in = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            d.mailbox(slow, "Slow#ping", Ping.TOPIC, (p, s) -> {
                in.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, 64);
            host.start();
            assertTrue(d.stalled().isEmpty());
            host.bus().publish(Ping.TOPIC, new Ping(0));
            await(in);
            Thread.sleep(200);
            List<Lanes.Stall> stalls = d.stalled();
            release.countDown();
            assertEquals(1, stalls.size(), stalls.toString());
            assertEquals("daemon slow", stalls.get(0).lane());
            assertEquals(100_000_000L, d.shortestTimeoutNanos());
        }
    }

    @Test
    void theWatchdogIsToldOfADaemonBusyEveryFrame() throws Exception {
        AtomicInteger count = new AtomicInteger();
        try (Host host = host()) {
            Daemons d = host.daemons();
            Pacing pacing = d.pacing().frame("20ms").busy("200ms");
            Daemons.Daemon a = d.daemon("a", false, pacing);
            Daemons.Daemon b = d.daemon("b", false, pacing);
            d.daemon("quiet", false, pacing);
            Sender<Pong> pong = d.sender(a, Pong.TOPIC);
            Sender<Ping> ping = d.sender(b, Ping.TOPIC);
            d.mailbox(a, "A#ping", Ping.TOPIC, (p, s) -> pong.send(new Pong(count.incrementAndGet())), 64);
            d.mailbox(b, "B#pong", Pong.TOPIC, (p, s) -> ping.send(new Ping(count.incrementAndGet())), 64);
            host.start();
            host.bus().publish(Ping.TOPIC, new Ping(0));
            Thread.sleep(400);
            // One side, at least: the other may find its answer only after its own frame, and so park on its mailbox
            // each time. A loop needs only one of its daemons reported to be found.
            List<String> lanes = d.stalled().stream().map(Lanes.Stall::lane).sorted().toList();
            assertTrue(!lanes.isEmpty() && lanes.stream().allMatch(l -> l.endsWith("(busy every frame)")),
                    lanes.toString());
            assertTrue(lanes.stream().allMatch(l -> l.startsWith("daemon a ") || l.startsWith("daemon b ")));
        }
    }

    @Test
    void theSharedPacingIsSetBeforeAnyDaemon() {
        Daemons d = new Daemons(sibarum.atchung.Atchung.create());
        d.pacing(Pacing.HEADLESS.frame("10ms"));
        assertEquals(Duration.ofMillis(10), d.daemon("x").pacing().frame());
        assertThrows(IllegalStateException.class, () -> d.pacing(Pacing.HEADLESS));
    }

    @Test
    void aDurationIsANumberAndAUnit() {
        assertEquals(Duration.ofMillis(50), Pacing.duration("50ms"));
        assertEquals(Duration.ofSeconds(2), Pacing.duration("2s"));
        assertEquals(Duration.ZERO, Pacing.duration("0"));
        assertThrows(IllegalArgumentException.class, () -> Pacing.duration("50"));
        assertThrows(IllegalArgumentException.class, () -> Pacing.duration("1.5s"));
        assertThrows(IllegalArgumentException.class, () -> Pacing.HEADLESS.batch(0));
        assertEquals(Integer.MAX_VALUE, Pacing.HEADLESS.drainLimit());
    }
}

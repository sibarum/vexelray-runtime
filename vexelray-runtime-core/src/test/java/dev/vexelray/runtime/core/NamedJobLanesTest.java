package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Job;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Topic;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Named job lanes, {@code @Job(lane = ...)} (components.md section 14, question 2). */
final class NamedJobLanesTest {

    record DrawTile(int index) {
        static final Topic<DrawTile> TOPIC = Topic.edge(DrawTile.class);
    }

    record TileDrawn(int index, String thread) {
        static final Topic<TileDrawn> TOPIC = Topic.edge(TileDrawn.class);
    }

    @Test
    void aNamedLaneIsAPoolOfItsOwnWithItsOwnThreads() throws Exception {
        try (Lanes lanes = new Lanes()) {
            ExecutorService render = lanes.jobs("render");
            assertSame(render, lanes.jobs("render"));
            assertSame(lanes.jobs(), lanes.jobs(Job.SHARED_LANE));
            String name = render.submit(() -> Thread.currentThread().getName()).get(5, TimeUnit.SECONDS);
            assertTrue(name.startsWith("vexel-job-render-"), name);
        }
    }

    /** The point of a named lane: a shared lane full of blocked reads does not hold a render up. */
    @Test
    void aFullSharedLaneDoesNotHoldANamedOneUp() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (Lanes lanes = new Lanes()) {
            for (int i = 0; i < 64; i++) {
                lanes.jobs().execute(() -> {
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            assertEquals("drawn", lanes.jobs("render").submit(() -> "drawn").get(5, TimeUnit.SECONDS));
            release.countDown();
        }
    }

    @Test
    void aNamedLaneIsInterruptedWithTheJobLaneOrAlone() throws Exception {
        try (Lanes lanes = new Lanes()) {
            for (String sweep : new String[]{Lanes.JOB_LANE, Lanes.JOB_LANE + ":render"}) {
                CountDownLatch blocked = new CountDownLatch(1);
                CompletableFuture<Boolean> interrupted = new CompletableFuture<>();
                lanes.jobs("render").execute(() -> {
                    blocked.countDown();
                    try {
                        Thread.sleep(10_000);
                        interrupted.complete(false);
                    } catch (InterruptedException e) {
                        interrupted.complete(true);
                    }
                });
                assertTrue(blocked.await(5, TimeUnit.SECONDS));
                assertTrue(lanes.interruptLane(sweep), sweep);
                assertTrue(interrupted.get(5, TimeUnit.SECONDS), sweep);
            }
        }
    }

    @Test
    void closingTheLanesClosesTheNamedOnesAndRefusesNewOnes() {
        Lanes lanes = new Lanes();
        ExecutorService render = lanes.jobs("render");
        lanes.close();
        assertTrue(render.isShutdown());
        assertThrows(IllegalStateException.class, () -> lanes.jobs("export"));
    }

    @Test
    void aLaneNameIsAName() {
        try (Lanes lanes = new Lanes()) {
            assertThrows(IllegalArgumentException.class, () -> lanes.jobs("two words"));
            assertThrows(IllegalArgumentException.class, () -> lanes.jobs(""));
        }
    }

    /** What the generated wiring calls for {@code @Job(lane = "render")}: the job runs there and its reply is heard. */
    @Test
    void aJobOnANamedLaneRunsThereAndReplies() throws Exception {
        CompletableFuture<TileDrawn> heard = new CompletableFuture<>();
        try (Host host = new Host(Launch.parse(new String[0], "demo", Set.of()), new RuntimeInfo("demo"), s -> { })) {
            Jobs.reply(host, "app.DrawTileJob", "render", DrawTile.TOPIC,
                    t -> new TileDrawn(t.index(), Thread.currentThread().getName()), TileDrawn.TOPIC);
            host.bus().subscribe(TileDrawn.TOPIC, heard::complete);
            host.start();
            host.bus().publish(DrawTile.TOPIC, new DrawTile(7));
            TileDrawn drawn = heard.get(5, TimeUnit.SECONDS);
            assertEquals(7, drawn.index());
            assertTrue(drawn.thread().startsWith("vexel-job-render-"), drawn.thread());
        }
    }

    /** A test's lanes with a supplied shared pool still make named ones. */
    @Test
    void suppliedSharedPoolStillMakesNamedLanes() throws Exception {
        try (Lanes lanes = new Lanes(Executors.newSingleThreadExecutor())) {
            assertEquals(1, lanes.jobs("render").submit(() -> 1).get(5, TimeUnit.SECONDS));
        }
    }
}

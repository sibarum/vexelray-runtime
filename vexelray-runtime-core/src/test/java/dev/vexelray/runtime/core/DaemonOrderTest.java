package dev.vexelray.runtime.core;

import org.junit.jupiter.api.Test;
import sibarum.atchung.Topic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A daemon's order across topics and its supersession by message (components.md section 14, questions 1 and 3), on
 * atchung's ordered pump and its queued questions.
 */
final class DaemonOrderTest {

    record SetPalette(String name) {
        static final Topic<SetPalette> TOPIC = Topic.edge(SetPalette.class);
    }

    /** A state topic, keyed by document: a newer render of a document makes the older one stale. */
    record Render(String doc, int version) {
        static final Topic<Render> TOPIC = Topic.state(Render.class, Render::doc);
    }

    /** A keyed stop: stops the render of its document only. */
    record StopRender(String doc) {
        static final Topic<StopRender> TOPIC = Topic.edge(StopRender.class, StopRender::doc);
    }

    /** An edge: each export is work of its own. */
    record Export(int n) {
        static final Topic<Export> TOPIC = Topic.edge(Export.class);
    }

    private static Host host() {
        return new Host(Launch.parse(new String[0], "demo", Set.of()), new RuntimeInfo("demo"), status -> { });
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(5, TimeUnit.SECONDS), "timed out");
    }

    /** Subscribed render-first, sent palette-first: the palette is heard first, as it arrived (T5.6). */
    @Test
    void aDaemonHearsInArrivalOrderAcrossTopics() throws Exception {
        List<String> heard = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(2);
        try (Host host = host()) {
            Daemons d = host.daemons();
            Daemons.Daemon renderer = d.daemon("renderer");
            d.mailbox(renderer, "Renderer#render", Render.TOPIC, (r, s) -> {
                heard.add("render " + r.doc());
                done.countDown();
            }, 64);
            d.mailbox(renderer, "Renderer#palette", SetPalette.TOPIC, (p, s) -> {
                heard.add("palette " + p.name());
                done.countDown();
            }, 64);
            host.bus().publish(SetPalette.TOPIC, new SetPalette("dark"));
            host.bus().publish(Render.TOPIC, new Render("a", 1));
            host.start();
            await(done);
        }
        assertEquals(List.of("palette dark", "render a"), heard);
    }

    /**
     * A newer render of the same document supersedes the one running, which returns; the newer one is then delivered.
     * A render of another document does not: it waits, and the first runs to its end.
     */
    @Test
    void aNewerStateMessageForTheSameKeySupersedesTheDelivery() throws Exception {
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        try (Host host = host()) {
            Daemons d = host.daemons();
            Daemons.Daemon renderer = d.daemon("renderer");
            d.mailbox(renderer, "Renderer#render", Render.TOPIC, (r, superseded) -> {
                if (r.version() == 1) {
                    running.countDown();
                    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    while (System.nanoTime() < until) {
                        if (superseded.now()) {
                            said.add(r.doc() + r.version() + " superseded");
                            return;
                        }
                        if (release.getCount() == 0) {
                            said.add(r.doc() + r.version() + " ran to the end");
                            return;
                        }
                        Thread.onSpinWait();
                    }
                    said.add(r.doc() + r.version() + " timed out");
                    return;
                }
                said.add(r.doc() + r.version());
                if (r.doc().equals("a") && r.version() == 3) {
                    done.countDown();
                }
            }, 64);
            host.start();
            host.bus().publish(Render.TOPIC, new Render("a", 1));
            await(running);
            host.bus().publish(Render.TOPIC, new Render("b", 2));   // another key: not a reason to stop
            Thread.sleep(50);
            host.bus().publish(Render.TOPIC, new Render("a", 2));   // the same key: stop now
            host.bus().publish(Render.TOPIC, new Render("a", 3));   // folds over a2, which is never delivered
            await(done);
        }
        assertEquals(List.of("a1 superseded", "b2", "a3"), said);
    }

    @Test
    void aKeyedStopSupersedesItsKeyOnly() throws Exception {
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        try (Host host = host()) {
            Daemons d = host.daemons();
            Daemons.Daemon renderer = d.daemon("renderer");
            d.mailbox(renderer, "Renderer#render", Render.TOPIC, (r, superseded) -> {
                running.countDown();
                long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(300);
                while (System.nanoTime() < until) {
                    if (superseded.now()) {
                        said.add(r.doc() + " stopped");
                        done.countDown();
                        return;
                    }
                    Thread.onSpinWait();
                }
                said.add(r.doc() + " finished");
                if (r.doc().equals("b")) {
                    host.bus().publish(StopRender.TOPIC, new StopRender("never-running"));
                }
            }, 64, StopRender.TOPIC);
            host.start();
            host.bus().publish(Render.TOPIC, new Render("b", 1));
            await(running);
            host.bus().publish(StopRender.TOPIC, new StopRender("a"));   // not b's: b finishes
            Thread.sleep(400);
            host.bus().publish(Render.TOPIC, new Render("a", 1));
            Thread.sleep(20);
            host.bus().publish(StopRender.TOPIC, new StopRender("a"));
            await(done);
        }
        assertEquals("b finished", said.get(0));
        assertEquals("a stopped", said.get(said.size() - 1));
    }

    /** Each edge is work of its own: a second export waits behind the first and does not cut it short. */
    @Test
    void anEdgeNeverSupersedesItsOwnTopic() throws Exception {
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        try (Host host = host()) {
            Daemons d = host.daemons();
            Daemons.Daemon exporter = d.daemon("exporter");
            d.mailbox(exporter, "Exporter#export", Export.TOPIC, (e, superseded) -> {
                running.countDown();
                for (int i = 0; i < 20; i++) {
                    if (superseded.now()) {
                        said.add(e.n() + " superseded");
                        done.countDown();
                        return;
                    }
                    sleep(5);
                }
                said.add(e.n() + " done");
                done.countDown();
            }, 64);
            host.start();
            host.bus().publish(Export.TOPIC, new Export(1));
            await(running);
            host.bus().publish(Export.TOPIC, new Export(2));
            await(done);
        }
        assertEquals(List.of("1 done", "2 done"), said);
    }

    @Test
    void aKeyedStopNeedsAKeyedTopic() {
        Daemons d = new Daemons(sibarum.atchung.Atchung.create());
        Daemons.Daemon x = d.daemon("x");
        assertThrows(IllegalArgumentException.class,
                () -> d.mailbox(x, "X#export", Export.TOPIC, (e, s) -> { }, 64, StopRender.TOPIC));
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

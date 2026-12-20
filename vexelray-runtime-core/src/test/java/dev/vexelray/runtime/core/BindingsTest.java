package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Component;
import dev.vexelray.runtime.api.Live;
import dev.vexelray.runtime.api.Owned;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Topic;
import sibarum.probe.Cause;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bindings from hand-written wirings (bindings plan, B0): one publish per batch, derivations once a batch in the order
 * of their inputs, {@code @Changed} after derivations, feedback through the next batch, the last flush before
 * {@code stopping}, one owner and no cycle, a diamond that is consistent on the tick, and the same diamond glitching
 * across daemons.
 */
final class BindingsTest {

    record Doc(String text) {
        static final Topic<Doc> TOPIC = Topic.state(Doc.class);
        static final Doc INITIAL = new Doc("");
    }

    record Typed(String text) {
        static final Topic<Typed> TOPIC = Topic.edge(Typed.class);
    }

    record A(int v) {
        static final Topic<A> TOPIC = Topic.state(A.class);
        static final A INITIAL = new A(0);
    }

    record B(int v) {
        static final Topic<B> TOPIC = Topic.state(B.class);
        static final B INITIAL = new B(0);
    }

    record Sum(int v) {
        static final Topic<Sum> TOPIC = Topic.state(Sum.class);
        static final Sum INITIAL = new Sum(0);
    }

    record Twice(int v) {
        static final Topic<Twice> TOPIC = Topic.state(Twice.class);
        static final Twice INITIAL = new Twice(0);
    }

    record Pair(int x, int y) {
        static final Topic<Pair> TOPIC = Topic.state(Pair.class);
        static final Pair INITIAL = new Pair(0, 0);

        boolean consistent() {
            return y == 10 * x;
        }
    }

    record Tens(int v) {
        static final Topic<Tens> TOPIC = Topic.state(Tens.class);
        static final Tens INITIAL = new Tens(0);
    }

    record Slow(int unused) {
        static final Topic<Slow> TOPIC = Topic.edge(Slow.class);
    }

    private static Host host() {
        return new Host(Launch.parse(new String[0], "demo", Set.of()), new RuntimeInfo("demo"), status -> { });
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(5, TimeUnit.SECONDS), "timed out");
    }

    /** Everything published on {@code topic}, in order, heard inline on the publisher's thread. */
    private static <T> List<T> heard(Host host, Topic<T> topic, CountDownLatch each) {
        List<T> heard = Collections.synchronizedList(new ArrayList<>());
        host.bus().subscribe(topic, m -> {
            heard.add(m);
            each.countDown();
        });
        return heard;
    }

    @Test
    void writesInOneBatchPublishOnce() throws Exception {
        CountDownLatch published = new CountDownLatch(1);
        List<Doc> docs;
        try (Host host = host()) {
            docs = heard(host, Doc.TOPIC, published);
            Daemons.Daemon editor = host.daemons().daemon("editor");
            Owned<Doc> doc = Bindings.daemon(host, editor).owned(Doc.TOPIC, Doc.INITIAL);
            host.daemons().mailbox(editor, "Editor#typed", Typed.TOPIC,
                    (t, s) -> doc.update(d -> new Doc(d.text() + t.text())), Daemons.CAPACITY);
            for (String t : List.of("a", "b", "c")) {
                host.bus().publish(Typed.TOPIC, new Typed(t));     // all wait for the daemon to open: one batch
            }
            host.start();
            await(published);
            Thread.sleep(100);                                     // room for a second publish that must not come
        }
        assertEquals(List.of(new Doc("abc")), docs);
    }

    /**
     * BQ6: a state compared by identity publishes a value rebuilt equal, and not the same instance written again; a
     * reader comparing by identity hears each as a change, and one comparing by {@code equals} only the first.
     */
    @Test
    void aStateComparedByIdentityChangesWhenRebuiltEvenIfEqual() throws Exception {
        CountDownLatch published = new CountDownLatch(2);
        CountDownLatch heardTwice = new CountDownLatch(2);
        List<String> byIdentity = Collections.synchronizedList(new ArrayList<>());
        List<String> byEquals = Collections.synchronizedList(new ArrayList<>());
        Doc same = new Doc("x");
        List<Doc> docs;
        try (Host host = host()) {
            docs = heard(host, Doc.TOPIC, published);
            Daemons.Daemon editor = host.daemons().daemon("editor");
            Owned<Doc> doc = Bindings.daemon(host, editor).owned(Doc.TOPIC, Doc.INITIAL, Bindings.Change.IDENTITY);
            host.daemons().mailbox(editor, "Editor#typed", Typed.TOPIC,
                    (t, s) -> doc.set(t.text().equals("same") ? same : new Doc("x")), Daemons.CAPACITY);
            Bindings sharp = Bindings.daemon(host, host.daemons().daemon("sharp"));
            sharp.onChanged(sharp.live(Doc.TOPIC, Doc.INITIAL, Bindings.Change.IDENTITY), (Doc now) -> {
                byIdentity.add(now.text());
                heardTwice.countDown();
            });
            Bindings plain = Bindings.daemon(host, host.daemons().daemon("plain"));
            plain.onChanged(plain.live(Doc.TOPIC, Doc.INITIAL), (Doc now) -> byEquals.add(now.text()));
            host.start();
            for (String t : List.of("same", "same", "rebuilt")) {
                host.bus().publish(Typed.TOPIC, new Typed(t));
                Thread.sleep(150);                                 // a batch each, frames apart
            }
            await(published);
            await(heardTwice);
            Thread.sleep(100);                                     // room for a third that must not come
        }
        assertEquals(2, docs.size(), "the first write, then the rebuilt one; the same instance again is no change");
        assertTrue(docs.get(0) == same && docs.get(1) != same && docs.get(1).equals(same), docs.toString());
        assertEquals(List.of("x", "x"), byIdentity);
        assertEquals(List.of("x"), byEquals, "equal to what it holds, so no change by equals");
    }

    @Test
    void derivationsRunOnceABatchInTheOrderOfTheirInputsAndHooksSeeThemSettled() throws Exception {
        AtomicInteger sums = new AtomicInteger();
        AtomicInteger twices = new AtomicInteger();
        List<String> hooks = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(1);
        CountDownLatch twicePublished = new CountDownLatch(1);
        List<Twice> published;
        try (Host host = host()) {
            published = heard(host, Twice.TOPIC, twicePublished);
            Daemons.Daemon view = host.daemons().daemon("view");
            Bindings b = Bindings.daemon(host, view);
            Live<A> a = b.live(A.TOPIC, A.INITIAL);
            Live<B> bb = b.live(B.TOPIC, B.INITIAL);
            Live<Sum> sum = b.derive(Sum.TOPIC, Sum.INITIAL, () -> {
                sums.incrementAndGet();
                return new Sum(a.get().v() + bb.get().v());
            }, a, bb);
            Live<Twice> twice = b.derive(Twice.TOPIC, Twice.INITIAL, () -> {
                twices.incrementAndGet();
                return new Twice(2 * sum.get().v());
            }, sum);
            b.onChanged(a, (A now) -> {
                hooks.add("a=" + now.v() + " sum=" + sum.get().v() + " twice=" + twice.get().v());
                done.countDown();
            });
            assertEquals(1, sums.get(), "computed once as the part is built");

            host.bus().publish(A.TOPIC, new A(3));
            host.bus().publish(B.TOPIC, new B(4));
            host.start();
            await(done);
            await(twicePublished);
        }
        assertEquals(2, sums.get(), "once when built, once for the batch that changed both inputs");
        assertEquals(2, twices.get());
        assertEquals(List.of("a=3 sum=7 twice=14"), hooks);
        assertEquals(List.of(new Twice(14)), published);
    }

    // ---- the cause (flows-first P2: a mutation's bindings carry its cause, a flow run's included) ---------------

    private static final Cause.Source WRITERS = Cause.source("bindings test writers", Cause.Kind.INPUT);

    /** Each value published on {@code topic}, as the cause it was published in, heard inline. */
    private static <T> List<Long> causesOf(Host host, Topic<T> topic, CountDownLatch each) {
        List<Long> causes = Collections.synchronizedList(new ArrayList<>());
        host.bus().subscribe(topic, m -> {
            causes.add(Cause.current());
            each.countDown();
        });
        return causes;
    }

    @Test
    void anOwnedValueIsPublishedInTheCauseOfTheWriteThatChangedIt() throws Exception {
        long typing = WRITERS.next();
        CountDownLatch published = new CountDownLatch(1);
        List<Long> causes;
        try (Host host = host()) {
            causes = causesOf(host, Doc.TOPIC, published);
            Daemons.Daemon editor = host.daemons().daemon("editor");
            Owned<Doc> doc = Bindings.daemon(host, editor).owned(Doc.TOPIC, Doc.INITIAL);
            host.daemons().mailbox(editor, "Editor#typed", Typed.TOPIC,
                    (t, s) -> doc.update(d -> new Doc(d.text() + t.text())), Daemons.CAPACITY);
            Cause.within(typing, () -> host.bus().publish(Typed.TOPIC, new Typed("a")));
            host.start();
            await(published);
        }
        assertEquals(List.of(typing), causes, "published at the flush, in the typing's cause, not the flush's");
    }

    @Test
    void aDerivedValueIsPublishedInTheCauseOfItsInputWrittenLastAndAHookInItsValues() throws Exception {
        long first = WRITERS.next();
        long second = WRITERS.next();
        CountDownLatch done = new CountDownLatch(1);
        CountDownLatch twicePublished = new CountDownLatch(1);
        List<Long> hooks = Collections.synchronizedList(new ArrayList<>());
        List<Long> twices;
        try (Host host = host()) {
            twices = causesOf(host, Twice.TOPIC, twicePublished);
            Daemons.Daemon view = host.daemons().daemon("view");
            Bindings b = Bindings.daemon(host, view);
            Live<A> a = b.live(A.TOPIC, A.INITIAL);
            Live<B> bb = b.live(B.TOPIC, B.INITIAL);
            Live<Sum> sum = b.derive(Sum.TOPIC, Sum.INITIAL, () -> new Sum(a.get().v() + bb.get().v()), a, bb);
            b.derive(Twice.TOPIC, Twice.INITIAL, () -> new Twice(2 * sum.get().v()), sum);
            b.onChanged(a, (A now) -> {
                hooks.add(Cause.current());
                done.countDown();
            });
            Cause.within(first, () -> host.bus().publish(A.TOPIC, new A(3)));
            Cause.within(second, () -> host.bus().publish(B.TOPIC, new B(4)));
            host.start();
            await(done);
            await(twicePublished);
        }
        assertEquals(List.of(second), twices, "Twice derives from Sum, whose input written last was B");
        assertEquals(List.of(first), hooks, "a's hook runs in the cause that changed a");
    }

    @Test
    void aDerivedValueThatDiffersFromItsInitialIsPublishedAtTheStartWithoutFiringHooks() throws Exception {
        CountDownLatch published = new CountDownLatch(1);
        List<String> fired = Collections.synchronizedList(new ArrayList<>());
        List<Tens> tens;
        try (Host host = host()) {
            tens = heard(host, Tens.TOPIC, published);
            Daemons.Daemon d = host.daemons().daemon("tens");
            Bindings b = Bindings.daemon(host, d);
            Live<A> a = b.live(A.TOPIC, new A(7));            // a part may start from a value of its own
            Live<Tens> t = b.derive(Tens.TOPIC, Tens.INITIAL, () -> new Tens(10 * a.get().v()), a);
            b.onChanged(t, (Tens now) -> fired.add("tens " + now.v()));
            host.start();
            await(published);
            Thread.sleep(50);
        }
        assertEquals(List.of(new Tens(70)), tens);
        assertEquals(List.of(), fired, "no hook for an initial value");
    }

    @Test
    void aHookThatWritesIsPublishedAtTheNextBatch() throws Exception {
        CountDownLatch three = new CountDownLatch(3);
        List<A> counts;
        try (Host host = host()) {
            counts = heard(host, A.TOPIC, three);
            Daemons.Daemon counter = host.daemons().daemon("counter");
            Bindings b = Bindings.daemon(host, counter);
            Owned<A> count = b.owned(A.TOPIC, A.INITIAL);
            b.onChanged(count, (A now) -> {
                if (now.v() < 3) {
                    count.set(new A(now.v() + 1));
                }
            });
            host.daemons().mailbox(counter, "Counter#go", Typed.TOPIC, (t, s) -> count.set(new A(1)), 64);
            host.start();
            host.bus().publish(Typed.TOPIC, new Typed("go"));
            await(three);
        }
        assertEquals(List.of(new A(1), new A(2), new A(3)), counts);
    }

    @Test
    void theCloseFlushesWhatTheLastBatchWroteBeforeTheStoppingHooks() throws Exception {
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch running = new CountDownLatch(1);
        try (Host host = host()) {
            host.bus().subscribe(Doc.TOPIC, d -> said.add("published " + d.text()));
            Daemons.Daemon store = host.daemons().daemon("store");
            Owned<Doc> doc = Bindings.daemon(host, store).owned(Doc.TOPIC, Doc.INITIAL);
            host.daemons().mailbox(store, "Store#slow", Slow.TOPIC, (m, s) -> {
                running.countDown();
                while (!s.now()) {
                    Thread.onSpinWait();
                }
                doc.set(new Doc("last"));       // written as the close begins: no batch end will follow it
            }, 64);
            host.daemons().hook(host.lifecycle(), store, "stopping", () -> said.add("stopping"));
            host.start();
            host.bus().publish(Slow.TOPIC, new Slow(0));
            await(running);
        }
        assertEquals(List.of("published last", "stopping"), said);
    }

    @Test
    void aStateHasOneOwner() {
        try (Host host = host()) {
            Bindings.daemon(host, host.daemons().daemon("one")).owned(Doc.TOPIC, Doc.INITIAL);
            Bindings two = Bindings.daemon(host, host.daemons().daemon("two"));
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> two.derive(Doc.TOPIC, Doc.INITIAL, () -> Doc.INITIAL));
            assertTrue(e.getMessage().contains("two owners, one and two (derived)"), e.getMessage());
        }
    }

    @Test
    void anEdgeIsNotBound() {
        try (Host host = host()) {
            Bindings b = Bindings.daemon(host, host.daemons().daemon("one"));
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> b.live(Typed.TOPIC, new Typed("")));
            assertTrue(e.getMessage().contains("edge topic"), e.getMessage());
        }
    }

    @Test
    void derivationsInACycleDoNotStart() {
        try (Host host = host()) {
            Bindings p = Bindings.daemon(host, host.daemons().daemon("p"));
            Live<A> a = p.live(A.TOPIC, A.INITIAL);
            p.derive(B.TOPIC, B.INITIAL, () -> new B(a.get().v()), a);
            Bindings q = Bindings.daemon(host, host.daemons().daemon("q"));
            Live<B> b = q.live(B.TOPIC, B.INITIAL);
            q.derive(A.TOPIC, A.INITIAL, () -> new A(b.get().v()), b);
            IllegalStateException e = assertThrows(IllegalStateException.class, host::start);
            assertTrue(e.getMessage().contains("cycle"), e.getMessage());
            assertFalse(host.started());
        }
    }

    /**
     * The diamond on components, made in the order that would glitch (the reader first): {@code source} owns X,
     * {@code mid} derives Y = 10X, {@code sink} derives (X, Y). The logic lane flushes them in the order of their reads
     * and hands each published value on in the same pass, so the sink never sees a new X beside an old Y.
     */
    @Test
    void aDiamondOfComponentsIsConsistentAtEveryTick() throws Exception {
        List<Pair> seen = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch last = new CountDownLatch(1);
        try (Host host = host()) {
            String lane = Component.DEFAULT_LANE;
            Bindings sink = Bindings.component(host, "sink", lane);
            Live<A> sx = sink.live(A.TOPIC, A.INITIAL);
            Live<Tens> sy = sink.live(Tens.TOPIC, Tens.INITIAL);
            Live<Pair> pair = sink.derive(Pair.TOPIC, Pair.INITIAL, () -> new Pair(sx.get().v(), sy.get().v()), sx, sy);
            sink.onChanged(pair, (Pair p) -> {
                seen.add(p);
                if (p.x() == 5) {
                    last.countDown();
                }
            });

            Bindings mid = Bindings.component(host, "mid", lane);
            Live<A> mx = mid.live(A.TOPIC, A.INITIAL);
            mid.derive(Tens.TOPIC, Tens.INITIAL, () -> new Tens(10 * mx.get().v()), mx);

            Owned<A> x = Bindings.component(host, "source", lane).owned(A.TOPIC, A.INITIAL);
            Inboxes.mailbox(host, "source", lane, "Source#typed", Typed.TOPIC,
                    t -> x.set(new A(Integer.parseInt(t.text()))), 64);

            host.start();
            for (int i = 1; i <= 5; i++) {
                host.bus().publish(Typed.TOPIC, new Typed(String.valueOf(i)));
                Thread.sleep(20);
            }
            await(last);
        }
        assertFalse(seen.isEmpty());
        for (Pair p : seen) {
            assertTrue(p.consistent(), "the sink saw " + p + " in " + seen);
        }
    }

    /**
     * The same diamond across daemons glitches, which is the plan's BQ3, reproduced so it is decided against a real
     * case: the sink hears X before the mid daemon's Y, and derives a pair with a new X and an old Y for a batch. It
     * settles once Y arrives.
     */
    @Test
    void theSameDiamondAcrossDaemonsGlitchesAndThenSettles() throws Exception {
        List<Pair> seen = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch settled = new CountDownLatch(1);
        try (Host host = host()) {
            Daemons d = host.daemons();
            Daemons.Daemon source = d.daemon("source");
            Owned<A> x = Bindings.daemon(host, source).owned(A.TOPIC, A.INITIAL);
            d.mailbox(source, "Source#typed", Typed.TOPIC, (t, s) -> x.set(new A(Integer.parseInt(t.text()))), 64);

            Bindings mid = Bindings.daemon(host, d.daemon("mid"));
            Live<A> mx = mid.live(A.TOPIC, A.INITIAL);
            mid.derive(Tens.TOPIC, Tens.INITIAL, () -> {
                if (mx.get().v() != 0) {
                    sleep(100);                 // a slow derivation: the sink's batch with X ends before Y exists
                }
                return new Tens(10 * mx.get().v());
            }, mx);

            Bindings sink = Bindings.daemon(host, d.daemon("sink"));
            Live<A> sx = sink.live(A.TOPIC, A.INITIAL);
            Live<Tens> sy = sink.live(Tens.TOPIC, Tens.INITIAL);
            Live<Pair> pair = sink.derive(Pair.TOPIC, Pair.INITIAL, () -> new Pair(sx.get().v(), sy.get().v()), sx, sy);
            sink.onChanged(pair, (Pair p) -> {
                seen.add(p);
                if (p.consistent() && p.x() == 1) {
                    settled.countDown();
                }
            });

            host.start();
            host.bus().publish(Typed.TOPIC, new Typed("1"));
            await(settled);
        }
        assertEquals(List.of(new Pair(1, 0), new Pair(1, 10)), seen);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

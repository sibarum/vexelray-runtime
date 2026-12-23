package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Daemons;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.core.Wiring;
import dev.vexelray.runtime.host.Headless;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A connect end declared many (clean-slate plan Q24, ruled A), from hand-written wirings joined as the knowledge
 * engine's replicas are: each accepts those numbered above it and connects to those below, over one link a pair, and
 * tells any other something of its own, in the same kind of message whichever side opened the link.
 */
final class ManyTest {

    private static final Duration WAIT = Duration.ofSeconds(10);

    /** One replica to another: carried both ways. */
    @IntrabufMessage(name = "test.many.Tell")
    record Tell(int from, int to, int n) {
        static final Topic<Tell> TOPIC = Topic.edge(Tell.class);
    }

    /** What an accept end that is not a replica's carries: none a replica knows. */
    @IntrabufMessage(name = "test.many.Other")
    record Other(int n) {
        static final Topic<Other> TOPIC = Topic.edge(Other.class);
    }

    /** Local to a test: a replica is to tell another, or, with {@code n} negative, to close its link. */
    record Order(int to, int n) {
        static final Topic<Order> TOPIC = Topic.edge(Order.class);
    }

    /** Local to a test: what a replica heard, and by which peer. */
    record Heard(Peer by, Tell tell) {
        static final Topic<Heard> TOPIC = Topic.edge(Heard.class);
    }

    private static List<String> addresses(Link.Transport transport, int n) throws IOException {
        String unique = Long.toString(System.nanoTime());
        List<String> all = new ArrayList<>();
        List<ServerSocket> held = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            all.add(switch (transport) {
                case LOCAL -> "local:many-" + unique + "-" + i;
                case UDS -> "uds:" + Path.of(System.getProperty("java.io.tmpdir"), "vexel-many-" + unique + "-" + i);
                case TCP -> {
                    ServerSocket free = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                    held.add(free);
                    yield "tcp:127.0.0.1:" + free.getLocalPort();
                }
            });
        }
        for (ServerSocket s : held) {
            s.close();
        }
        return all;
    }

    /** Replica {@code me}: it accepts at its own address and connects to each before it. */
    private static final class Replica extends Wiring {
        final int me;
        final List<String> addresses;
        final int outbox;
        final boolean required;
        final AtomicReference<Connectors> connectors = new AtomicReference<>();
        /** Run on the replica's daemon for each it hears. */
        volatile Runnable onTell = () -> { };

        Replica(int me, List<String> addresses, int outbox, boolean required) {
            this.me = me;
            this.addresses = addresses;
            this.outbox = outbox;
            this.required = required;
        }

        Replica(int me, List<String> addresses) {
            this(me, addresses, 256, false);
        }

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("replica" + me);
        }

        @Override
        public java.util.Set<String> settingKeys() {
            return java.util.Set.of(Link.connectsKey("below"), Link.connectKey("below"));
        }

        @Override
        public void run(Host host) {
            Daemons daemons = host.daemons();
            Daemons.Daemon d = daemons.daemon("replicator");
            PeerSender<Tell> tell = new PeerSender<>(List.of(daemons.sender(d, Peers.to("above", Tell.TOPIC)),
                    daemons.sender(d, Peers.to("below", Tell.TOPIC))));
            Map<Integer, Peer> above = new ConcurrentHashMap<>();
            for (String end : List.of("above", "below")) {
                daemons.mailbox(d, "Replicator#tell@" + end, Peers.from(end, Tell.TOPIC), (m, superseded) -> {
                    onTell.run();
                    if (end.equals("above")) {
                        above.put(m.message().from(), m.peer());
                    }
                    host.bus().publish(Heard.TOPIC, new Heard(m.peer(), m.message()));
                }, Daemons.CAPACITY);
            }
            daemons.mailbox(d, "Replicator#order", Order.TOPIC, (o, superseded) -> {
                Peer to = o.to() < me ? Peer.at("below", o.to()) : above.get(o.to());
                if (o.n() < 0) {
                    tell.close(to);
                } else {
                    tell.send(to, new Tell(me, o.to(), o.n()));
                }
            }, Daemons.CAPACITY);
            Link.accept(host, "above").at(addresses.get(me)).outbox(outbox)
                    .up(Tell.TOPIC, ManyTest_TellIntrabuf.CODEC).down(Tell.TOPIC, ManyTest_TellIntrabuf.CODEC).open();
            connectors.set(Link.connect(host, "below").to("above").required(required).outbox(outbox)
                    .up(Tell.TOPIC, ManyTest_TellIntrabuf.CODEC).down(Tell.TOPIC, ManyTest_TellIntrabuf.CODEC)
                    .openMany(addresses.subList(0, me).toArray(String[]::new)));
        }
    }

    private static Runtimes.Running launch(Replica r, String... args) {
        return Runtimes.of(r).hearing(Heard.TOPIC, Overflow.TOPIC).launch(args);
    }

    private static void connected(Runtimes.Running r, int below) {
        r.await(LinkState.TOPIC, s -> s.runtime().equals("below-" + below) && s.state().equals(LinkState.CONNECTED),
                WAIT);
    }

    private static Heard heard(Runtimes.Running r, int from, int n) {
        return r.await(Heard.TOPIC, h -> h.tell().from() == from && h.tell().n() == n, WAIT);
    }

    private void eachTellsEachOther(Link.Transport transport, int... order) throws Exception {
        List<String> at = addresses(transport, 3);
        Runtimes.Running[] all = new Runtimes.Running[3];
        try {
            for (int i : order) {
                all[i] = launch(new Replica(i, at));
                assertTrue(all[i].started(), "whatever is up already");
            }
            for (int i = 0; i < 3; i++) {
                for (int below = 0; below < i; below++) {
                    connected(all[i], below);
                    // The one that connected speaks first, knowing no more than the number.
                    all[i].publish(Order.TOPIC, new Order(below, 10 * i + below));
                    Heard h = heard(all[below], i, 10 * i + below);
                    assertEquals("above", h.by().end());
                    all[below].publish(Order.TOPIC, new Order(i, 10 * below + i));
                    assertEquals(Peer.at("below", below), heard(all[i], below, 10 * below + i).by(),
                            "the same kind of message back, down the same link");
                }
            }
            for (int i = 0; i < 3; i++) {
                int me = i;
                List<Heard> mine = all[i].heard(Heard.TOPIC);
                assertEquals(2, mine.size(), "one from each other, and nothing of a third's: " + mine);
                assertTrue(mine.stream().allMatch(h -> h.tell().to() == me), mine.toString());
            }
        } finally {
            for (Runtimes.Running r : all) {
                if (r != null) {
                    r.close();
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Link.Transport.class)
    void eachTellsEachOtherAloneOverOneLinkAPair(Link.Transport transport) throws Exception {
        eachTellsEachOther(transport, 0, 1, 2);
    }

    @ParameterizedTest
    @CsvSource({"0,2,1", "1,0,2", "1,2,0", "2,0,1", "2,1,0"})
    void startedInAnyOrder(int a, int b, int c) throws Exception {
        eachTellsEachOther(Link.Transport.LOCAL, a, b, c);
    }

    @Test
    void noAddressesIsNoLinks() throws Exception {
        Replica alone = new Replica(1, addresses(Link.Transport.LOCAL, 2), 256, true);
        try (Runtimes.Running r = launch(alone, "--connect.below.addresses=")) {
            assertTrue(r.started(), "required holds for each link, and there are none");
            assertEquals(List.of(), alone.connectors.get().peers(), "the setting wins, empty as it is");
            assertEquals(0, r.stop());
        }
    }

    @ParameterizedTest
    @EnumSource(value = Link.Transport.class, names = {"LOCAL", "TCP"})
    void oneThatGoesComesBackUnderTheSameNameAndWhatWasSentMeanwhileIsDropped(Link.Transport transport)
            throws Exception {
        List<String> at = addresses(transport, 2);
        try (Runtimes.Running one = launch(new Replica(1, at))) {
            try (Runtimes.Running zero = launch(new Replica(0, at))) {
                connected(one, 0);
                one.publish(Order.TOPIC, new Order(0, 1));
                heard(zero, 1, 1);
            }
            one.await(LinkState.TOPIC, s -> s.state().equals(LinkState.DISCONNECTED), WAIT);
            one.publish(Order.TOPIC, new Order(0, 2));
            one.publish(Order.TOPIC, new Order(0, 3));
            try (Runtimes.Running again = launch(new Replica(0, at))) {
                long until = System.nanoTime() + WAIT.toNanos();
                while (again.heard(LinkState.TOPIC).stream().noneMatch(s -> s.state().equals(LinkState.CONNECTED))
                        || !one.states("below-0").getLast().equals(LinkState.CONNECTED)) {
                    assertTrue(System.nanoTime() < until, "connected again");
                    Thread.sleep(20);
                }
                one.publish(Order.TOPIC, new Order(0, 4));
                heard(again, 1, 4);
                assertEquals(List.of(4), again.heard(Heard.TOPIC).stream().map(h -> h.tell().n()).toList(),
                        "sent while it was away: not delivered");
            }
        }
    }

    @Test
    void oneThatDoesNotReadHoldsUpNoOther() throws Exception {
        List<String> at = addresses(Link.Transport.LOCAL, 3);
        CountDownLatch read = new CountDownLatch(1);
        Replica stuck = new Replica(0, at, 4, false);
        stuck.onTell = () -> {
            try {
                read.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        try (Runtimes.Running zero = launch(stuck); Runtimes.Running one = launch(new Replica(1, at, 4, false));
             Runtimes.Running two = launch(new Replica(2, at, 4, false))) {
            connected(two, 0);
            connected(two, 1);
            // More than the stuck one's mailbox, its socket and its queue hold, a few at a time so the sender keeps up.
            long until = System.nanoTime() + WAIT.toNanos();
            int n = 0;
            while (two.heard(Overflow.TOPIC).isEmpty()) {
                assertTrue(System.nanoTime() < until, "its queue fills");
                two.publish(Order.TOPIC, new Order(0, ++n));
                if (n % 16 == 0) {
                    Thread.sleep(1);
                }
            }
            assertEquals(Peer.at("below", 0), two.heard(Overflow.TOPIC).get(0).peer());
            long asked = System.nanoTime();
            two.publish(Order.TOPIC, new Order(1, 7));
            heard(one, 2, 7);
            Duration took = Duration.ofNanos(System.nanoTime() - asked);
            assertTrue(took.compareTo(Duration.ofSeconds(2)) < 0, "the other is answered in time: " + took);
            read.countDown();
        } finally {
            read.countDown();
        }
    }

    @Test
    void oneRefusedIsTriedAgainUntilItMatches() throws Exception {
        List<String> at = addresses(Link.Transport.LOCAL, 2);
        try (Runtimes.Running one = launch(new Replica(1, at))) {
            try (Runtimes.Running old = Runtimes.of(new Older(at.get(0))).launch()) {
                LinkState refused = one.await(LinkState.TOPIC, s -> s.state().equals(LinkState.REFUSED), WAIT);
                assertEquals("below-0", refused.runtime());
                assertTrue(refused.why().contains(Tell.TOPIC.name()), refused.why());
                assertEquals(0, old.stop());
            }
            try (Runtimes.Running zero = launch(new Replica(0, at))) {
                connected(one, 0);
                one.publish(Order.TOPIC, new Order(0, 1));
                heard(zero, 1, 1);
            }
        }
    }

    @Test
    void aRequiredOneRefusedFailsTheStart() throws Exception {
        List<String> at = addresses(Link.Transport.LOCAL, 2);
        try (Runtimes.Running old = Runtimes.of(new Older(at.get(0))).launch();
             Runtimes.Running one = launch(new Replica(1, at, 256, true))) {
            assertTrue(old.started());
            assertFalse(one.started());
            assertEquals(Headless.START_FAILED, one.status(WAIT));
        }
    }

    @Test
    void oneADaemonClosesIsTriedAgainEachTimeLater() throws Exception {
        List<String> at = addresses(Link.Transport.LOCAL, 2);
        try (Runtimes.Running zero = launch(new Replica(0, at)); Runtimes.Running one = launch(new Replica(1, at))) {
            assertTrue(zero.started());
            long before = System.nanoTime();
            for (int time = 1; time <= 3; time++) {
                int times = time;
                long until = System.nanoTime() + WAIT.toNanos();
                while (one.states("below-0").stream().filter(LinkState.CONNECTED::equals).count() < times) {
                    assertTrue(System.nanoTime() < until, "connected " + times + " times: " + one.states("below-0"));
                    Thread.sleep(10);
                }
                if (time < 3) {
                    one.publish(Order.TOPIC, new Order(0, -1));
                }
            }
            Duration took = Duration.ofNanos(System.nanoTime() - before);
            assertTrue(took.compareTo(Child.BACKOFF.multipliedBy(3)) >= 0, "250 ms, then 500: " + took);
            assertFalse(one.states("below-0").contains(LinkState.CLOSED), "closed is for good, and this is not");
        }
    }

    @Test
    void aSettingOfTheOtherKindIsRefused() throws Exception {
        List<String> at = addresses(Link.Transport.LOCAL, 2);
        try (Runtimes.Running r = launch(new Replica(1, at), "--connect.below.address=" + at.get(0))) {
            assertFalse(r.started(), "one address, for an end declared many");
        }
        try (Runtimes.Running r = launch(new Replica(1, at), "--connect.below.addresses=" + at.get(0) + ","
                + at.get(0))) {
            assertFalse(r.started(), "one address twice");
        }
    }

    /** What a single end refuses still: a topic both ways, which it would send out again as it heard it. */
    @Test
    void aSingleConnectEndCarriesATopicOneWay() {
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Wiring single = new Wiring() {
            @Override
            public RuntimeInfo info() {
                return new RuntimeInfo("single");
            }

            @Override
            public void run(Host host) {
                thrown.set(assertThrows(IllegalArgumentException.class, () -> Link.connect(host, "server")
                        .up(Tell.TOPIC, ManyTest_TellIntrabuf.CODEC).down(Tell.TOPIC, ManyTest_TellIntrabuf.CODEC)
                        .open()));
            }
        };
        try (Runtimes.Running r = Runtimes.of(single).launch()) {
            assertTrue(thrown.get().getMessage().contains("crosses one way"), thrown.get().getMessage());
            assertEquals(0, r.stop());
        }
    }

    /** Accepts at a replica's address, and carries nothing a replica does. */
    private static final class Older extends Wiring {
        final String at;

        Older(String at) {
            this.at = at;
        }

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("older");
        }

        @Override
        public void run(Host host) {
            Link.accept(host, "above").at(at).down(Other.TOPIC, ManyTest_OtherIntrabuf.CODEC).open();
        }
    }
}

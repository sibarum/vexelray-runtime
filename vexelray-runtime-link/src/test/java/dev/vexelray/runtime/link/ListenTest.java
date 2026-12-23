package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Daemons;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.core.Wiring;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An accept end a daemon opens and closes (clean-slate plan Q25), as a server does that takes clients while it leads. */
final class ListenTest {

    private static final Duration WAIT = Duration.ofSeconds(20);

    @TempDir
    Path dir;

    private static int free() throws Exception {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        }
    }

    private String at(Link.Transport over, String name) throws Exception {
        return switch (over) {
            case LOCAL -> "local:listen-" + name + "-" + System.nanoTime();
            case UDS -> "uds:" + dir.resolve(name + ".sock");
            case TCP -> "tcp:127.0.0.1:" + free();
        };
    }

    private static Runtimes.Running serve(Server server) {
        return Runtimes.of(server).hearing(Listening.TOPIC).launch();
    }

    private static void tell(Runtimes.Running server, boolean open) {
        server.publish(Listen.TOPIC, new Listen("clients", open));
    }

    private static Runtimes.Running client(String... at) {
        return Runtimes.of(new Client()).hearing(AcceptTest.Reply.TOPIC).launch(
                "--connect.server.address=" + String.join(",", at), "--connect.server.backoff=100ms");
    }

    private static AcceptTest.Reply ask(Runtimes.Running client, int n) {
        client.publish(AcceptTest.Ask.TOPIC, new AcceptTest.Ask("c", n));
        return client.await(AcceptTest.Reply.TOPIC, r -> r.n() == n, WAIT);
    }

    private static void until(java.util.function.BooleanSupplier so, String what) throws Exception {
        long end = System.nanoTime() + WAIT.toNanos();
        while (!so.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, what);
            Thread.sleep(5);
        }
    }

    @ParameterizedTest
    @EnumSource(Link.Transport.class)
    void aClientFollowsTheOneThatIsOpen(Link.Transport over) throws Exception {
        Server a = new Server("a", at(over, "a"), false);
        Server b = new Server("b", at(over, "b"), false);
        try (Runtimes.Running one = serve(a); Runtimes.Running two = serve(b); Runtimes.Running c = client(a.at, b.at)) {
            assertTrue(one.started() && two.started() && c.started());
            assertEquals(List.of(new Listening("clients", "", "")), one.await(Listening.TOPIC, 1, WAIT));
            Thread.sleep(300);
            assertFalse(c.states("server").contains(LinkState.CONNECTED), "both are closed");
            assertNull(a.acceptor.get().address());

            tell(one, true);
            assertEquals(new AcceptTest.Reply("a", 1, "clients-1"), ask(c, 1));
            tell(one, false);
            until(() -> c.states("server").contains(LinkState.DISCONNECTED), "it hears its link drop");
            tell(two, true);
            assertEquals("b", ask(c, 2).client());
            tell(two, false);
            until(() -> two.states("clients-1").contains(LinkState.CLOSED), "and again");
            until(() -> !c.states("server").getLast().equals(LinkState.CONNECTED), "it hears its link drop");
            tell(one, true);
            assertEquals(new AcceptTest.Reply("a", 3, "clients-2"), ask(c, 3), "numbered on, not from 1 again");
            assertEquals(List.of("", a.at, "", a.at),
                    one.heard(Listening.TOPIC).stream().map(Listening::address).toList());
            assertTrue(one.states("clients-1").contains(LinkState.CLOSED));
        }
    }

    @ParameterizedTest
    @EnumSource(Link.Transport.class)
    void whatWasSentBeforeTheCloseIsDelivered(Link.Transport over) throws Exception {
        Server s = new Server("a", at(over, "a"), true);
        try (Runtimes.Running server = serve(s); Runtimes.Running c = client(s.at)) {
            assertTrue(server.started() && c.started());
            ask(c, 0);
            for (int n = 1; n <= 200; n++) {
                server.publish(Peers.to("clients", AcceptTest.Reply.TOPIC),
                        new Peered<>(null, new AcceptTest.Reply("a", n, "")));
            }
            tell(server, false);
            c.await(AcceptTest.Reply.TOPIC, r -> r.n() == 200, WAIT);
            assertEquals(IntStream.rangeClosed(0, 200).boxed().toList(),
                    c.heard(AcceptTest.Reply.TOPIC).stream().map(AcceptTest.Reply::n).toList());
        }
    }

    /** Its address stops at once, and it opens again when the peer that does not read has had its time. */
    @Test
    void aPeerThatDoesNotReadHoldsTheCloseNoLongerThanItsBound() throws Exception {
        Server s = new Server("a", at(Link.Transport.LOCAL, "a"), true);
        Client stuck = new Client();
        try (Runtimes.Running server = serve(s);
             Runtimes.Running c = Runtimes.of(stuck).launch("--connect.server.address=" + s.at)) {
            assertTrue(server.started() && c.started());
            until(() -> s.acceptor.get().peers().size() == 1, "welcomed");
            stuck.hold = new CountDownLatch(1);
            try {
                for (int i = 0; i < 1200; i++) {        // more than the in-VM transport holds for it
                    server.publish(Peers.to("clients", AcceptTest.Reply.TOPIC),
                            new Peered<>(null, new AcceptTest.Reply("a", i, "")));
                    if (i % 100 == 0) {
                        Thread.sleep(5);
                    }
                }
                long from = System.nanoTime();
                tell(server, false);
                until(() -> s.acceptor.get().address() == null, "it stops listening");
                assertTrue(System.nanoTime() - from < 1_000_000_000L, "at once, whatever its peers do");
                tell(server, true);
                until(() -> s.acceptor.get().address() != null, "it opens again");
                long took = (System.nanoTime() - from) / 1_000_000;
                assertTrue(took >= Acceptor.CLOSE_BOUND.toMillis() - 100 && took < 6000, took + " ms");
            } finally {
                stuck.hold.countDown();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Link.Transport.class)
    void toldFasterThanItCanItEndsAsLastTold(Link.Transport over) throws Exception {
        Server s = new Server("a", at(over, "a"), false);
        try (Runtimes.Running server = serve(s)) {
            assertTrue(server.started());
            for (int i = 0; i < 200; i++) {
                tell(server, i % 2 == 0);
                if (i % 10 == 0) {
                    Thread.sleep(1);
                }
            }
            tell(server, true);
            try (Runtimes.Running c = client(s.at)) {
                assertTrue(c.started());
                assertEquals("a", ask(c, 1).client());
            }
            tell(server, false);
            until(() -> s.acceptor.get().address() == null, "closed");
            Thread.sleep(200);
            assertNull(s.acceptor.get().address());
            assertTrue(server.heard(Listening.TOPIC).stream().allMatch(l -> l.why().isEmpty()),
                    "its own address was never in its way: " + server.heard(Listening.TOPIC));
        }
    }

    @Test
    void aPortTakenIsListenedAtOnceItIsFree() throws Exception {
        Server s = new Server("a", at(Link.Transport.TCP, "a"), false);
        try (Runtimes.Running server = serve(s)) {
            assertTrue(server.started());
            int port = Integer.parseInt(s.at.substring(s.at.lastIndexOf(':') + 1));
            try (ServerSocket other = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
                tell(server, true);
                Listening l = server.await(Listening.TOPIC, x -> !x.why().isEmpty(), WAIT);
                assertEquals("", l.address());
                assertTrue(l.why().contains("in use"), l.why());
                Thread.sleep(600);
                assertEquals(1, server.heard(Listening.TOPIC).stream().filter(x -> !x.why().isEmpty()).count(),
                        "said once, not at each try");
                tell(server, false);
                server.await(Listening.TOPIC, 3, WAIT);
                assertEquals(new Listening("clients", "", ""), server.heard(Listening.TOPIC).getLast());
                tell(server, true);
                server.await(Listening.TOPIC, 4, WAIT);
            }
            server.await(Listening.TOPIC, x -> x.address().equals(s.at), WAIT);
        }
    }

    @ParameterizedTest
    @EnumSource(Link.Transport.class)
    void anAddressTakenAtTheStartFailsItThoughTheEndIsClosed(Link.Transport over) throws Exception {
        String at = at(over, "a");
        try (Runtimes.Running first = serve(new Server("a", at, true));
             Runtimes.Running second = serve(new Server("b", at, false))) {
            assertTrue(first.started());
            assertFalse(second.started());
            try (Runtimes.Running c = client(at)) {
                assertTrue(c.started());
                assertEquals("a", ask(c, 1).client(), "and the one that has it still listens");
            }
        }
    }

    @Test
    void aNameItDoesNotHaveDoesNothing() throws Exception {
        Server s = new Server("a", at(Link.Transport.LOCAL, "a"), true);
        try (Runtimes.Running server = serve(s); Runtimes.Running c = client(s.at)) {
            assertTrue(server.started() && c.started());
            server.publish(Listen.TOPIC, new Listen("client", false));
            assertEquals("a", ask(c, 1).client());
            assertEquals(1, server.heard(Listening.TOPIC).size());
        }
    }

    /** A load balancer's plain check, once closing and once by a reset: no peer, and nothing for a part to hear. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCheckThatConnectsAndLeavesIsNoPeer(boolean reset) throws Exception {
        Server s = new Server("a", at(Link.Transport.TCP, "a"), true);
        try (Runtimes.Running server = serve(s)) {
            assertTrue(server.started());
            int port = Integer.parseInt(s.at.substring(s.at.lastIndexOf(':') + 1));
            for (int i = 0; i < 50; i++) {
                try (Socket check = new Socket()) {
                    if (reset) {
                        check.setSoLinger(true, 0);
                    }
                    check.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 2000);
                }
            }
            try (Runtimes.Running c = client(s.at)) {
                assertTrue(c.started());
                assertEquals("clients-1", ask(c, 1).peer(), "the first peer there was");
            }
            assertTrue(server.heard(LinkState.TOPIC).stream().allMatch(l -> l.runtime().equals("clients-1")));
        }
    }

    /** Asks, over a link it is not held up by. */
    private static final class Client extends Wiring {
        volatile CountDownLatch hold;

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("client");
        }

        @Override
        public Set<String> settingKeys() {
            return Set.of(Link.connectKey("server"), Link.backoffKey("server"));
        }

        @Override
        public void run(Host host) {
            host.bus().subscribe(AcceptTest.Reply.TOPIC, r -> {
                CountDownLatch h = hold;
                if (h != null) {
                    try {
                        h.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            });
            Link.connect(host, "server").to("clients").required(false)
                    .up(AcceptTest.Ask.TOPIC, AcceptTest_AskIntrabuf.CODEC)
                    .down(AcceptTest.Reply.TOPIC, AcceptTest_ReplyIntrabuf.CODEC).open();
        }
    }

    /** Answers with its own name and the peer's. */
    private static final class Server extends Wiring {
        final String name;
        final String at;
        final boolean open;
        final AtomicReference<Acceptor> acceptor = new AtomicReference<>();

        Server(String name, String at, boolean open) {
            this.name = name;
            this.at = at;
            this.open = open;
        }

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo(name);
        }

        @Override
        public void run(Host host) {
            Daemons daemons = host.daemons();
            Daemons.Daemon d = daemons.daemon("answerer");
            PeerSender<AcceptTest.Reply> reply = new PeerSender<>(
                    daemons.sender(d, Peers.to("clients", AcceptTest.Reply.TOPIC)));
            daemons.mailbox(d, "Answerer#ask", Peers.from("clients", AcceptTest.Ask.TOPIC), (asked, superseded) ->
                    reply.send(asked.peer(), new AcceptTest.Reply(name, asked.message().n(), asked.peer().name())),
                    Daemons.CAPACITY);
            acceptor.set(Link.accept(host, "clients").at(at).openAtStart(open).outbox(1300)
                    .up(AcceptTest.Ask.TOPIC, AcceptTest_AskIntrabuf.CODEC)
                    .down(AcceptTest.Reply.TOPIC, AcceptTest_ReplyIntrabuf.CODEC).open());
        }
    }
}

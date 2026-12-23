package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Daemons;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.core.Wiring;
import dev.vexelray.runtime.host.Headless;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import sibarum.atchung.Sender;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Accept and connect ends (clean-slate plan Q23, ruled A), from hand-written wirings: a server accepting clients it did
 * not spawn, each answered alone, over every transport; a client that does not match refused, naming the topic; a
 * peer read slower than it is sent to reported as {@link Overflow}; and a connect end that waits for its server.
 */
final class AcceptTest {

    private static final Duration WAIT = Duration.ofSeconds(10);

    /** An ask answered with more than a socket holds, and then a close. */
    private static final int BIG = 1_000_000;

    /** A client asks: carried up. */
    @IntrabufMessage(name = "test.accept.Ask")
    record Ask(String client, int n) {
        static final Topic<Ask> TOPIC = Topic.edge(Ask.class);
    }

    /** The server answers: carried down, to the asker alone. */
    @IntrabufMessage(name = "test.accept.Reply")
    record Reply(String client, int n, String peer) {
        static final Topic<Reply> TOPIC = Topic.edge(Reply.class);
    }

    /** The server says something to every client. */
    @IntrabufMessage(name = "test.accept.News")
    record News(String text) {
        static final Topic<News> TOPIC = Topic.edge(News.class);
    }

    /** What only a mismatched client carries. */
    @IntrabufMessage(name = "test.accept.Extra")
    record Extra(int n) {
        static final Topic<Extra> TOPIC = Topic.edge(Extra.class);
    }

    /** The server: one daemon answers each ask to the peer that asked, and passes news to all. */
    static final class ServerWiring extends Wiring {
        final Link.Transport transport;
        final int outbox;
        final AtomicReference<Acceptor> acceptor = new AtomicReference<>();

        ServerWiring(Link.Transport transport, int outbox) {
            this.transport = transport;
            this.outbox = outbox;
        }

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("server");
        }

        @Override
        public void run(Host host) {
            Daemons daemons = host.daemons();
            Daemons.Daemon d = daemons.daemon("answerer");
            PeerSender<Reply> reply = new PeerSender<>(daemons.sender(d, Peers.to("clients", Reply.TOPIC)));
            PeerSender<News> news = new PeerSender<>(daemons.sender(d, Peers.to("clients", News.TOPIC)));
            daemons.mailbox(d, "Answerer#ask", Peers.from("clients", Ask.TOPIC), (asked, superseded) -> {
                Ask ask = asked.message();
                if (ask.n() < 0) {
                    news.sendAll(new News(ask.client() + " says hello to all"));
                    return;
                }
                if (ask.n() == 0) {
                    reply.send(asked.peer(), new Reply(ask.client(), 0, asked.peer().name()));
                    news.close(asked.peer());
                    reply.send(asked.peer(), new Reply(ask.client(), -1, "sent after the close"));
                    return;
                }
                if (ask.n() == BIG) {
                    for (int i = 0; i < 8; i++) {
                        reply.send(asked.peer(), new Reply("x".repeat(4 << 20), i, asked.peer().name()));
                    }
                    reply.close(asked.peer());
                    return;
                }
                {
                    reply.send(asked.peer(), new Reply(ask.client(), ask.n() * 10, asked.peer().name()));
                }
            }, Daemons.CAPACITY);
            acceptor.set(Link.accept(host, "clients")
                    .over(transport)
                    .at(address(transport))
                    .outbox(outbox)
                    .up(Ask.TOPIC, AcceptTest_AskIntrabuf.CODEC)
                    .down(Reply.TOPIC, AcceptTest_ReplyIntrabuf.CODEC)
                    .down(News.TOPIC, AcceptTest_NewsIntrabuf.CODEC)
                    .open());
        }
    }

    private static String address(Link.Transport transport) {
        String unique = Long.toString(System.nanoTime());
        return switch (transport) {
            case LOCAL -> "local:accept-test-" + unique;
            case UDS -> "uds:" + java.nio.file.Path.of(System.getProperty("java.io.tmpdir"),
                    "vexel-accept-test-" + unique + ".sock");
            case TCP -> "tcp:127.0.0.1:0";
        };
    }

    /** A client: connects to the server, sends what its asker sends, and hears replies and news. */
    static final class ClientWiring extends Wiring {
        final String name;
        final String address;
        final boolean mismatched;
        final boolean required;
        final AtomicReference<Connector> connector = new AtomicReference<>();
        /** Run on the thread that reads the link, for each reply: one that blocks is a peer that stops reading. */
        volatile Runnable onReply = () -> { };

        ClientWiring(String name, String address, boolean mismatched, boolean required) {
            this.name = name;
            this.address = address;
            this.mismatched = mismatched;
            this.required = required;
        }

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo(name);
        }

        @Override
        public void run(Host host) {
            host.bus().subscribe(Reply.TOPIC, r -> onReply.run());
            Link.Connect end = Link.connect(host, "server")
                    .to("clients")
                    .at(address)
                    .required(required)
                    .up(Ask.TOPIC, AcceptTest_AskIntrabuf.CODEC)
                    .down(Reply.TOPIC, AcceptTest_ReplyIntrabuf.CODEC)
                    .down(News.TOPIC, AcceptTest_NewsIntrabuf.CODEC);
            if (mismatched) {
                end.up(Extra.TOPIC, AcceptTest_ExtraIntrabuf.CODEC);
            }
            connector.set(end.open());
        }
    }


    @ParameterizedTest
    @EnumSource(Link.Transport.class)
    void eachClientIsAnsweredAloneAndNewsReachesAll(Link.Transport transport) {
        ServerWiring wiring = new ServerWiring(transport, Outbox.CAPACITY);
        try (Runtimes.Running server = Runtimes.of(wiring).hearing(Overflow.TOPIC, Listening.TOPIC).launch()) {
            assertTrue(server.started());
            String at = wiring.acceptor.get().address();
            assertNotNull(at);
            assertEquals(List.of(new Listening("clients", at, "")), server.await(Listening.TOPIC, 1, WAIT),
                    "its parts hear where it listens");
            assertFalse(at.endsWith(":0"), "the port it bound, not the one it was given: " + at);
            try (Runtimes.Running a = Runtimes.of(new ClientWiring("alpha", at, false, true))
                    .hearing(Reply.TOPIC, News.TOPIC).launch();
                 Runtimes.Running b = Runtimes.of(new ClientWiring("beta", at, false, true))
                         .hearing(Reply.TOPIC, News.TOPIC).launch()) {
                assertTrue(a.started() && b.started(), "both welcomed within their start");
                assertEquals(List.of(LinkState.CONNECTING, LinkState.CONNECTED), a.states("server"));
                assertEquals(2, wiring.acceptor.get().peers().size(), "two peers");

                for (int n = 1; n <= 3; n++) {
                    a.publish(Ask.TOPIC, new Ask("alpha", n));
                    b.publish(Ask.TOPIC, new Ask("beta", n + 100));
                }
                List<Reply> toA = a.await(Reply.TOPIC, 3, WAIT);
                List<Reply> toB = b.await(Reply.TOPIC, 3, WAIT);
                assertEquals(List.of(10, 20, 30), toA.stream().map(Reply::n).toList(), "alpha's, in order");
                assertEquals(List.of(1010, 1020, 1030), toB.stream().map(Reply::n).toList(), "beta's, in order");
                assertTrue(toA.stream().allMatch(r -> r.client().equals("alpha")), "alpha hears only its own");
                assertTrue(toB.stream().allMatch(r -> r.client().equals("beta")), "beta hears only its own");
                assertFalse(toA.get(0).peer().equals(toB.get(0).peer()), "two peers, two names");

                Set<String> peers = new HashSet<>();
                for (LinkState s : server.heard(LinkState.TOPIC)) {
                    if (s.state().equals(LinkState.CONNECTED)) {
                        peers.add(s.runtime());
                    }
                }
                assertEquals(Set.of(toA.get(0).peer(), toB.get(0).peer()), peers, "each peer connected, by name");

                a.publish(Ask.TOPIC, new Ask("alpha", -1));
                assertEquals("alpha says hello to all", a.await(News.TOPIC, 1, WAIT).get(0).text());
                assertEquals("alpha says hello to all", b.await(News.TOPIC, 1, WAIT).get(0).text());

                assertEquals(0, b.stop());
                server.await(LinkState.TOPIC, s -> s.runtime().equals(toB.get(0).peer())
                        && s.state().equals(LinkState.LOST), WAIT);
                assertEquals(1, wiring.acceptor.get().peers().size(), "beta's peer is gone");
                a.publish(Ask.TOPIC, new Ask("alpha", 4));
                assertEquals(40, a.await(Reply.TOPIC, 4, WAIT).get(3).n(), "alpha goes on");
            }
            assertEquals(0, server.stop());
        }
    }

    @ParameterizedTest
    @EnumSource(Link.Transport.class)
    void aPeerIsClosedAfterItsLastReplyAndTheOthersStay(Link.Transport transport) {
        ServerWiring wiring = new ServerWiring(transport, Outbox.CAPACITY);
        try (Runtimes.Running server = Runtimes.of(wiring).launch()) {
            String at = wiring.acceptor.get().address();
            try (Runtimes.Running a = Runtimes.of(new ClientWiring("alpha", at, false, true))
                    .hearing(Reply.TOPIC).launch();
                 Runtimes.Running b = Runtimes.of(new ClientWiring("beta", at, false, true))
                         .hearing(Reply.TOPIC).launch()) {
                b.publish(Ask.TOPIC, new Ask("beta", 1));
                String beta = b.await(Reply.TOPIC, 1, WAIT).get(0).peer();

                a.publish(Ask.TOPIC, new Ask("alpha", 0));
                Reply last = a.await(Reply.TOPIC, 1, WAIT).get(0);
                assertEquals(0, last.n(), "what was sent before the close arrives");
                server.await(LinkState.TOPIC, s -> s.runtime().equals(last.peer())
                        && s.state().equals(LinkState.CLOSED), WAIT);
                a.await(LinkState.TOPIC, s -> s.state().equals(LinkState.DISCONNECTED), WAIT);

                b.publish(Ask.TOPIC, new Ask("beta", 2));
                assertEquals(beta, b.await(Reply.TOPIC, 2, WAIT).get(1).peer(), "beta's link is the same one");
                assertEquals(List.of(LinkState.CONNECTING, LinkState.CONNECTED), b.states("server"));

                a.publish(Ask.TOPIC, new Ask("alpha", 3));
                Reply again = a.await(Reply.TOPIC, 2, WAIT).get(1);
                assertEquals(30, again.n(), "alpha connects again, and never hears what was sent after the close");
                assertFalse(again.peer().equals(last.peer()), "as a new peer");
                assertEquals(List.of(LinkState.CONNECTED, LinkState.CLOSED), server.states(last.peer()),
                        "closed, once, and not lost");
            }
            assertEquals(0, server.stop());
        }
    }

    @ParameterizedTest
    @EnumSource(value = Link.Transport.class, names = {"UDS", "TCP"})
    void aPeerThatDoesNotReadIsClosedWithinTheBound(Link.Transport transport) {
        ServerWiring wiring = new ServerWiring(transport, Outbox.CAPACITY);
        java.util.concurrent.CountDownLatch read = new java.util.concurrent.CountDownLatch(1);
        try (Runtimes.Running server = Runtimes.of(wiring).launch()) {
            ClientWiring client = new ClientWiring("alpha", wiring.acceptor.get().address(), false, true);
            client.onReply = () -> {
                try {
                    read.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            };
            try (Runtimes.Running a = Runtimes.of(client).launch()) {
                long asked = System.nanoTime();
                a.publish(Ask.TOPIC, new Ask("alpha", BIG));
                server.await(LinkState.TOPIC, s -> s.state().equals(LinkState.CLOSED), WAIT);
                Duration took = Duration.ofNanos(System.nanoTime() - asked);
                assertTrue(took.compareTo(Acceptor.CLOSE_BOUND) >= 0, "it was given the bound to read: " + took);
                read.countDown();
            } finally {
                read.countDown();
            }
            assertEquals(0, server.stop());
        }
    }

    @Test
    void aClientThatDoesNotMatchIsRefusedNamingTheTopicAndDoesNotStart() {
        ServerWiring wiring = new ServerWiring(Link.Transport.LOCAL, Outbox.CAPACITY);
        try (Runtimes.Running server = Runtimes.of(wiring).launch()) {
            ClientWiring client = new ClientWiring("odd", wiring.acceptor.get().address(), true, true);
            try (Runtimes.Running odd = Runtimes.of(client).launch()) {
                assertFalse(odd.started(), "a required end refused fails its runtime's start");
                assertEquals(Headless.START_FAILED, odd.status(WAIT));
                assertEquals(LinkState.REFUSED, client.connector.get().state());
            }
            LinkState refused = server.await(LinkState.TOPIC, s -> s.state().equals(LinkState.REFUSED), WAIT);
            assertTrue(refused.why().contains(Extra.TOPIC.name()), "names the topic: " + refused.why());
            assertTrue(wiring.acceptor.get().peers().isEmpty(), "nothing welcomed");
            assertEquals(0, server.stop());
        }
    }

    @Test
    void aPeerSentFasterThanItReadsIsReportedNotWaitedFor() {
        ServerWiring wiring = new ServerWiring(Link.Transport.LOCAL, 0);
        try (Runtimes.Running server = Runtimes.of(wiring).hearing(Overflow.TOPIC).launch();
             Runtimes.Running a = Runtimes.of(new ClientWiring("alpha", wiring.acceptor.get().address(), false, true))
                     .launch()) {
            a.publish(Ask.TOPIC, new Ask("alpha", 1));
            Overflow o = server.await(Overflow.TOPIC, 1, WAIT).get(0);
            assertEquals(Reply.TOPIC.name(), o.topic());
            assertEquals(Overflow.FULL, o.why());
            assertEquals("alpha", o.peer().runtime());
            assertEquals(1, o.refused());
        }
    }

    @Test
    void aConnectEndNotRequiredWaitsForItsServerAndHoldsWhatItSends() {
        String at = "local:accept-test-late-" + System.nanoTime();
        ClientWiring client = new ClientWiring("early", at, false, false);
        try (Runtimes.Running early = Runtimes.of(client).hearing(Reply.TOPIC).launch()) {
            assertTrue(early.started(), "not required: it starts without its server");
            early.publish(Ask.TOPIC, new Ask("early", 7));
            LateServer late = new LateServer(at);
            try (Runtimes.Running server = Runtimes.of(late).launch()) {
                assertEquals(70, early.await(Reply.TOPIC, 1, Duration.ofSeconds(20)).get(0).n(),
                        "held while not connected, sent once welcomed");
                assertEquals(0, server.stop());
            }
            early.await(LinkState.TOPIC, s -> s.state().equals(LinkState.DISCONNECTED), WAIT);
        }
    }

    /** A server at a fixed address, started after its client. */
    static final class LateServer extends Wiring {
        final String at;

        LateServer(String at) {
            this.at = at;
        }

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("server");
        }

        @Override
        public void run(Host host) {
            Daemons daemons = host.daemons();
            Daemons.Daemon d = daemons.daemon("answerer");
            Sender<Peered<Reply>> raw = daemons.sender(d, Peers.to("clients", Reply.TOPIC));
            PeerSender<Reply> reply = new PeerSender<>(raw);
            daemons.mailbox(d, "Answerer#ask", Peers.from("clients", Ask.TOPIC), (asked, superseded) ->
                    reply.send(asked.peer(), new Reply(asked.message().client(), asked.message().n() * 10,
                            asked.peer().name())), Daemons.CAPACITY);
            Link.accept(host, "clients").at(at)
                    .up(Ask.TOPIC, AcceptTest_AskIntrabuf.CODEC)
                    .down(Reply.TOPIC, AcceptTest_ReplyIntrabuf.CODEC)
                    .down(News.TOPIC, AcceptTest_NewsIntrabuf.CODEC)
                    .open();
        }
    }
}

package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Daemons;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.core.Wiring;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Sender;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A link over TCP whose other end vanishes without closing it ({@link Link#SILENCE}): each end notices by itself, and
 * the connect end finds its way back. A link that is only idle is kept. Between the two is a relay, which can go silent
 * with every socket still open, as a machine or a router that dies does.
 */
final class LivenessTest {

    private static final Duration WAIT = Duration.ofSeconds(10);
    private static final Duration BEAT = Duration.ofMillis(200);
    private static final Duration SILENCE = Duration.ofMillis(1000);

    @Test
    void aLinkGoneSilentIsDroppedByBothEndsAndMadeAgain() throws Exception {
        Server wiring = new Server();
        try (Runtimes.Running server = Runtimes.of(wiring).launch();
             Relay relay = new Relay(port(wiring.acceptor.get().address()));
             Runtimes.Running client = Runtimes.of(new Client(relay.port()))
                     .hearing(AcceptTest.Reply.TOPIC).launch()) {
            client.publish(AcceptTest.Ask.TOPIC, new AcceptTest.Ask("alpha", 1));
            AcceptTest.Reply first = client.await(AcceptTest.Reply.TOPIC, 1, WAIT).get(0);

            relay.goSilent();
            server.await(LinkState.TOPIC, s -> s.runtime().equals(first.peer()) && s.state().equals(LinkState.LOST),
                    WAIT);
            client.await(LinkState.TOPIC, s -> s.state().equals(LinkState.DISCONNECTED), WAIT);

            client.publish(AcceptTest.Ask.TOPIC, new AcceptTest.Ask("alpha", 2));
            AcceptTest.Reply again = client.await(AcceptTest.Reply.TOPIC, 2, WAIT).get(1);
            assertEquals(20, again.n(), "connected again, and carrying");
            assertFalse(again.peer().equals(first.peer()), "as a new peer");
        }
    }

    @Test
    void anIdleLinkIsKept() throws Exception {
        Server wiring = new Server();
        try (Runtimes.Running server = Runtimes.of(wiring).launch();
             Runtimes.Running client = Runtimes.of(new Client(port(wiring.acceptor.get().address())))
                     .hearing(AcceptTest.Reply.TOPIC).launch()) {
            assertTrue(client.started());
            Thread.sleep(SILENCE.multipliedBy(3).toMillis());
            client.publish(AcceptTest.Ask.TOPIC, new AcceptTest.Ask("alpha", 1));
            assertEquals(10, client.await(AcceptTest.Reply.TOPIC, 1, WAIT).get(0).n());
            assertEquals(List.of(LinkState.CONNECTING, LinkState.CONNECTED), client.states("server"),
                    "the same link throughout");
            assertEquals(1, wiring.acceptor.get().peers().size());
        }
    }

    private static int port(String address) {
        return Integer.parseInt(address.substring(address.lastIndexOf(':') + 1));
    }

    /** Answers each ask, over TCP. */
    private static final class Server extends Wiring {
        final AtomicReference<Acceptor> acceptor = new AtomicReference<>();

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("server");
        }

        @Override
        public void run(Host host) {
            Daemons daemons = host.daemons();
            Daemons.Daemon d = daemons.daemon("answerer");
            Sender<Peered<AcceptTest.Reply>> raw = daemons.sender(d, Peers.to("clients", AcceptTest.Reply.TOPIC));
            PeerSender<AcceptTest.Reply> reply = new PeerSender<>(raw);
            daemons.mailbox(d, "Answerer#ask", Peers.from("clients", AcceptTest.Ask.TOPIC), (asked, superseded) ->
                    reply.send(asked.peer(), new AcceptTest.Reply(asked.message().client(), asked.message().n() * 10,
                            asked.peer().name())), Daemons.CAPACITY);
            acceptor.set(Link.accept(host, "clients").at("tcp:127.0.0.1:0").alive(BEAT, SILENCE)
                    .up(AcceptTest.Ask.TOPIC, AcceptTest_AskIntrabuf.CODEC)
                    .down(AcceptTest.Reply.TOPIC, AcceptTest_ReplyIntrabuf.CODEC)
                    .open());
        }
    }

    /** Asks, over TCP, at a port of this machine. */
    private static final class Client extends Wiring {
        final int port;

        Client(int port) {
            this.port = port;
        }

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("alpha");
        }

        @Override
        public void run(Host host) {
            Link.connect(host, "server").to("clients").at("tcp:127.0.0.1:" + port).alive(BEAT, SILENCE)
                    .up(AcceptTest.Ask.TOPIC, AcceptTest_AskIntrabuf.CODEC)
                    .down(AcceptTest.Reply.TOPIC, AcceptTest_ReplyIntrabuf.CODEC)
                    .open();
        }
    }

    /** Passes bytes both ways, until told to go silent: what is connected then passes no more, and is not closed. */
    private static final class Relay implements AutoCloseable {
        private final ServerSocket listening = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        private final int to;
        private final List<Pair> pairs = new CopyOnWriteArrayList<>();

        Relay(int to) throws IOException {
            this.to = to;
            Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        Pair p = new Pair(listening.accept(), new Socket(InetAddress.getLoopbackAddress(), to));
                        pairs.add(p);
                        Thread.ofVirtual().start(() -> p.pass(p.near, p.far));
                        Thread.ofVirtual().start(() -> p.pass(p.far, p.near));
                    }
                } catch (IOException e) {
                    // closed
                }
            });
        }

        int port() {
            return listening.getLocalPort();
        }

        void goSilent() {
            pairs.forEach(p -> p.silent = true);
        }

        @Override
        public void close() throws IOException {
            listening.close();
            for (Pair p : pairs) {
                p.near.close();
                p.far.close();
            }
        }

        private static final class Pair {
            final Socket near;
            final Socket far;
            volatile boolean silent;

            Pair(Socket near, Socket far) {
                this.near = near;
                this.far = far;
            }

            void pass(Socket from, Socket to) {
                try {
                    InputStream in = from.getInputStream();
                    OutputStream out = to.getOutputStream();
                    byte[] some = new byte[8192];
                    for (int n = in.read(some); n >= 0; n = in.read(some)) {
                        if (!silent) {
                            out.write(some, 0, n);
                        }
                    }
                } catch (IOException e) {
                    // closed
                }
                if (!silent) {      // a silent relay does not pass on a close either
                    try {
                        to.close();
                    } catch (IOException e) {
                        // closed already
                    }
                }
            }
        }
    }
}

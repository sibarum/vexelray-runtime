package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Daemons;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.core.Wiring;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A connect end with several addresses (the knowledge engine's slice 7, G2), as a client has of a cluster of which one
 * server accepts: it finds that one, finds the next when it goes, and is not held up by one that does not answer.
 */
final class AddressesTest {

    private static final Duration WAIT = Duration.ofSeconds(20);

    /** Kept for documentation (RFC 5737): nobody answers. */
    private static final String NOBODY = "tcp:192.0.2.1:9";

    private static String free() throws Exception {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return "tcp:127.0.0.1:" + s.getLocalPort();
        }
    }

    private static String local(String name) {
        return "local:addresses-" + name + "-" + System.nanoTime();
    }

    private static Runtimes.Running client(Client client, String... args) {
        return Runtimes.of(client).hearing(AcceptTest.Reply.TOPIC).launch(args);
    }

    private static String answeredBy(Runtimes.Running client, int n) {
        client.publish(AcceptTest.Ask.TOPIC, new AcceptTest.Ask("c", n));
        return client.await(AcceptTest.Reply.TOPIC, r -> r.n() == n, WAIT).client();
    }

    @Test
    void theOneThatAcceptsIsFoundAndThenTheNextWhenItGoes() throws Exception {
        List<String> at = List.of(free(), free(), free());
        Client wiring = new Client(true);
        try (Runtimes.Running two = Runtimes.of(new Server("two", at.get(1))).launch();
             Runtimes.Running client = client(wiring, "--connect.server.address=" + String.join(",", at),
                     "--connect.server.backoff=200ms")) {
            assertTrue(client.started() && two.started());
            assertEquals("two", answeredBy(client, 1));
            assertEquals(at.get(1), wiring.connector.get().address());

            two.stop();
            client.await(LinkState.TOPIC, s -> s.state().equals(LinkState.DISCONNECTED), WAIT);
            client.publish(AcceptTest.Ask.TOPIC, new AcceptTest.Ask("c", 2));       // held, for whichever is next
            try (Runtimes.Running zero = Runtimes.of(new Server("zero", at.get(0))).launch()) {
                long from = System.nanoTime();
                assertEquals("zero", client.await(AcceptTest.Reply.TOPIC, r -> r.n() == 2, WAIT).client());
                Duration took = Duration.ofNanos(System.nanoTime() - from);
                assertTrue(took.compareTo(Duration.ofSeconds(4)) < 0, "found soon after it accepts: " + took);
                assertEquals(0, client.stop());
            }
        }
    }

    @Test
    void oneThatDoesNotAnswerTheDialIsPassedAtItsBound() throws Exception {
        String good = free();
        try (Runtimes.Running server = Runtimes.of(new Server("good", good)).launch()) {
            assertTrue(server.started());
            long from = System.nanoTime();
            try (Runtimes.Running client = client(new Client(true), "--connect.server.address=" + NOBODY + "," + good)) {
                assertTrue(client.started());
                assertEquals("good", answeredBy(client, 1));
                Duration took = Duration.ofNanos(System.nanoTime() - from);
                assertTrue(took.compareTo(Link.DIAL_BOUND.plusSeconds(3)) < 0, "not the system's 20 s: " + took);
            }
        }
    }

    @Test
    void oneThatConnectsAndSaysNothingIsPassedAtItsBound() throws Exception {
        String good = local("good");
        try (ServerSocket mute = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
             Runtimes.Running server = Runtimes.of(new Server("good", good)).launch()) {
            assertTrue(server.started());
            long from = System.nanoTime();
            try (Runtimes.Running client = client(new Client(true),
                    "--connect.server.address=tcp:127.0.0.1:" + mute.getLocalPort() + "," + good)) {
                assertTrue(client.started());
                assertEquals("good", answeredBy(client, 1));
                Duration took = Duration.ofNanos(System.nanoTime() - from);
                assertTrue(took.compareTo(Link.ANSWER_BOUND.plusSeconds(3)) < 0, "not the start's 30 s: " + took);
            }
        }
    }

    @Test
    void oneThatRefusesIsPassedAndIsNotTheEnd() {
        String odd = local("odd");
        String good = local("good");
        try (Runtimes.Running other = Runtimes.of(new Odd(odd)).launch();
             Runtimes.Running server = Runtimes.of(new Server("good", good)).launch();
             Runtimes.Running client = client(new Client(true, odd, good))) {
            assertTrue(other.started() && server.started() && client.started());
            assertEquals("good", answeredBy(client, 1));
            assertFalse(client.states("server").contains(LinkState.REFUSED), "which is for good: "
                    + client.states("server"));
        }
    }

    @Test
    void refusedByEveryOneIsForGood() {
        String a = local("a");
        String b = local("b");
        try (Runtimes.Running one = Runtimes.of(new Odd(a)).launch();
             Runtimes.Running two = Runtimes.of(new Odd(b)).launch();
             Runtimes.Running client = client(new Client(false, a, b))) {
            assertTrue(one.started() && two.started() && client.started());
            client.await(LinkState.TOPIC, s -> s.state().equals(LinkState.REFUSED), WAIT);
            assertEquals(List.of(LinkState.CONNECTING, LinkState.CONNECTING, LinkState.REFUSED),
                    client.states("server"));
        }
    }

    /** With nobody there, how often it tries is what the setting says. */
    @Test
    void theLongestWaitIsASetting() throws Exception {
        try (Runtimes.Running client = client(new Client(false), "--connect.server.address=" + local("nobody"),
                "--connect.server.backoff=20ms")) {
            assertTrue(client.started());
            Thread.sleep(1000);
            int tries = client.states("server").size();
            assertTrue(tries >= 10, "250 ms doubling would be 3, and this is " + tries);
        }
        for (String wrong : List.of("soon", "0")) {
            try (Runtimes.Running client = client(new Client(false), "--connect.server.backoff=" + wrong)) {
                assertFalse(client.started(), wrong);
            }
        }
    }

    @Test
    void noAddressIsRefused() {
        try (Runtimes.Running client = client(new Client(false), "--connect.server.address=")) {
            assertFalse(client.started());
        }
    }

    /** Asks whoever it finds. */
    private static final class Client extends Wiring {
        final boolean required;
        final String[] at;
        final AtomicReference<Connector> connector = new AtomicReference<>();

        Client(boolean required, String... at) {
            this.required = required;
            this.at = at;
        }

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
            Link.Connect end = Link.connect(host, "server").to("clients").required(required)
                    .up(AcceptTest.Ask.TOPIC, AcceptTest_AskIntrabuf.CODEC)
                    .down(AcceptTest.Reply.TOPIC, AcceptTest_ReplyIntrabuf.CODEC);
            if (at.length > 0) {
                end.at(at[0], java.util.Arrays.copyOfRange(at, 1, at.length));
            }
            connector.set(end.open());
        }
    }

    /** Answers with its own name. */
    private static final class Server extends Wiring {
        final String name;
        final String at;

        Server(String name, String at) {
            this.name = name;
            this.at = at;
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
            Link.accept(host, "clients").at(at).up(AcceptTest.Ask.TOPIC, AcceptTest_AskIntrabuf.CODEC)
                    .down(AcceptTest.Reply.TOPIC, AcceptTest_ReplyIntrabuf.CODEC).open();
        }
    }

    /** Accepts, and carries nothing a client does. */
    private static final class Odd extends Wiring {
        final String at;

        Odd(String at) {
            this.at = at;
        }

        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("odd");
        }

        @Override
        public void run(Host host) {
            Link.accept(host, "clients").at(at).down(AcceptTest.News.TOPIC, AcceptTest_NewsIntrabuf.CODEC).open();
        }
    }
}

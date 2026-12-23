package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Wiring;
import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code @Accept} and {@code @Connect} end to end (clean-slate plan Q23, ruled A): a server and a client compiled apart,
 * each with the processors, each end checked against its own runtime; then one server and two clients run, each client
 * answered alone through a daemon that hears with the {@code Peer} and replies with a {@code PeerSender}.
 */
final class PeersTest {

    static final String ASK = """
            package app.wire;
            import sibarum.atchung.*;
            import sibarum.intrabuf.annotation.IntrabufMessage;
            @IntrabufMessage(name = "peers.Ask")
            public record Ask(@dev.vexelray.runtime.api.IdempotencyKey String id, String client, int n) {
                public static final Topic<Ask> TOPIC = Topic.edge(Ask.class);
            }
            """;

    static final String REPLY = """
            package app.wire;
            import sibarum.atchung.*;
            import sibarum.intrabuf.annotation.IntrabufMessage;
            @IntrabufMessage(name = "peers.Reply")
            public record Reply(@dev.vexelray.runtime.api.IdempotencyKey String id, String client, int n, String peer) {
                public static final Topic<Reply> TOPIC = Topic.edge(Reply.class);
            }
            """;

    static final String SESSIONS = """
            package app.server;
            import app.wire.*;
            import dev.vexelray.runtime.api.*;
            import dev.vexelray.runtime.link.Peer;
            import dev.vexelray.runtime.link.PeerSender;
            @Daemon
            public final class Sessions {
                private final PeerSender<Reply> replies;
                public Sessions(PeerSender<Reply> replies) {
                    this.replies = replies;
                }
                @Subscribe
                public void ask(Ask ask, Peer from) {
                    replies.send(from, new Reply(ask.id(), ask.client(), ask.n() * 10, from.name()));
                }
            }
            """;

    static final String SERVER = """
            package app.server;
            import dev.vexelray.runtime.api.*;
            @VexelRuntime(name = "server")
            @Accept(name = "clients")
            public final class Server {
            }
            """;

    static final String ASKER = """
            package app.client;
            import app.wire.*;
            import dev.vexelray.runtime.api.*;
            import sibarum.atchung.*;
            @Daemon
            public final class Asker {
                private final Sender<Ask> asks;
                private final String me;
                public Asker(Sender<Ask> asks, @Setting(value = "client.me", def = "anon") String me) {
                    this.asks = asks;
                    this.me = me;
                }
                @Started
                public void ask() {
                    for (int n = 1; n <= 3; n++) {
                        asks.send(new Ask(me + n, me, n));
                    }
                }
                @Subscribe
                public void reply(Reply reply) {
                    dev.vexelray.runtime.link.Heard.say(me + " heard " + reply.client() + " " + reply.n() + " from "
                            + reply.peer());
                }
            }
            """;

    static final String CLIENT = """
            package app.client;
            import app.wire.*;
            import dev.vexelray.runtime.api.*;
            @VexelRuntime(name = "client")
            @Connect(name = "server", to = "clients", up = Ask.class, down = Reply.class)
            public final class Client {
            }
            """;

    @TempDir
    Path dir;

    @BeforeEach
    void clear() {
        Heard.LINES.clear();
    }

    private Compiled server(String... sources) {
        return Compilation.of(sources).in(dir.resolve("server")).run();
    }

    private Compiled client(Compiled server, String... sources) {
        return Compilation.of(sources).in(dir.resolve("client")).classpath(server.classes()).run();
    }

    @Test
    void eachEndIsWrittenFromWhatItsRuntimeSays() {
        Compiled server = server(ASK, REPLY, SESSIONS, SERVER);
        assertTrue(server.ok(), server.toString());
        String wiring = server.generated("app/server/ServerWiring.java");
        assertTrue(wiring.contains("""
                        dev.vexelray.runtime.link.Link.accept(host, "clients")
                                .over(dev.vexelray.runtime.link.Link.Transport.LOCAL)
                                .outbox(256)
                                .up(app.wire.Ask.TOPIC, app.wire.AskIntrabuf.CODEC)
                                .down(app.wire.Reply.TOPIC, app.wire.ReplyIntrabuf.CODEC)
                                .open();
                """), wiring);
        assertTrue(wiring.contains("dev.vexelray.runtime.link.Peers.from(\"clients\", app.wire.Ask.TOPIC)"), wiring);
        assertTrue(wiring.contains("sessions.ask(message.message(), message.peer())"), wiring);
        assertTrue(wiring.contains("new dev.vexelray.runtime.link.PeerSender<>(java.util.List.of(host.daemons()"
                + ".sender(sessionsDaemon, dev.vexelray.runtime.link.Peers.to(\"clients\", app.wire.Reply.TOPIC))))"),
                wiring);
        assertTrue(wiring.contains("keys.add(dev.vexelray.runtime.link.Link.acceptKey(\"clients\"));"), wiring);

        Compiled client = client(server, ASKER, CLIENT);
        assertTrue(client.ok(), client.toString());
        String cw = client.generated("app/client/ClientWiring.java");
        assertTrue(cw.contains("""
                        dev.vexelray.runtime.link.Link.connect(host, "server")
                                .to("clients")
                                .required(true)
                                .over(dev.vexelray.runtime.link.Link.Transport.LOCAL)
                                .outbox(256)
                                .up(app.wire.Ask.TOPIC, app.wire.AskIntrabuf.CODEC)
                                .down(app.wire.Reply.TOPIC, app.wire.ReplyIntrabuf.CODEC)
                                .open();
                """), cw);
    }

    @Test
    void oneServerAnswersEachOfTwoClientsAlone() throws Exception {
        Compiled server = server(ASK, REPLY, SESSIONS, SERVER);
        assertTrue(server.ok(), server.toString());
        Compiled client = client(server, ASKER, CLIENT);
        assertTrue(client.ok(), client.toString());
        String at = "local:peers-test-" + System.nanoTime();
        try (URLClassLoader loader = new URLClassLoader(new URL[]{server.classes().toUri().toURL(),
                client.classes().toUri().toURL()}, PeersTest.class.getClassLoader());
             Runtimes.Running s = Runtimes.of(wiring(loader, "app.server.ServerWiring"))
                     .launch("--accept.clients.address=" + at);
             Runtimes.Running a = Runtimes.of(wiring(loader, "app.client.ClientWiring"))
                     .launch("--connect.server.address=" + at, "--client.me=alpha");
             Runtimes.Running b = Runtimes.of(wiring(loader, "app.client.ClientWiring"))
                     .launch("--connect.server.address=" + at, "--client.me=beta")) {
            assertTrue(s.started() && a.started() && b.started());
            List<String> heard = new ArrayList<>();
            long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (heard.size() < 6 && System.nanoTime() < until) {
                String line = Heard.LINES.poll(100, TimeUnit.MILLISECONDS);
                if (line != null) {
                    heard.add(line);
                }
            }
            List<String> alpha = heard.stream().filter(l -> l.startsWith("alpha heard")).toList();
            List<String> beta = heard.stream().filter(l -> l.startsWith("beta heard")).toList();
            assertEquals(3, alpha.size(), heard.toString());
            assertEquals(3, beta.size(), heard.toString());
            assertTrue(alpha.stream().allMatch(l -> l.startsWith("alpha heard alpha")), "alpha hears its own: " + alpha);
            assertTrue(beta.stream().allMatch(l -> l.startsWith("beta heard beta")), "beta hears its own: " + beta);
            assertEquals(List.of(10, 20, 30), alpha.stream().map(l -> Integer.parseInt(l.split(" ")[3])).toList());
            assertEquals(0, a.stop());
            assertEquals(0, b.stop());
            assertEquals(0, s.stop());
        }
    }

    private static Wiring wiring(ClassLoader loader, String name) throws Exception {
        return (Wiring) loader.loadClass(name).getConstructor().newInstance();
    }

    @Test
    void aPeerHandlerNeedsAnAcceptEnd() {
        Compiled server = server(ASK, REPLY, SESSIONS, SERVER.replace("@Accept(name = \"clients\")\n", ""));
        server.errorAt("this runtime has no accept end for a peer to come by", "public void ask(Ask ask, Peer from)");
    }

    /** A library of parts has no entry, so nothing to declare an end on: the runtime that lists them is checked. */
    @Test
    void aLibraryOfPartsMayHearAPeer() {
        Compiled library = server(ASK, REPLY, SESSIONS);
        assertTrue(library.ok(), library.toString());
    }

    @Test
    void aDaemonHearsWhatItsAcceptEndReports() {
        String hears = """
                    @Subscribe
                    public void overflow(dev.vexelray.runtime.link.Overflow o) {
                    }
                    @Subscribe
                    public void listening(dev.vexelray.runtime.link.Listening l) {
                    }
                    @Subscribe
                    public void ask(""";
        Compiled server = server(ASK, REPLY, SESSIONS.replace("    @Subscribe\n    public void ask(", hears), SERVER);
        assertTrue(server.ok(), server.toString());
    }

    @Test
    void onlyADaemonHearsAPeer() {
        Compiled server = server(ASK, REPLY, SESSIONS.replace("@Daemon", "@Component"), SERVER);
        server.errorAt("takes a Peer, which is a daemon's", "public void ask(Ask ask, Peer from)");
    }

    @Test
    void whatAnEndCarriesIsAnIntrabufRecord() {
        Compiled server = server(ASK, REPLY.replace("@IntrabufMessage(name = \"peers.Reply\")\n", ""), SESSIONS,
                SERVER);
        server.errorAt("@Accept clients carries Reply, which is not an intrabuf record", "public final class Server");
    }

    static final String TELL = """
            package app.replica;
            import sibarum.atchung.*;
            import sibarum.intrabuf.annotation.IntrabufMessage;
            @IntrabufMessage(name = "peers.Tell")
            public record Tell(@dev.vexelray.runtime.api.IdempotencyKey String id, String from) {
                public static final Topic<Tell> TOPIC = Topic.edge(Tell.class);
            }
            """;

    /** One handler and one sender, whichever side opened the link; the one that connected speaks first. */
    static final String REPLICATOR = """
            package app.replica;
            import dev.vexelray.runtime.api.*;
            import dev.vexelray.runtime.link.LinkState;
            import dev.vexelray.runtime.link.Peer;
            import dev.vexelray.runtime.link.PeerSender;
            @Daemon
            public final class Replicator {
                private final PeerSender<Tell> tells;
                private final String me;
                public Replicator(PeerSender<Tell> tells, @Setting(value = "replica.me", def = "?") String me) {
                    this.tells = tells;
                    this.me = me;
                }
                @Subscribe
                public void link(LinkState link) {
                    for (int i = 0; i < 2; i++) {
                        Peer below = Peer.at("below", i);
                        if (link.runtime().equals(below.name()) && link.state().equals(LinkState.CONNECTED)) {
                            tells.send(below, new Tell(me + i, me));
                        }
                    }
                }
                @Subscribe
                public void tell(Tell tell, Peer from) {
                    dev.vexelray.runtime.link.Heard.say(me + " heard " + tell.from() + " by " + from.end());
                    if (from.end().equals("above")) {
                        tells.send(from, new Tell(me + tell.from(), me));
                    }
                }
            }
            """;

    static final String REPLICA = """
            package app.replica;
            import dev.vexelray.runtime.api.*;
            @VexelRuntime(name = "replica")
            @Accept(name = "above")
            @Connect(name = "below", to = "above", many = true, required = false, up = Tell.class, down = Tell.class)
            public final class Replica {
            }
            """;

    private Compiled replica(String... sources) {
        return Compilation.of(sources).in(dir.resolve("replica")).run();
    }

    @Test
    void aManyEndIsWrittenAsPeersBesideAnAcceptEnd() {
        Compiled replica = replica(TELL, REPLICATOR, REPLICA);
        assertTrue(replica.ok(), replica.toString());
        String wiring = replica.generated("app/replica/ReplicaWiring.java");
        assertTrue(wiring.contains("""
                        dev.vexelray.runtime.link.Link.connect(host, "below")
                                .to("above")
                                .required(false)
                                .outbox(256)
                                .up(app.replica.Tell.TOPIC, app.replica.TellIntrabuf.CODEC)
                                .down(app.replica.Tell.TOPIC, app.replica.TellIntrabuf.CODEC)
                                .openMany();
                """), wiring);
        for (String end : List.of("above", "below")) {
            assertTrue(wiring.contains("Peers.from(\"" + end + "\", app.replica.Tell.TOPIC)"), wiring);
            assertTrue(wiring.contains("Peers.to(\"" + end + "\", app.replica.Tell.TOPIC)"), wiring);
        }
        assertTrue(wiring.contains("keys.add(dev.vexelray.runtime.link.Link.connectsKey(\"below\"));"), wiring);
        assertTrue(wiring.contains("keys.add(dev.vexelray.runtime.link.Link.backoffKey(\"below\"));"), wiring);
    }

    @Test
    void threeOfOneProgramEachHearEachOther() throws Exception {
        Compiled replica = replica(TELL, REPLICATOR, REPLICA);
        assertTrue(replica.ok(), replica.toString());
        String at = "local:peers-many-" + System.nanoTime() + "-";
        try (URLClassLoader loader = new URLClassLoader(new URL[]{replica.classes().toUri().toURL()},
                PeersTest.class.getClassLoader());
             Runtimes.Running two = Runtimes.of(wiring(loader, "app.replica.ReplicaWiring")).launch("--replica.me=2",
                     "--accept.above.address=" + at + 2, "--connect.below.addresses=" + at + 0 + "," + at + 1);
             Runtimes.Running zero = Runtimes.of(wiring(loader, "app.replica.ReplicaWiring")).launch("--replica.me=0",
                     "--accept.above.address=" + at + 0);
             Runtimes.Running one = Runtimes.of(wiring(loader, "app.replica.ReplicaWiring")).launch("--replica.me=1",
                     "--accept.above.address=" + at + 1, "--connect.below.addresses=" + at + 0)) {
            assertTrue(zero.started() && one.started() && two.started());
            java.util.Set<String> heard = new java.util.TreeSet<>();
            long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (heard.size() < 6 && System.nanoTime() < until) {
                String line = Heard.LINES.poll(100, TimeUnit.MILLISECONDS);
                if (line != null) {
                    heard.add(line);
                }
            }
            assertEquals(java.util.Set.of("0 heard 1 by above", "0 heard 2 by above", "1 heard 2 by above",
                    "1 heard 0 by below", "2 heard 0 by below", "2 heard 1 by below"), heard);
        }
    }

    @Test
    void onlyAnEndOfPeersCarriesATopicBothWays() {
        replica(TELL, REPLICATOR, REPLICA.replace("many = true, ", ""))
                .errorAt("@Connect below carries Tell both ways", "public final class Replica");
    }

    @Test
    void noEndCarriesAStateBothWays() {
        Compiled replica = replica(TELL.replace("Topic.edge(Tell.class)", "Topic.state(Tell.class, Tell::from)"),
                REPLICATOR, REPLICA.replace("@Accept(name = \"above\")\n", ""));
        replica.errorAt("carries Tell, a state, both ways", "public final class Replica");
    }

    /** With no accept end, a {@code Peer} handler hears only what a many end lists. */
    @Test
    void aPeerHandlerMayHearAManyEndAlone() {
        String alone = REPLICA.replace("@Accept(name = \"above\")\n", "");
        assertTrue(replica(TELL, REPLICATOR, alone).ok());
        Compiled unlisted = Compilation.of(TELL, REPLICATOR, alone.replace(", down = Tell.class", ""))
                .in(dir.resolve("unlisted")).run();
        unlisted.errorAt("list it in the down of a @Connect(many = true)", "public void tell(Tell tell, Peer from)");
    }

    static final String GATE = """
            package app.server;
            import dev.vexelray.runtime.api.*;
            import dev.vexelray.runtime.link.Listen;
            import dev.vexelray.runtime.link.Listening;
            import sibarum.atchung.Sender;
            @Daemon
            public final class Gate {
                private final Sender<Listen> listen;
                public Gate(Sender<Listen> listen) {
                    this.listen = listen;
                }
                @Started
                public void leads() {
                    listen.send(new Listen("clients", true));
                }
                @Subscribe
                public void listening(Listening l) {
                    dev.vexelray.runtime.link.Heard.say(l.end() + (l.address().isEmpty() ? " closed" : " open"));
                }
            }
            """;

    private static String closed() {
        return SERVER.replace("name = \"clients\"", "name = \"clients\", open = false");
    }

    @Test
    void aDaemonOpensItsAcceptEnd() throws Exception {
        Compiled server = server(ASK, REPLY, SESSIONS, GATE, closed());
        assertTrue(server.ok(), server.toString());
        String wiring = server.generated("app/server/ServerWiring.java");
        assertTrue(wiring.contains(".openAtStart(false)\n"), wiring);
        assertFalse(Compilation.of(ASK, REPLY, SESSIONS, SERVER).in(dir.resolve("open")).run()
                .generated("app/server/ServerWiring.java").contains("openAtStart"),
                "an end that listens from the start is written as it was");
        try (URLClassLoader loader = new URLClassLoader(new URL[]{server.classes().toUri().toURL()},
                PeersTest.class.getClassLoader());
             Runtimes.Running running = Runtimes.of(wiring(loader, "app.server.ServerWiring"))
                     .launch("--accept.clients.address=local:gate-" + System.nanoTime())) {
            assertTrue(running.started());
            long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            String line = "";
            while (!"clients open".equals(line) && System.nanoTime() < until) {
                line = Heard.LINES.poll(100, TimeUnit.MILLISECONDS);
            }
            assertEquals("clients open", line);
        }
    }

    @Test
    void anEndNobodyCanOpenIsRefused() {
        server(ASK, REPLY, SESSIONS, closed())
                .errorAt("@Accept clients has open = false, and nothing in this runtime can open it",
                        "public final class Server");
    }

    @Test
    void openingAnEndNeedsAnAcceptEnd() {
        Compilation.of(GATE, "package app.server;\nimport dev.vexelray.runtime.api.*;\n"
                        + "@VexelRuntime(name = \"server\")\npublic final class Server {\n}\n").in(dir.resolve("none")).run()
                .errorAt("a Sender<Listen>, which opens and closes an accept end, and this runtime has none",
                        "public Gate(Sender<Listen> listen)");
    }
}

// Moved from vexelray-gui 3091f514:vexelray-gui-automation/src/test/java/dev/vexelray/gui/automation/CheckInTest.java
// Departs: the check-in is the runtime's server's (MQ5), so it is tested here; where the windows face is a Desk.Facing,
// and the verbs that drive are a few input verbs of its own rather than the GUI driver's list.
package dev.vexelray.runtime.automation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The person as a holder of the hand (docs/plans/check-in.md), on the protocol side: a check-in during a {@code settle}
 * is instant, one during a held {@code keydown} waits for the hold limit and lets go of the key, a driving line from the
 * agent waits and answers {@code pending}, the hand comes back marked stale, and {@code hand give} offers it.
 *
 * <p>The tray click itself is not here: an agent cannot click a notification-area icon, and the window turning to the
 * person would put it on the desk. Where presence goes is recorded instead of acted on.
 */
class CheckInTest {

    /** The verbs that drive: input, as the GUI's driver says of its own. */
    private static final Set<String> DRIVING = Set.of("click", "move", "down", "up", "key", "keydown", "keyup", "type",
            "scroll", "drag");

    /** The verbs as far as the hand cares: what is driving, what is held, the version, and a settle that takes time. */
    private static final class Hands implements Commands {
        volatile boolean held;
        volatile long version = 14;
        volatile long settleMs;
        final AtomicInteger letGo = new AtomicInteger();
        final List<String> ran = new CopyOnWriteArrayList<>();

        @Override
        public String command(String line) {
            ran.add(line);
            if (line.startsWith("keydown")) {
                held = true;
            } else if (line.startsWith("keyup")) {
                held = false;
            } else if (line.equals("settle")) {
                sleep(settleMs);
                return "ok v" + version;
            }
            return "ok " + line;
        }

        @Override
        public boolean drives(String line) {
            String[] parts = line.trim().split("\\s+", 2);
            return DRIVING.contains(parts[0]);
        }

        @Override
        public boolean holding() {
            return held;
        }

        @Override
        public long version() {
            return version;
        }

        @Override
        public void letGo() {
            held = false;
            letGo.incrementAndGet();
        }
    }

    private static final class Client implements AutoCloseable {
        final Socket socket;
        final BufferedReader in;
        final PrintWriter out;

        Client(AutomationServer server) throws IOException {
            socket = new Socket(InetAddress.getLoopbackAddress(), server.port());
            socket.setSoTimeout(10_000);
            in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
        }

        String ask(String line) throws IOException {
            out.println(line);
            out.flush();
            StringBuilder reply = new StringBuilder();
            String got;
            while ((got = in.readLine()) != null && !got.equals(".")) {
                reply.append(reply.isEmpty() ? "" : "\n").append(got);
            }
            return reply.toString();
        }

        CompletableFuture<String> later(String line) {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return ask(line);
                } catch (IOException e) {
                    return "io " + e.getMessage();
                }
            });
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    private final List<Desk.Facing> faced = new CopyOnWriteArrayList<>();
    private final List<String> announced = new CopyOnWriteArrayList<>();

    private AutomationServer server(Hands hands, long holdLimitMs, long waitMs) throws IOException {
        AutomationServer s = AutomationServer.start(hands, 0, 4);
        s.personHooks(holdLimitMs, waitMs, faced::add, (title, text) -> announced.add(text));
        return s;
    }

    @Test
    @Timeout(20)
    void aCheckInDuringASettleIsInstantAndTheSettleWaitsThenSaysWhatChanged() throws Exception {
        Hands hands = new Hands();
        try (AutomationServer server = server(hands, 3_000, 600); Client agent = new Client(server)) {
            assertTrue(agent.ask("click 1,1").startsWith("ok"), "the agent holds the hand");
            hands.settleMs = 400;
            CompletableFuture<String> settling = agent.later("settle");
            sleep(100);
            server.checkIn();
            assertEquals(List.of(Desk.Facing.PERSON), faced, "at once: a settle is not driving");
            assertFalse(settling.isDone(), "and the settle is still going");
            String pending = settling.get(5, TimeUnit.SECONDS);
            assertTrue(pending.startsWith("pending the person holds the hand (since +"), pending);
            assertTrue(agent.ask("hand").startsWith("ok the person since +"), "the hand says who has it");
            assertTrue(agent.ask("tree").startsWith("ok"), "reading stays free");

            hands.settleMs = 0;
            CompletableFuture<String> back = agent.later("settle");
            sleep(100);
            hands.version = 52;
            server.checkOut();
            String ok = back.get(5, TimeUnit.SECONDS);
            assertTrue(ok.matches("ok v52 hand back after [0-9.]+s \\(v14 -> v52\\)"), ok);
            assertEquals(List.of(Desk.Facing.PERSON, Desk.Facing.AGENT), faced);
            assertTrue(agent.ask("click 2,2").startsWith("ok"), "the settle read the new picture, so it may act");
        }
    }

    @Test
    @Timeout(20)
    void aCheckInDuringAHeldKeyWaitsForTheHoldLimitAndLetsGoOfIt() throws Exception {
        Hands hands = new Hands();
        try (AutomationServer server = server(hands, 400, 600); Client agent = new Client(server)) {
            assertTrue(agent.ask("keydown SHIFT").startsWith("ok"));
            server.checkIn();
            sleep(150);
            assertTrue(faced.isEmpty(), "Shift is held: not a boundary yet");
            assertTrue(agent.ask("click 3,3").startsWith("ok"), "the holder may still act, to let go");
            long deadline = System.nanoTime() + 3_000_000_000L;
            while (faced.isEmpty() && System.nanoTime() < deadline) {
                sleep(20);
            }
            assertEquals(List.of(Desk.Facing.PERSON), faced, "the hold limit took it");
            assertEquals(1, hands.letGo.get(), "and let go of what was held, as hand release does");
            assertFalse(hands.held, "Shift is not left down in the person's hands");
        }
    }

    @Test
    @Timeout(20)
    void aDrivingLineWaitsForThePersonAndTheHandComesBackStale() throws Exception {
        Hands hands = new Hands();
        try (AutomationServer server = server(hands, 3_000, 2_000); Client agent = new Client(server)) {
            assertTrue(agent.ask("click 1,1").startsWith("ok"));
            server.checkIn();
            CompletableFuture<String> click = agent.later("click 5,5");
            sleep(200);
            assertFalse(click.isDone(), "it waits rather than being refused");
            hands.version = 20;
            server.checkOut();
            String stale = click.get(5, TimeUnit.SECONDS);
            assertEquals("err stale: the person had the hand (v14 -> v20); read before acting (tree, find, get, look, "
                    + "shot or settle)", stale);
            assertFalse(hands.ran.contains("click 5,5"), "nothing of the stale click ran");
            assertTrue(agent.ask("click 5,5").startsWith("ok"), "refused once: the refusal was the reading");
        }
    }

    @Test
    @Timeout(20)
    void handGiveOffersWithoutTakingTheForegroundAndHandTakeWithdrawsIt() throws Exception {
        Hands hands = new Hands();
        try (AutomationServer server = server(hands, 3_000, 300); Client agent = new Client(server)) {
            assertEquals("ok offered to the person", agent.ask("hand give Please sign in, then hand it back."));
            assertEquals(List.of("Please sign in, then hand it back."), announced, "said from the icon");
            assertTrue(faced.isEmpty(), "nothing turned: the window stays cloaked until the person accepts");
            assertEquals("Check-in: Please sign in, then hand it back.", AutomationServer.trayLabel());
            String waiting = agent.ask("settle");
            assertTrue(waiting.startsWith("pending the person has not taken the hand yet (offered +"), waiting);
            assertTrue(agent.ask("hand take").startsWith("ok withdrew the offer; connection"));
            assertEquals("Check-in", AutomationServer.trayLabel());

            agent.ask("hand give Over to you");
            server.checkIn();                                  // the person accepts
            assertEquals(List.of(Desk.Facing.PERSON), faced);
            assertEquals("Check-out", AutomationServer.trayLabel());
            server.checkOut();
            assertTrue(agent.ask("hand").contains("(this one)"), "the hand went back to whoever offered it");
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

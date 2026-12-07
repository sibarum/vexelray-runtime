package dev.vexelray.runtime.automation;

import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;
import sibarum.atchung.Topic;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code hear}, {@code heard}, {@code await heard} and {@code unhear}: only a topic the graph declares can be named, a
 * recorder holds {@link Hearing#CAPACITY} and says what it dropped, a key narrows an addressed topic, a wait answers
 * with the message it waited for, and every subscription goes when hearing stops.
 */
class HearingTest {

    record Saved(String path) {
    }

    record Status(String window, String text) {
    }

    /** Two topics whose simple names collide, so a short name can pick out more than one. */
    record Opened(String path) {
    }

    static final class Other {
        record Opened(String path) {
        }
    }

    record Hidden(int n) {
    }

    static final Topic<Saved> SAVED = Topic.edge(Saved.class);
    static final Topic<Status> STATUS = Topic.edge(Status.class, Status::window);
    static final Topic<Opened> OPENED = Topic.edge(Opened.class);
    static final Topic<Other.Opened> OTHER_OPENED = Topic.edge(Other.Opened.class);

    static final String GRAPH = String.join("\n",
            "# vexelray bus graph 2",
            "part component dev.example.Worker lane=worker",
            "hears dev.example.Worker#onSaved topic=" + SAVED.name() + " by=mailbox capacity=64",
            "topic " + SAVED.name() + " kind=edge",
            "topic " + STATUS.name() + " kind=edge keyed",
            "topic " + OPENED.name() + " kind=edge",
            "topic " + OTHER_OPENED.name() + " kind=edge",
            "topic " + Hidden.class.getCanonicalName() + " kind=?") + "\n";

    private final Atchung bus = Atchung.create();

    private Hearing hearing() {
        return hearing(2_000);
    }

    private Hearing hearing(long awaitMs) {
        return new Hearing(bus, GRAPH, List.of(SAVED, STATUS, OPENED, OTHER_OPENED), awaitMs);
    }

    // --- naming ------------------------------------------------------------

    @Test
    void aTopicIsNamedInFullOrByAnyWholeTailThatPicksOutOne() {
        Hearing h = hearing();
        assertSame(SAVED, h.resolve(SAVED.name()));
        assertSame(SAVED, h.resolve("Saved"));
        assertSame(SAVED, h.resolve("HearingTest.Saved"));
        assertSame(SAVED, h.resolve("saved"), "case is only asked about when nothing matches as written");
        assertSame(OTHER_OPENED, h.resolve("Other.Opened"));
    }

    @Test
    void aNameThatPicksOutMoreThanOneOrNoneIsRefusedNamingThem() {
        Hearing h = hearing();
        IllegalArgumentException both = assertThrows(IllegalArgumentException.class, () -> h.resolve("Opened"));
        assertTrue(both.getMessage().contains("names more than one topic: " + OPENED.name() + ", " + OTHER_OPENED.name()),
                both.getMessage());

        IllegalArgumentException typo = assertThrows(IllegalArgumentException.class, () -> h.resolve("Svaed"));
        assertTrue(typo.getMessage().startsWith("no topic 'Svaed' in this program's bus graph; did you mean "
                + SAVED.name() + "?"), typo.getMessage());

        IllegalArgumentException far = assertThrows(IllegalArgumentException.class, () -> h.resolve("Quux"));
        assertTrue(far.getMessage().endsWith("; bus graph lists them (the topic lines)"), far.getMessage());

        assertEquals("err no topic 'Quux' in this program's bus graph; bus graph lists them (the topic lines)",
                h.answer("hear", "Quux"));
    }

    @Test
    void aTopicTheGraphDeclaresWithoutAConstantSaysWhyItCannotBeHeard() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> hearing().resolve("Hidden"));
        assertTrue(e.getMessage().startsWith(Hidden.class.getCanonicalName() + " is in the bus graph, but the wiring"
                + " cannot reach its topic constant"), e.getMessage());
    }

    @Test
    void aConstantTheGraphDoesNotDeclareCannotBeNamed() {
        Topic<Hidden> undeclared = Topic.edge(Hidden.class);
        Hearing h = new Hearing(bus, "# vexelray bus graph 2\n", List.of(SAVED, undeclared));
        assertTrue(h.answer("hear", "Saved").startsWith("err no topic 'Saved'"), "the graph is what names a topic");
    }

    @Test
    void aGraphThatIsNotVersionTwoIsRefusedWhenHandedOver() {
        assertThrows(IllegalArgumentException.class, () -> new Hearing(bus, "# vexelray bus graph 1\n", List.of()));
    }

    @Test
    void editsCountsInsertionsDeletionsAndChanges() {
        assertEquals(0, Hearing.edits("saved", "saved"));
        assertEquals(2, Hearing.edits("saved", "svaed"));
        assertEquals(3, Hearing.edits("", "abc"));
    }

    // --- hearing and reading -----------------------------------------------

    @Test
    void whatIsSentAfterHearIsHeardOldestFirstAndHeardReadsIt() {
        Hearing h = hearing();
        bus.publish(SAVED, new Saved("before.txt"));
        assertEquals("ok hearing " + SAVED.name() + " capacity=" + Hearing.CAPACITY, h.answer("hear", "Saved"));
        bus.publish(SAVED, new Saved("a.txt"));
        bus.publish(SAVED, new Saved("b.txt"));

        assertEquals("ok 1\n" + SAVED.name() + " unread=2 dropped=0", h.answer("hear", ""));
        assertEquals("ok 2 dropped=0\nSaved[path=a.txt]\nSaved[path=b.txt]", h.answer("heard", "Saved"));
        assertEquals("ok 0 dropped=0", h.answer("heard", "Saved"), "heard reads what it lists");
    }

    @Test
    void theRecorderHoldsItsCapacityAndSaysHowManyItDropped() {
        Hearing h = hearing();
        h.answer("hear", "Saved");
        int extra = 44;
        for (int i = 0; i < Hearing.CAPACITY + extra; i++) {
            bus.publish(SAVED, new Saved(i + ".txt"));
        }
        assertEquals("ok 1\n" + SAVED.name() + " unread=" + Hearing.CAPACITY + " dropped=" + extra,
                h.answer("hear", ""));
        List<String> lines = h.answer("heard", "Saved").lines().toList();
        assertEquals("ok " + Hearing.CAPACITY + " dropped=" + extra, lines.getFirst());
        assertEquals("Saved[path=" + extra + ".txt]", lines.get(1), "the oldest were the ones dropped");
        assertEquals("Saved[path=" + (Hearing.CAPACITY + extra - 1) + ".txt]", lines.getLast());
        assertEquals("ok 0 dropped=0", h.answer("heard", "Saved"), "the count is since the last read");
    }

    @Test
    void aKeyNarrowsAnAddressedTopicToThatKey() {
        Hearing h = hearing();
        assertEquals("ok hearing " + STATUS.name() + " key=main capacity=" + Hearing.CAPACITY,
                h.answer("hear", "Status main"));
        bus.publish(STATUS, new Status("prefs", "ignored"));
        bus.publish(STATUS, new Status("main", "ready"));
        bus.publish(STATUS, new Status("prefs", "ignored again"));
        bus.publish(STATUS, new Status("main", "done"));
        assertEquals("ok 2 dropped=0\nStatus[window=main, text=ready]\nStatus[window=main, text=done]",
                h.answer("heard", "Status"));
    }

    @Test
    void aKeyOnATopicWithNoneOrAChangeOfKeyIsRefused() {
        Hearing h = hearing();
        String unkeyed = h.answer("hear", "Saved a.txt");
        assertTrue(unkeyed.startsWith("err " + SAVED.name() + " is not addressed"), unkeyed);

        h.answer("hear", "Status main");
        String again = h.answer("hear", "Status main");
        assertTrue(again.endsWith("(already, 0 unread)"), again);
        String other = h.answer("hear", "Status prefs");
        assertEquals("err already hearing " + STATUS.name() + " key=main; unhear " + STATUS.name()
                + " first to hear it with key=prefs", other);
        assertEquals(1, bus.subscriberCount(STATUS), "hearing twice is one subscription");
    }

    @Test
    void readingATopicNotBeingHeardSaysToHearItFirst() {
        Hearing h = hearing();
        assertEquals("err not hearing " + SAVED.name() + "; hear Saved first, before what sends it",
                h.answer("heard", "Saved"));
        assertTrue(h.answer("await", "heard Saved").startsWith("err not hearing "));
        assertEquals("err heard needs a topic; hear alone lists what is being heard", h.answer("heard", ""));
        assertEquals("err await heard needs a topic, and optionally the text to wait for", h.answer("await", "heard"));
    }

    @Test
    void aMessageIsOneLineAndAToStringThatThrowsIsSaid() {
        assertEquals("first\\nsecond\\r\\nthird", Hearing.render("first\nsecond\r\nthird"));
        assertEquals("null", Hearing.render(null));
        Object broken = new Object() {
            @Override
            public String toString() {
                throw new IllegalStateException("no");
            }
        };
        assertTrue(Hearing.render(broken).endsWith(".toString threw IllegalStateException: no)"),
                Hearing.render(broken));
    }

    // --- waiting -----------------------------------------------------------

    @Test
    void awaitHeardAnswersAtOnceWithAMessageAlreadyHeardAndReadsThroughIt() {
        Hearing h = hearing();
        h.answer("hear", "Saved");
        bus.publish(SAVED, new Saved("a.txt"));
        bus.publish(SAVED, new Saved("b.txt"));
        bus.publish(SAVED, new Saved("c.txt"));
        assertEquals("ok Saved[path=b.txt]", h.answer("await", "heard Saved B.TXT"), "case-insensitive, like await");
        assertEquals("ok 1 dropped=0\nSaved[path=c.txt]", h.answer("heard", "Saved"),
                "the match and what came before it are read; what came after is not");
    }

    @Test
    void awaitHeardWithNoTextTakesTheNextMessage() {
        Hearing h = hearing();
        h.answer("hear", "Saved");
        bus.publish(SAVED, new Saved("a.txt"));
        bus.publish(SAVED, new Saved("b.txt"));
        assertEquals("ok Saved[path=a.txt]", h.answer("await", "heard Saved"));
        assertEquals("ok Saved[path=b.txt]", h.answer("AWAIT", "HEARD Saved"));
    }

    @Test
    void awaitHeardWaitsForAMessageSentFromAnotherThread() throws Exception {
        Hearing h = hearing(10_000);
        h.answer("hear", "Saved");
        CompletableFuture<String> waiting = CompletableFuture.supplyAsync(() -> h.answer("await", "heard Saved done"));
        Thread.sleep(50);
        assertFalse(waiting.isDone(), "nothing has been sent yet");
        Thread sender = new Thread(() -> {
            bus.publish(SAVED, new Saved("working"));
            bus.publish(SAVED, new Saved("done.txt"));
        });
        sender.start();
        assertEquals("ok Saved[path=done.txt]", waiting.get(5, TimeUnit.SECONDS));
        sender.join();
    }

    @Test
    void aWaitThatRunsOutSaysWhatCameInsteadAndLeavesItUnread() {
        Hearing h = hearing(100);
        h.answer("hear", "Saved");
        bus.publish(SAVED, new Saved("a.txt"));
        bus.publish(SAVED, new Saved("b.txt"));
        assertEquals("err nothing heard on " + SAVED.name() + " containing 'z.txt' within 100ms; heard 2 others, the"
                + " latest Saved[path=b.txt] (heard lists them)", h.answer("await", "heard Saved z.txt"));
        assertEquals("ok 2 dropped=0\nSaved[path=a.txt]\nSaved[path=b.txt]", h.answer("heard", "Saved"));
        assertEquals("err nothing heard on " + SAVED.name() + " within 100ms", h.answer("await", "heard Saved"));
    }

    // --- stopping ----------------------------------------------------------

    @Test
    void unhearClosesTheSubscriptionAndDropsWhatWasUnread() {
        Hearing h = hearing();
        h.answer("hear", "Saved");
        h.answer("hear", "Status main");
        assertEquals(1, bus.subscriberCount(SAVED));
        bus.publish(SAVED, new Saved("a.txt"));
        assertEquals("ok unheard " + SAVED.name() + ", 1 unread discarded", h.answer("unhear", "Saved"));
        assertEquals(0, bus.subscriberCount(SAVED));
        assertTrue(h.answer("heard", "Saved").startsWith("err not hearing "));
        assertEquals("ok unheard 1", h.answer("unhear", ""));
        assertEquals(0, bus.subscriberCount(STATUS));
        assertEquals("ok nothing was heard", h.answer("unhear", ""));
        assertEquals("ok (hearing nothing)", h.answer("hear", ""));
    }

    @Test
    void closingEndsEveryWaitAndEverySubscriptionAndRefusesMore() throws Exception {
        Hearing h = hearing(10_000);
        h.answer("hear", "Saved");
        CompletableFuture<String> waiting = CompletableFuture.supplyAsync(() -> h.answer("await", "heard Saved"));
        Thread.sleep(50);
        h.close();
        assertEquals("err stopped hearing " + SAVED.name() + " while waiting", waiting.get(5, TimeUnit.SECONDS));
        assertEquals(0, bus.subscriberCount(SAVED));
        assertEquals("err hear: the driver has closed", h.answer("hear", "Saved"));
    }

    @Test
    void aSenderNeverSeesAThrowFromAKeyThatCannotBeRead() {
        Topic<Status> broken = Topic.edge(Status.class, s -> {
            throw new IllegalStateException("no key");
        });
        Hearing h = new Hearing(bus, GRAPH, List.of(SAVED, broken, OPENED, OTHER_OPENED));
        h.answer("hear", "Status main");
        bus.publish(broken, new Status("main", "x"));
        assertEquals("ok 0 dropped=0 unkeyed=1", h.answer("heard", "Status"));
    }

    // --- on the socket -----------------------------------------------------

    @Test
    void theSocketCarriesTheListingLineByLine() throws Exception {
        Hearing h = hearing();
        Commands hearingAlone = line -> {
            String[] p = line.trim().split("\\s+", 2);
            return h.answer(p[0], p.length > 1 ? p[1] : "");
        };
        try (AutomationServer server = AutomationServer.start(hearingAlone, 0, 2);
             Socket s = new Socket(InetAddress.getLoopbackAddress(), server.port())) {
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            PrintWriter out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8));
            assertEquals(List.of("ok hearing " + SAVED.name() + " capacity=" + Hearing.CAPACITY),
                    ask(in, out, "hear Saved"));
            bus.publish(SAVED, new Saved("."));
            bus.publish(SAVED, new Saved("two\n."));
            assertEquals(List.of("ok 2 dropped=0", "Saved[path=.]", "Saved[path=two\\n.]"), ask(in, out, "heard Saved"));
        } finally {
            h.close();
        }
    }

    private static List<String> ask(BufferedReader in, PrintWriter out, String line) throws Exception {
        out.println(line);
        out.flush();
        List<String> reply = new ArrayList<>();
        for (String l; (l = in.readLine()) != null && !l.equals("."); ) {
            reply.add(l);
        }
        return reply;
    }
}

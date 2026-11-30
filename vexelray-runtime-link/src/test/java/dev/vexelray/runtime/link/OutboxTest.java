package dev.vexelray.runtime.link;

import org.junit.jupiter.api.Test;
import sibarum.atchung.Topic;
import sibarum.elektro.queue.message.MessageType;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a parent holds for a child process that is down: states latest per key, edges up to a capacity, in order. */
final class OutboxTest {

    @sibarum.intrabuf.annotation.IntrabufMessage(name = "test.link.Doc")
    record Doc(String path, int version) {
    }

    static final Topic<Doc> DOCS = Topic.state(Doc.class, Doc::path);
    static final Topic<LinkTest.Ping> PINGS = LinkTest.Ping.TOPIC;

    static final Link.Carried<Doc> DOC = new Link.Carried<>(DOCS, MessageType.of(OutboxTest_DocIntrabuf.CODEC, Doc.class));
    static final Link.Carried<LinkTest.Ping> PING = new Link.Carried<>(PINGS,
            MessageType.of(LinkTest_PingIntrabuf.CODEC, LinkTest.Ping.class));

    private static List<Object> drained(Outbox outbox) {
        List<Object> out = new ArrayList<>();
        outbox.drain((carried, event) -> out.add(event));
        return out;
    }

    @Test
    void aStateIsHeldLatestPerKeyWhereItWasLastPublishedAndEdgesInOrder() {
        Outbox outbox = new Outbox(10);
        outbox.hold(DOC, new Doc("a", 1));
        outbox.hold(PING, new LinkTest.Ping("p1", 1));
        outbox.hold(DOC, new Doc("b", 1));
        outbox.hold(DOC, new Doc("a", 2));
        outbox.hold(PING, new LinkTest.Ping("p2", 2));
        assertEquals(4, outbox.size());
        assertEquals(List.of(new LinkTest.Ping("p1", 1), new Doc("b", 1), new Doc("a", 2), new LinkTest.Ping("p2", 2)),
                drained(outbox));
        assertEquals(0, outbox.size(), "drained");
    }

    @Test
    void edgesPastTheCapacityAreRefusedAndCountedAndStatesNeverAre() {
        Outbox outbox = new Outbox(2);
        assertTrue(outbox.hold(PING, new LinkTest.Ping("p1", 1)));
        assertTrue(outbox.hold(PING, new LinkTest.Ping("p2", 2)));
        assertFalse(outbox.hold(PING, new LinkTest.Ping("p3", 3)), "the newest is refused");
        for (int v = 0; v < 100; v++) {
            assertTrue(outbox.hold(DOC, new Doc("a", v)), "a state coalesces, so it never overflows");
        }
        assertEquals(1, outbox.refused());
        assertEquals(3, outbox.size());
        assertEquals(3, outbox.discard(), "a link lost for good drops what it held");
        assertTrue(outbox.hold(PING, new LinkTest.Ping("p4", 4)), "room again once emptied");
    }
}

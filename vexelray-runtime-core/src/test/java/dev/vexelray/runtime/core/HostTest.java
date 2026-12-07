package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Component;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Inbox;
import sibarum.atchung.Topic;

import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a host for a kind of executable reaches through {@link Host} without the lanes: the logic lane's wake, asked for
 * before any component exists, and a stalled lane's interrupt (framework migration plan M2, {@code Shell extends Host}).
 */
final class HostTest {

    private static final Topic<String> SAID = Topic.of("test.host.said", String.class);

    private static Host host() {
        return new Host(Launch.parse(new String[0], "demo", Set.of()), new RuntimeInfo("demo"));
    }

    @Test
    void askingForTheLogicWakeMakesNoLogicLane() {
        try (Host host = host()) {
            host.onLogicWake(() -> { });
            host.start();
            assertTrue(host.logicInboxes().isEmpty(), "a lane was made: " + host.logicInboxes());
            assertTrue(host.owesNothing());
        }
    }

    @Test
    void theWakeAskedForBeforeTheFirstComponentIsConnectedWhenItsLaneIsMade() throws Exception {
        try (Host host = host()) {
            CountDownLatch woken = new CountDownLatch(1);
            CountDownLatch heard = new CountDownLatch(1);
            host.onLogicWake(woken::countDown);
            Inbox in = Inboxes.of(host, "test.Listener", Component.DEFAULT_LANE, SAID);
            in.subscribe(SAID, s -> heard.countDown(), 16);
            host.start();

            host.bus().publish(SAID, "hello");

            assertTrue(heard.await(5, TimeUnit.SECONDS), "the component was not delivered");
            assertTrue(woken.await(5, TimeUnit.SECONDS), "the wake asked for first was never connected");
        }
    }

    @Test
    void aComponentsDefaultLaneIsInterruptedAsTheLogicLane() {
        try (Host host = host()) {
            assertFalse(host.interruptLane(Component.DEFAULT_LANE), "no logic lane exists yet");
            Inboxes.of(host, "test.Listener", Component.DEFAULT_LANE, SAID).subscribe(SAID, s -> { }, 16);
            host.start();
            assertTrue(host.interruptLane(Component.DEFAULT_LANE), "the default lane did not reach the logic lane");
            assertFalse(host.interruptLane("no-such-lane"));
        }
    }
}

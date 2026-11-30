package dev.vexelray.runtime.link;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The two-runtime harness's own promises: what it hears, how a wait fails, and that nothing is left running. */
final class RuntimesTest {

    @Test
    void aWaitThatRunsOutSaysWhatWasHeard() {
        ProcessTest.Parent parent = new ProcessTest.Parent(Link.Transport.LOCAL, true, 0);
        parent.in = Link.In.SAME_PROCESS;
        try (Runtimes.Running app = parent.launch()) {
            ProcessTest.ping(app, 1);
            AssertionError e = assertThrows(AssertionError.class,
                    () -> app.await(LinkTest.Pong.TOPIC, p -> p.n() == 99, Duration.ofMillis(500)));
            assertTrue(e.getMessage().contains("parent heard 0 of 1 wanted on") && e.getMessage().contains("n=10"),
                    e.getMessage());
            IllegalArgumentException unheard = assertThrows(IllegalArgumentException.class,
                    () -> app.heard(LinkTest.Ping.TOPIC));
            assertTrue(unheard.getMessage().contains("hearing(...) it before launch"), unheard.getMessage());
        }
    }

    /** Closing it stops a runtime left running, its child first: no test leaves one behind. */
    @Test
    void closingStopsWhatIsLeftRunningChildrenFirst() {
        ProcessTest.Parent parent = new ProcessTest.Parent(Link.Transport.UDS, true, 0);
        Runtimes.Running app = parent.launch();
        long pid = parent.child.pids().get(0);
        app.close();
        assertTrue(app.ended());
        assertEquals(0, app.status(Duration.ofSeconds(1)));
        assertTrue(ProcessHandle.of(pid).map(h -> !h.isAlive()).orElse(true), "the child process is gone");
        assertEquals(List.of(LinkState.CONNECTED, LinkState.LOST), app.states("worker").stream()
                .filter(s -> !s.equals(LinkState.DISCONNECTED)).toList());
        assertTrue(app.exits().get(0).parent(), "closed by its parent");
    }
}

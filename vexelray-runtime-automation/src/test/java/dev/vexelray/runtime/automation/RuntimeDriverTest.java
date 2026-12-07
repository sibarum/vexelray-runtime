package dev.vexelray.runtime.automation;

import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Launch;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.core.Wiring;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a headless runtime opens for what its launch asked: nothing, a socket, or a refusal that opens nothing. */
class RuntimeDriverTest {

    private static final Wiring WIRING = new Wiring() {
        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("greeter");
        }
    };

    private static Host host(String... args) {
        return new Host(Launch.parse(args, "greeter", Set.of()), new RuntimeInfo("greeter"), status -> { });
    }

    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(printed, true, StandardCharsets.UTF_8);

    @Test
    void nothingAskedOpensNothing() {
        assertNull(RuntimeDriver.open(host(), WIRING, k -> null, k -> null, out));
        assertNull(RuntimeDriver.open(host(), WIRING, Map.of("automation", "")::get, k -> null, out),
                "a blank property says nothing");
        assertEquals("", printed.toString(StandardCharsets.UTF_8));
    }

    @Test
    void aLaunchThatAsksGetsBothOnOneSocketItsLineAndItsFile() throws Exception {
        Host host = host("--automation=0");
        try (RuntimeDriver driver = RuntimeDriver.open(host, WIRING, k -> null, k -> null, out)) {
            int port = driver.sockets().port(Capability.CONTROL);
            assertTrue(port > 0);
            assertEquals(port, driver.sockets().port(Capability.DIAGNOSTICS), "--automation is both, on one socket");
            assertEquals("automation: localhost:" + port + " (control)", printed.toString(StandardCharsets.UTF_8).trim(),
                    "the line ottermate --launch reads, once");
            assertTrue(Files.readString(driver.sockets().discoveryFile()).contains("app=greeter"));
        } finally {
            host.close();
        }
    }

    @Test
    void theAgentsEnvironmentCountsOnlyWhenTheLaunchNamedNoSocket() throws Exception {
        Host host = host();
        try (RuntimeDriver driver = RuntimeDriver.open(host, WIRING, k -> null,
                Map.of(Requests.ENVIRONMENT, "0")::get, out)) {
            assertTrue(driver.sockets().on(Capability.CONTROL));
        } finally {
            host.close();
        }
    }

    @Test
    void whatTheRunDoesNotOfferIsRefusedAndNothingOpens() {
        Host host = host("--automation=0", "--automation.available=diagnostics");
        assertNull(RuntimeDriver.open(host, WIRING, k -> null, k -> null, out));
        assertFalse(printed.toString(StandardCharsets.UTF_8).contains("automation:"));
        host.close();
    }
}

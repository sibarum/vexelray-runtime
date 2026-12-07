package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.VexelRuntime;
import dev.vexelray.runtime.automation.RuntimeDriver;
import dev.vexelray.runtime.host.Headless;

/**
 * The acceptance runtime (clean-slate plan R3, R4): providers, a {@code @Setting}, {@code All<T>}, {@code @OnMode}, a
 * component, a job and three daemons (the {@link Printer}, a {@link Journal} writing a file, a {@link Listener} on a
 * loopback socket), wired by the processor's {@code GreeterWiring}, run as a JVM program and as a native binary with no
 * reachability config, and closed in order on a signal. It names its driver, so {@code --automation=0} opens the socket
 * {@code ottermate} drives it through (framework migration plan MQ5).
 */
@VexelRuntime(name = "greeter")
public final class Greeter {

    private Greeter() {
    }

    public static void main(String[] args) {
        Headless.host().driven(RuntimeDriver::open).runAndExit(new GreeterWiring(), args);
    }
}

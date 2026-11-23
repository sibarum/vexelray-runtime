package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.VexelRuntime;
import dev.vexelray.runtime.host.Headless;

/**
 * The acceptance runtime (clean-slate plan R3): providers, a {@code @Setting}, {@code All<T>}, {@code @OnMode}, a
 * component, a job and a daemon, wired by the processor's {@code GreeterWiring}, run as a JVM program and as a native
 * binary with no reachability config.
 */
@VexelRuntime(name = "greeter")
public final class Greeter {

    private Greeter() {
    }

    public static void main(String[] args) {
        Headless.run(new GreeterWiring(), args);
    }
}

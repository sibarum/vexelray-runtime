package dev.vexelray.runtime.acceptance.spawn;

import dev.vexelray.runtime.acceptance.Greeter;
import dev.vexelray.runtime.api.Spawn;
import dev.vexelray.runtime.api.VexelRuntime;
import dev.vexelray.runtime.host.Headless;

/**
 * The acceptance runtime for a child process (clean-slate plan R5b): an application that spawns the {@link Greeter} as a
 * process of its own, from its own binary, run as a JVM program and as a native binary with no reachability config. Its
 * {@link Feeder} writes two lines to the greeter's journal across the link, and hears the greeter's progress come back.
 */
@VexelRuntime(name = "spawner")
@Spawn(runtime = Greeter.class, in = Spawn.In.CHILD_PROCESS, over = Spawn.Over.UDS)
public final class Spawner {

    private Spawner() {
    }

    public static void main(String[] args) {
        Headless.run(new SpawnerWiring(), args);
    }
}

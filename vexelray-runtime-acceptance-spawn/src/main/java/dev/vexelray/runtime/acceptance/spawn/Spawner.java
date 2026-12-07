package dev.vexelray.runtime.acceptance.spawn;

import dev.vexelray.runtime.acceptance.Greeter;
import dev.vexelray.runtime.api.Accept;
import dev.vexelray.runtime.api.Connect;
import dev.vexelray.runtime.api.Spawn;
import dev.vexelray.runtime.api.VexelRuntime;
import dev.vexelray.runtime.host.Headless;

/**
 * The acceptance runtime for a child process (clean-slate plan R5b): an application that spawns the {@link Greeter} as a
 * process of its own, from its own binary, run as a JVM program and as a native binary with no reachability config. Its
 * {@link Feeder} writes two lines to the greeter's journal across the link, and hears the greeter's progress come back.
 *
 * <p>It also accepts peers it did not spawn, and connects to an accept end (Q23). With no other program to talk to, it
 * connects to its own: the {@link Feeder} sends an {@link Echo} up its connect end, the accept end hears it from a peer
 * and its {@link Echoer} answers that peer alone, and the answer comes back down. Both ends over a Unix domain socket,
 * at the default address an accept end named {@code peers} listens at.
 */
@VexelRuntime(name = "spawner")
@Spawn(runtime = Greeter.class, in = Spawn.In.CHILD_PROCESS, over = Spawn.Over.UDS)
@Accept(name = "peers", over = Spawn.Over.UDS)
@Connect(name = "self", to = "peers", over = Spawn.Over.UDS, up = Echo.class, down = Echoed.class)
public final class Spawner {

    private Spawner() {
    }

    public static void main(String[] args) {
        Headless.run(new SpawnerWiring(), args);
    }
}

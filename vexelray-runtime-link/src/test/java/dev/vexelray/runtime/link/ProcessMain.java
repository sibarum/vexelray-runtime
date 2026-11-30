package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Daemons;
import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Lifecycle;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.core.Wiring;
import dev.vexelray.runtime.host.Headless;
import sibarum.atchung.Sender;

import java.util.List;
import java.util.Set;

/**
 * The binary {@link ProcessTest}'s child processes are launched from: a root runtime that can be the worker, as a
 * generated wiring that spawns one is (clean-slate plan Q13). Run with {@code --runtime=worker} and a link address, it
 * runs the worker linked back to its parent.
 */
public final class ProcessMain {

    private ProcessMain() {
    }

    public static void main(String[] args) {
        Headless.run(new Root(), args);
    }

    /** The worker's link, described once: what the parent spawns and the child process runs as. */
    static Link.Spawn worker() {
        return Link.child("worker", new Worker())
                .down(LinkTest.Ping.TOPIC, LinkTest_PingIntrabuf.CODEC)
                .up(LinkTest.Pong.TOPIC, LinkTest_PongIntrabuf.CODEC);
    }

    /** The binary's own runtime: it does nothing but answer for the worker. */
    static final class Root extends Wiring {
        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("root");
        }

        @Override
        public Wiring runtime(String name) {
            Wiring own = super.runtime(name);
            return own != null ? own : Link.runtime(name, worker());
        }

        @Override
        public List<String> runtimes() {
            return Link.runtimes(super.runtimes(), worker());
        }

        @Override
        public Set<String> settingKeys() {
            return Link.settingKeys(super.settingKeys(), worker());
        }
    }

    /**
     * One daemon that answers each ping with its number times {@code worker.factor} (10 unless set), naming its thread
     * and process. A ping of -1 closes it in order, -2 fails it with status 3; {@code --worker.fail=true} fails its
     * {@code started}.
     */
    static final class Worker extends Wiring {
        @Override
        public RuntimeInfo info() {
            return new RuntimeInfo("worker", Set.of("worker.fail", "worker.factor"));
        }

        @Override
        public void run(Host host) {
            Daemons daemons = host.daemons();
            Daemons.Daemon worker = daemons.daemon("worker");
            Sender<LinkTest.Pong> pong = daemons.sender(worker, LinkTest.Pong.TOPIC);
            int factor = host.setting("worker.factor", 10);
            boolean fail = host.setting("worker.fail", false);
            daemons.mailbox(worker, "Worker#ping", LinkTest.Ping.TOPIC, (ping, superseded) -> {
                if (ping.n() == -1) {
                    host.stop();
                } else if (ping.n() == -2) {
                    host.stop(3, "asked to fail");
                } else {
                    pong.send(new LinkTest.Pong(ping.id(), ping.n() * factor,
                            Thread.currentThread().getName() + "@" + ProcessHandle.current().pid()));
                }
            }, Daemons.CAPACITY);
            daemons.hook(host.lifecycle(), worker, Lifecycle.STARTED.name(), () -> {
                if (fail) {
                    throw new IllegalStateException("no disk");
                }
            });
        }
    }
}

package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Lifecycle;
import dev.vexelray.runtime.core.RuntimeInfo;
import dev.vexelray.runtime.core.Wiring;
import sibarum.atchung.Topic;
import sibarum.atchung.elektroq.ElektroBridge;
import sibarum.elektro.queue.Conduit;
import sibarum.elektro.queue.message.PeerId;
import sibarum.elektro.queue.transport.PeerListener;
import sibarum.elektro.queue.transport.tcp.ElektroTcp;
import sibarum.elektro.queue.transport.uds.ElektroUds;
import sibarum.probe.Log;

import java.nio.file.Path;
import java.util.List;

/**
 * A child process's runtime, as it runs (clean-slate plan R5b): the child's own wiring, linked back to the parent whose
 * address it was launched with ({@link Link#ADDRESS}). What a spawning wiring's {@link Wiring#runtime} answers for the
 * child's name, so {@code --runtime=<name>} runs it.
 *
 * <ul>
 *   <li>Linked in {@code config}, before anything is built, so what the child sends while starting crosses.</li>
 *   <li>{@link ChildReady} up, last in its {@code started}: the parent's {@code started} goes on.</li>
 *   <li>{@link CloseChild} down for this link: it closes in order, status 0.</li>
 *   <li>The link lost while it runs: its parent ended without asking, so it closes in order by itself, status
 *       {@link Link#LOST}.</li>
 * </ul>
 *
 * <p>With no address it runs unlinked: a runtime of the binary run by hand.
 */
final class Attached extends Wiring {

    private static final Log LOG = Log.of("runtime.link");

    private final Link.Spawn spec;
    private volatile boolean closing;
    private Conduit client;
    private ElektroBridge bridge;

    Attached(Link.Spawn spec) {
        this.spec = spec;
    }

    @Override
    public RuntimeInfo info() {
        return spec.wiring.info();
    }

    @Override
    public dev.vexelray.runtime.core.BuildInfo build() {
        return spec.wiring.build();
    }

    @Override
    public String busGraph() {
        return spec.wiring.busGraph();
    }

    @Override
    public List<Topic<?>> topics() {
        return spec.wiring.topics();
    }

    @Override
    public java.util.Set<String> settingKeys() {
        return spec.wiring.settingKeys();
    }

    @Override
    public Wiring again() {
        return spec.wiring.again();
    }

    @Override
    public void config(Host host) {
        String address = System.getenv(Link.ADDRESS);
        if (address != null && !address.isBlank()) {
            attach(host, address);
        }
        spec.wiring.config(host);
    }

    @Override
    public void run(Host host) {
        spec.wiring.run(host);
        if (client != null) {
            // Registered last, so it runs last in started: the child has started when its parent hears this.
            host.lifecycle().on(Lifecycle.STARTED.name(), "link:" + spec.name,
                    () -> host.bus().publish(ChildReady.TOPIC,
                            new ChildReady(spec.name, spec.wiring.build().source())));
        }
    }

    private void attach(Host host, String address) {
        client = client(address);
        client.start().toCompletableFuture().join();
        bridge = new ElektroBridge(host.bus(), client);
        for (Link.Carried<?> c : spec.down) {
            inbound(bridge, c);
        }
        for (Link.Carried<?> c : spec.up) {
            outbound(bridge, c);
        }
        bridge.outbound(ChildReady.TOPIC, Link.READY);
        bridge.inbound(CloseChild.TOPIC, Link.CLOSE);
        host.bus().subscribe(CloseChild.TOPIC, close -> {
            if (close.runtime().equals(spec.name)) {
                closing = true;
                host.stop();
            }
        });
        client.addPeerListener(new PeerListener() {
            @Override
            public void onConnected(PeerId peer) {
            }

            @Override
            public void onDisconnected(PeerId peer) {
                if (!closing) {
                    host.stop(Link.LOST, spec.name + "'s link to its parent is lost");
                }
            }
        });
        host.closing(() -> closing = true);
        // Registered before the child's own hooks, so it runs after them all in the reverse order of stopped.
        host.lifecycle().on(Lifecycle.STOPPED.name(), "link:" + spec.name, () -> {
            bridge.close();
            client.close();
        });
        LOG.info("{} linked to its parent at {}", spec.name, address);
    }

    private Conduit client(String address) {
        if (address.startsWith("uds:")) {
            return ElektroUds.client(spec.name, Path.of(address.substring(4)), spec.registry());
        }
        if (address.startsWith("tcp:")) {
            String hostPort = address.substring(4);
            int colon = hostPort.lastIndexOf(':');
            return ElektroTcp.client(spec.name, hostPort.substring(0, colon),
                    Integer.parseInt(hostPort.substring(colon + 1)), spec.registry());
        }
        throw new IllegalArgumentException(Link.ADDRESS + " is '" + address + "', which is neither uds:<path> nor"
                + " tcp:<host>:<port>");
    }

    private static <T> void outbound(ElektroBridge bridge, Link.Carried<T> c) {
        bridge.outbound(c.topic(), c.type());
    }

    private static <T> void inbound(ElektroBridge bridge, Link.Carried<T> c) {
        bridge.inbound(c.topic(), c.type());
    }
}

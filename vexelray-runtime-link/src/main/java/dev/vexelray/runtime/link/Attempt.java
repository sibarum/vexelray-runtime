package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Host;
import sibarum.elektro.queue.Conduit;
import sibarum.elektro.queue.DefaultConduit;
import sibarum.elektro.queue.message.PeerId;
import sibarum.elektro.queue.transport.PeerListener;
import sibarum.probe.Log;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * One connection to an accept end, from the connecting side (clean-slate plan Q23): connect, say {@link Hello}, wait for
 * the {@link Answer}, and carry until it drops. {@link Connector} makes one after another for its one address, and
 * {@link Connectors} for each of several.
 */
final class Attempt {

    private static final Log LOG = Log.of("runtime.link");

    /** What the end does with the connection. */
    interface Carrier {

        /** Before it connects: subscribe to what comes down it. */
        void inbound(Conduit conduit);

        /** Welcomed, as the accept end's peer {@code number}. */
        void opened(Conduit conduit, long number);

        /** It has ended, welcomed or not; its conduit is closed after this. */
        void ended();
    }

    private final Host host;
    private final Link.Connect spec;
    private final Address address;
    private final String name;
    private final Carrier carrier;
    private final CompletableFuture<Answer> answered = new CompletableFuture<>();
    private final CompletableFuture<Void> dropped = new CompletableFuture<>();
    private volatile boolean welcomed;

    /** {@code name} is the link's, for its log line. */
    Attempt(Host host, Link.Connect spec, Address address, String name, Carrier carrier) {
        this.host = host;
        this.spec = spec;
        this.address = address;
        this.name = name;
        this.carrier = carrier;
    }

    /** Connect and carry until the link drops: the refusal, if refused; null when it ended otherwise. */
    String run() {
        Conduit c = new DefaultConduit(host.info().name(), address.connecting(spec.beat, spec.silence),
                spec.registry());
        c.subscribe(Link.ANSWER, (a, context) -> answered.complete(a));
        carrier.inbound(c);
        c.addPeerListener(new PeerListener() {
            @Override
            public void onConnected(PeerId p) {
            }

            @Override
            public void onDisconnected(PeerId p) {
                drop("the link dropped");
            }
        });
        try {
            if (dropped.isDone()) {
                return null;
            }
            c.start().toCompletableFuture().get(Link.START_BOUND.toMillis(), TimeUnit.MILLISECONDS);
            c.action(Link.HELLO).emit(new Hello(host.info().name(), spec.end,
                    Carries.write(Carries.of(spec.up, spec.down))));
            Answer a = answered.get(Link.ANSWER_BOUND.toMillis(), TimeUnit.MILLISECONDS);
            if (!a.welcome()) {
                return a.refusal();
            }
            carrier.opened(c, a.peer());
            welcomed = true;
            dropped.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            LOG.debug("{}'s connect end {} at {}: {}", host.info().name(), name, address, e.toString());
        } finally {
            carrier.ended();
            c.close();
        }
        return null;
    }

    /** Whether the accept end welcomed it. */
    boolean welcomed() {
        return welcomed;
    }

    /** End it, from any thread: {@link #run} returns. */
    void drop(String why) {
        answered.completeExceptionally(new IllegalStateException(why));
        dropped.complete(null);
    }
}

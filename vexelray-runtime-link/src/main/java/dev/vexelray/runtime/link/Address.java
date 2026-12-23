package dev.vexelray.runtime.link;

import sibarum.elektro.queue.transport.Transport;
import sibarum.elektro.queue.transport.local.LocalTransport;
import sibarum.elektro.queue.transport.tcp.TcpTransport;
import sibarum.elektro.queue.transport.uds.UdsTransport;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Where an accept end listens and a connect end connects (clean-slate plan Q23): {@code local:<endpoint>} in the JVM,
 * {@code uds:<path>} for a Unix domain socket, {@code tcp:<host>:<port>} for TCP. A listening TCP address may give port
 * 0, for one the system picks; {@link #bound} then says which.
 */
final class Address {

    private final Link.Transport transport;
    private final String where;
    private TcpTransport tcp;

    private Address(Link.Transport transport, String where) {
        this.transport = transport;
        this.where = where;
    }

    /** {@code text} read as an address; {@code key} names where it came from, for the refusal. */
    static Address parse(String text, String key) {
        String t = text.strip();
        int colon = t.indexOf(':');
        String scheme = colon < 0 ? "" : t.substring(0, colon);
        String rest = colon < 0 ? "" : t.substring(colon + 1);
        Address a = switch (scheme) {
            case "local" -> new Address(Link.Transport.LOCAL, rest);
            case "uds" -> new Address(Link.Transport.UDS, rest);
            case "tcp" -> new Address(Link.Transport.TCP, rest);
            default -> null;
        };
        if (a == null || rest.isEmpty() || (a.transport == Link.Transport.TCP && port(rest) < 0)) {
            throw new IllegalArgumentException(key + " is '" + text + "': an address is local:<endpoint>, uds:<path>"
                    + " or tcp:<host>:<port>");
        }
        return a;
    }

    /** The default an end listens at or connects to, over {@code transport}, when no address is given. */
    static String byDefault(Link.Transport transport, String end) {
        return switch (transport) {
            case LOCAL -> "local:vexel-accept-" + end;
            case UDS -> "uds:" + Path.of(System.getProperty("java.io.tmpdir"), "vexel-accept-" + end + ".sock");
            case TCP -> "tcp:127.0.0.1:0";
        };
    }

    Link.Transport transport() {
        return transport;
    }

    /**
     * A transport listening here, refusing a frame over {@link Link#MAX_FRAME} as it is sent. Over TCP it writes an
     * idle peer a beat and drops one silent for {@code silence} ({@link Link#SILENCE}); a peer over the others is on
     * this machine, and its end is seen when it goes.
     */
    Transport listening(Duration beat, Duration silence) {
        return new Bounded(switch (transport) {
            case LOCAL -> LocalTransport.listening(where);
            case UDS -> {
                try {
                    Files.deleteIfExists(Path.of(where));
                } catch (IOException e) {
                    throw new IllegalStateException("cannot clear " + where + " to listen at", e);
                }
                yield UdsTransport.listening(Path.of(where));
            }
            case TCP -> tcp = TcpTransport.listening(new InetSocketAddress(host(where), port(where)))
                    .liveness(beat, silence);
        });
    }

    /** A transport connecting here, as {@link #listening} is. */
    Transport connecting(Duration beat, Duration silence) {
        return new Bounded(switch (transport) {
            case LOCAL -> LocalTransport.connecting(where);
            case UDS -> UdsTransport.connecting(Path.of(where));
            case TCP -> TcpTransport.connecting(host(where), port(where)).liveness(beat, silence)
                    .connectTimeout(Link.DIAL_BOUND);
        });
    }

    /** Where a listening transport is, once started: a TCP port of 0 given as the one picked. */
    String bound() {
        return switch (transport) {
            case LOCAL -> "local:" + where;
            case UDS -> "uds:" + where;
            case TCP -> "tcp:" + host(where) + ":" + (tcp != null ? tcp.boundPort() : port(where));
        };
    }

    /** Remove what listening left behind: a socket file. */
    void clear() {
        if (transport == Link.Transport.UDS) {
            try {
                Files.deleteIfExists(Path.of(where));
            } catch (IOException e) {
                // left for the next listener, which clears it first
            }
        }
    }

    private static String host(String hostPort) {
        return hostPort.substring(0, hostPort.lastIndexOf(':'));
    }

    private static int port(String hostPort) {
        int colon = hostPort.lastIndexOf(':');
        if (colon <= 0) {
            return -1;
        }
        try {
            int p = Integer.parseInt(hostPort.substring(colon + 1));
            return p >= 0 && p <= 65535 ? p : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    @Override
    public String toString() {
        return bound();
    }
}

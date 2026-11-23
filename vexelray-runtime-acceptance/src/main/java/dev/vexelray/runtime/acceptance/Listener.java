package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.Daemon;
import dev.vexelray.runtime.api.Local;
import dev.vexelray.runtime.api.Setting;
import dev.vexelray.runtime.api.Started;
import dev.vexelray.runtime.api.Stopping;
import sibarum.atchung.Sender;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A daemon bound to a loopback socket: it binds in its {@code started} hook, answers each line a client writes with
 * {@code ok <line>}, sends it to the journal, and closes the socket while stopping. It is built from the journal's own
 * {@link JournalFile}, which it names in its greeting.
 */
@Daemon
public final class Listener {
    private final JournalFile file;
    private final int port;
    private final Sender<Line> lines;
    private final AtomicLong ids = new AtomicLong();
    private ServerSocket server;

    public Listener(@Local JournalFile file, @Setting(value = "greeter.port", def = "0") int port, Sender<Line> lines) {
        this.file = file;
        this.port = port;
        this.lines = lines;
    }

    @Started
    public void bind() {
        try {
            server = new ServerSocket();
            server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Thread acceptor = new Thread(this::accept, "greeter-acceptor");
        acceptor.setDaemon(true);
        acceptor.start();
        System.out.println("started listener on " + Thread.currentThread().getName());
        System.out.println("listening on " + server.getLocalPort());
    }

    /** The socket's own thread: it only reads, answers and sends, so the daemon's thread never blocks on a client. */
    private void accept() {
        while (!server.isClosed()) {
            try (Socket client = server.accept();
                 BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(),
                         StandardCharsets.UTF_8));
                 PrintWriter out = new PrintWriter(client.getOutputStream(), true, StandardCharsets.UTF_8)) {
                out.println("journal " + file.path().getFileName());
                for (String line; (line = in.readLine()) != null; ) {
                    lines.send(new Line(Long.toString(ids.incrementAndGet()), line));
                    out.println("ok " + line);
                }
            } catch (IOException e) {
                if (server.isClosed()) {
                    return;     // closed while stopping
                }
            }
        }
    }

    @Stopping
    public void close() {
        try {
            server.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        System.out.println("stopping listener");
    }
}

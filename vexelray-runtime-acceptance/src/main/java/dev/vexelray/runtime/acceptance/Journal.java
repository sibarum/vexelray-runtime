package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.Daemon;
import dev.vexelray.runtime.api.Local;
import dev.vexelray.runtime.api.Owned;
import dev.vexelray.runtime.api.Started;
import dev.vexelray.runtime.api.Stopping;
import dev.vexelray.runtime.api.Subscribe;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;

/**
 * A daemon that owns a file: opened in its {@code started} hook, written a line per {@link Line} it hears, flushed and
 * closed while stopping. All three on its own thread, so nothing else touches the writer. It owns {@link Written}, the
 * start of the greeter's binding chain: the {@link Meter} derives a {@link Level} from it, and the printer a
 * {@link Progress} from that.
 */
@Daemon
public final class Journal {
    private final JournalFile file;
    private final Owned<Written> written;
    private BufferedWriter out;

    public Journal(@Local JournalFile file, Owned<Written> written) {
        this.file = file;
        this.written = written;
    }

    @Started
    public void open() {
        try {
            out = Files.newBufferedWriter(file.path(), StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        System.out.println("started journal on " + Thread.currentThread().getName());
    }

    @Subscribe
    public void line(Line line) {
        try {
            out.write(line.text());
            out.newLine();          // buffered: on disk once flushed, which stopping does
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        written.update(w -> new Written(w.lines() + 1));     // published once, at the batch's end
    }

    @Stopping
    public void flush() {
        try {
            out.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        System.out.println("stopping journal: flushed " + file.path().getFileName());
    }
}

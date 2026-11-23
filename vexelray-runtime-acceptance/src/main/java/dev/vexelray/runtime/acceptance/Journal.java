package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.Daemon;
import dev.vexelray.runtime.api.Local;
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
 * closed while stopping. All three on its own thread, so nothing else touches the writer.
 */
@Daemon
public final class Journal {
    private final JournalFile file;
    private BufferedWriter out;

    public Journal(@Local JournalFile file) {
        this.file = file;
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

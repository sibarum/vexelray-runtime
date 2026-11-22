package dev.vexelray.runtime.host.sample;

import java.util.ArrayList;
import java.util.List;

/** A resource: what the runtime did, in order; closed at shutdown by the disposer. */
public final class Journal implements AutoCloseable {
    private final List<String> lines = new ArrayList<>();
    private boolean closed;

    public synchronized void add(String line) {
        lines.add(line);
    }

    public synchronized List<String> lines() {
        return List.copyOf(lines);
    }

    public synchronized boolean closed() {
        return closed;
    }

    @Override
    public synchronized void close() {
        closed = true;
    }
}

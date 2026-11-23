package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.api.Daemon;
import dev.vexelray.runtime.api.Local;
import dev.vexelray.runtime.api.Started;
import dev.vexelray.runtime.api.Stopping;
import dev.vexelray.runtime.api.Subscribe;
import sibarum.atchung.Sender;

/** A daemon: writes what it is put to the journal, opening and flushing it in its hooks. */
@Daemon
public final class Store {
    private final Journal journal;
    private final Sender<Stored> stored;

    public Store(@Local Journal journal, Sender<Stored> stored) {
        this.journal = journal;
        this.stored = stored;
    }

    @Started
    public void open() {
        journal.add("open on " + Thread.currentThread().getName());
    }

    @Subscribe
    public void put(Put put) {
        journal.add(put.line());
        stored.send(new Stored(put.line()));
    }

    @Stopping
    public void flush() {
        journal.add("flush");
    }
}

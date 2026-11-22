package dev.vexelray.runtime.host.sample;

import sibarum.atchung.Sender;

/** A daemon: writes what it is put to the journal, opening and flushing it in its hooks. */
public final class Store {
    private final Journal journal;
    private final Sender<Stored> stored;

    public Store(Journal journal, Sender<Stored> stored) {
        this.journal = journal;
        this.stored = stored;
    }

    public void open() {
        journal.add("open on " + Thread.currentThread().getName());
    }

    public void put(Put put) {
        journal.add(put.line());
        stored.send(new Stored(put.line()));
    }

    public void flush() {
        journal.add("flush");
    }
}

package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.api.Destination;

/** A destination opened at start: each line stored is written to its one connection, on a thread of its own. */
@Destination
public final class Ledger {
    private final Journal journal;

    public Ledger(Journal journal) {
        this.journal = journal;
    }

    public Tape open() {
        return new Tape(journal);
    }

    public void write(Tape tape, Stored stored) {
        tape.record(stored.line());
    }

    public void close(Tape tape) {
        journal.add("ledger closed");
    }
}

package dev.vexelray.runtime.host.sample;

/** The ledger's connection: what its open returns and its writes write to. */
public final class Tape {
    private final Journal journal;

    public Tape(Journal journal) {
        this.journal = journal;
    }

    public void record(String line) {
        journal.add("ledger " + line);
    }
}

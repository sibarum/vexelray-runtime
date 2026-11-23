package dev.vexelray.runtime.acceptance;

import java.nio.file.Path;

/** Where the journal writes: what both the journal and the listener are built from. */
public record JournalFile(Path path) {
}

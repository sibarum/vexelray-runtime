package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.api.Changed;
import dev.vexelray.runtime.api.Daemon;
import dev.vexelray.runtime.api.Derive;

import java.util.ArrayList;
import java.util.List;

/**
 * A daemon at the end of the chain: derives its mark from the gauge's level, which it reads for that, and keeps each
 * mark its {@code @Changed} hook is handed (bindings plan §2.4, §2.5).
 */
@Daemon
public final class Board {
    private final List<String> marks = new ArrayList<>();

    public Board() {
    }

    @Derive
    static Mark mark(Level level) {
        return new Mark("[" + level.text() + "]");
    }

    @Changed
    void show(Mark now) {
        synchronized (marks) {
            marks.add(now.text() + " on " + Thread.currentThread().getName());
        }
    }

    /** Each mark shown, with the thread that showed it. */
    public List<String> marks() {
        synchronized (marks) {
            return List.copyOf(marks);
        }
    }
}

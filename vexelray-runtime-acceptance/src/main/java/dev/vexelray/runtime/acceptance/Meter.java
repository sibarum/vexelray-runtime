package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.Component;
import dev.vexelray.runtime.api.Derive;

/** A component on the logic lane that only derives: the journal's count, in words (bindings plan §2.4). */
@Component
public final class Meter {

    public Meter() {
    }

    @Derive
    static Level level(Written written) {
        return new Level(written.lines() + (written.lines() == 1 ? " line" : " lines"));
    }
}

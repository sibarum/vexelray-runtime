package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.api.Component;
import dev.vexelray.runtime.api.Derive;

/** A component that only derives: the counter's total, in words (bindings plan §2.4). */
@Component
public final class Gauge {

    public Gauge() {
    }

    @Derive
    static Level level(Total total) {
        return new Level(total.lines() + (total.lines() == 1 ? " line" : " lines"));
    }
}

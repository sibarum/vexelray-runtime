package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.Bindable;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/**
 * The journal's count in words: derived by the {@link Meter} component, read by the printer daemon. Compared by
 * identity (bindings plan BQ6), since the meter builds a new one only when the count changes.
 */
@Bindable(identity = true)
@IntrabufMessage(name = "greeter.Level")
public record Level(String text) {
    public static final Topic<Level> TOPIC = Topic.state(Level.class);
    public static final Level INITIAL = new Level("0 lines");
}

package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.IdempotencyKey;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/** A line a client wrote to the listener's socket, for the journal: an edge a daemon hears, so it carries a key. */
@IntrabufMessage(name = "greeter.Line")
public record Line(@IdempotencyKey String id, String text) {
    public static final Topic<Line> TOPIC = Topic.edge(Line.class);
}

package dev.vexelray.runtime.host.sample;

import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/** What the store sends once a line is in the journal. */
@IntrabufMessage(name = "sample.Stored")
public record Stored(String line) {
    public static final Topic<Stored> TOPIC = Topic.edge(Stored.class);
}

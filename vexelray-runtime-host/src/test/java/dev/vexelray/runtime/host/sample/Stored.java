package dev.vexelray.runtime.host.sample;

import sibarum.atchung.Topic;

/** What the store sends once a line is in the journal. */
public record Stored(String line) {
    public static final Topic<Stored> TOPIC = Topic.edge(Stored.class);
}

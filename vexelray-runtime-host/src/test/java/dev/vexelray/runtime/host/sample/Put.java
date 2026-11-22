package dev.vexelray.runtime.host.sample;

import sibarum.atchung.Topic;

/** Sent to the store daemon: an edge with a key, so a retry is the same request (clean-slate plan §2.5). */
public record Put(String key, String line) {
    public static final Topic<Put> TOPIC = Topic.edge(Put.class);
}

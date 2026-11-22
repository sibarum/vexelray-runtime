package dev.vexelray.runtime.host.sample;

import sibarum.atchung.Topic;

/** A job's reply. */
public record Shouted(String text) {
    public static final Topic<Shouted> TOPIC = Topic.edge(Shouted.class);
}

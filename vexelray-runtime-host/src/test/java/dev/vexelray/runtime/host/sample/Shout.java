package dev.vexelray.runtime.host.sample;

import sibarum.atchung.Topic;

/** A job's request. */
public record Shout(String text) {
    public static final Topic<Shout> TOPIC = Topic.edge(Shout.class);
}

package dev.vexelray.runtime.host.sample;

import sibarum.atchung.Topic;

/** How many lines the counter has seen stored: a state. */
public record Counted(int n) {
    public static final Topic<Counted> TOPIC = Topic.state(Counted.class);
}

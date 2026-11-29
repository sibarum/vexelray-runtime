package dev.vexelray.runtime.host.sample;

import sibarum.atchung.Topic;

/** The last shout the counter heard: what it tells the bus, rather than keeping a field another thread reads (T2.7). */
public record Heard(String text) {
    public static final Topic<Heard> TOPIC = Topic.state(Heard.class);
}

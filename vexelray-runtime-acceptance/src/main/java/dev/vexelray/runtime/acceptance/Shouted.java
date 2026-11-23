package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.IdempotencyKey;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/** The shouter's answer: an edge a daemon hears, so it carries a key. */
@IntrabufMessage(name = "greeter.Shouted")
public record Shouted(@IdempotencyKey String id, String text) {
    public static final Topic<Shouted> TOPIC = Topic.edge(Shouted.class);
}

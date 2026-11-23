package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.api.IdempotencyKey;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/** Sent to the store daemon: an edge with a key, so a retry is the same request (clean-slate plan §2.5). */
@IntrabufMessage(name = "sample.Put")
public record Put(@IdempotencyKey String key, String line) {
    public static final Topic<Put> TOPIC = Topic.edge(Put.class);
}

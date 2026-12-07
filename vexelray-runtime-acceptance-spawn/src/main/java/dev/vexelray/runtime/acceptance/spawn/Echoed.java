package dev.vexelray.runtime.acceptance.spawn;

import dev.vexelray.runtime.api.IdempotencyKey;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/** Down the accept end to the peer that sent an {@link Echo}, and no other: its text, and the peer's link name. */
@IntrabufMessage(name = "acceptance.spawn.Echoed")
public record Echoed(@IdempotencyKey String id, String text, String peer) {
    public static final Topic<Echoed> TOPIC = Topic.edge(Echoed.class);
}

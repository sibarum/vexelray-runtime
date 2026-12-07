package dev.vexelray.runtime.acceptance.spawn;

import dev.vexelray.runtime.api.IdempotencyKey;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/** Up the spawner's connect end to an accept end (clean-slate plan Q23): to be echoed back to its sender alone. */
@IntrabufMessage(name = "acceptance.spawn.Echo")
public record Echo(@IdempotencyKey String id, String text) {
    public static final Topic<Echo> TOPIC = Topic.edge(Echo.class);
}

package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.Deadline;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/** What the printer daemon asks the shouter job: an ask from a daemon, so it carries a deadline. */
@IntrabufMessage(name = "greeter.Shout")
public record Shout(String id, String text, @Deadline long deadline) {
    public static final Topic<Shout> TOPIC = Topic.edge(Shout.class);
}

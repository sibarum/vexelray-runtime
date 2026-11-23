package dev.vexelray.runtime.acceptance;

import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/** How many answers the counter has heard: a state. */
@IntrabufMessage(name = "greeter.Tally")
public record Tally(int n) {
    public static final Topic<Tally> TOPIC = Topic.state(Tally.class);
}

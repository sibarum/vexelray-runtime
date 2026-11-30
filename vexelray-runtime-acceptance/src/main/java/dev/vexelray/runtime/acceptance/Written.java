package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.Bindable;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/** How many lines the journal has written: a bound state the journal daemon owns (bindings plan §2.1, B2). */
@Bindable
@IntrabufMessage(name = "greeter.Written")
public record Written(int lines) {
    public static final Topic<Written> TOPIC = Topic.state(Written.class);
    public static final Written INITIAL = new Written(0);
}

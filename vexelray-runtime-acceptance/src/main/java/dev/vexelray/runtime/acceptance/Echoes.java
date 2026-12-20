package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.Bindable;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/**
 * How many lines the {@link Echo} flow has shouted back, and the last: a bound state the {@link Counter} component
 * owns and only the flow writes (flows plan F2), read by the printer daemon.
 */
@Bindable
@IntrabufMessage(name = "greeter.Echoes")
public record Echoes(int n, String last) {
    public static final Topic<Echoes> TOPIC = Topic.state(Echoes.class);
    public static final Echoes INITIAL = new Echoes(0, "");
}

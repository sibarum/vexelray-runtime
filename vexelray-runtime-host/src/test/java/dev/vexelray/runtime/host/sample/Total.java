package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.api.Bindable;
import sibarum.atchung.Topic;

/** How many lines have been stored: a bound state the counter owns (bindings plan §2.1). */
@Bindable
public record Total(int lines) {
    public static final Topic<Total> TOPIC = Topic.state(Total.class);
    public static final Total INITIAL = new Total(0);
}

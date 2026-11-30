package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.Bindable;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/** The level as the printer shows it: derived on the printer daemon, the end of the greeter's binding chain. */
@Bindable
@IntrabufMessage(name = "greeter.Progress")
public record Progress(String text) {
    public static final Topic<Progress> TOPIC = Topic.state(Progress.class);
    public static final Progress INITIAL = new Progress("[0 lines]");
}

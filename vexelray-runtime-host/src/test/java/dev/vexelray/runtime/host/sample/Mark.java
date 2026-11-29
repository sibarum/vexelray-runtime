package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.api.Bindable;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/** The level as the board shows it: derived on the board daemon from the gauge's level. */
@Bindable
@IntrabufMessage(name = "sample.Mark")
public record Mark(String text) {
    public static final Topic<Mark> TOPIC = Topic.state(Mark.class);
    public static final Mark INITIAL = new Mark("[0 lines]");
}

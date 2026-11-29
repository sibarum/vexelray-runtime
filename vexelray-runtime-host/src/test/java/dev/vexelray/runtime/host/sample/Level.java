package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.api.Bindable;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/** The total in words: derived by the gauge, read by the board daemon, so an intrabuf record. */
@Bindable
@IntrabufMessage(name = "sample.Level")
public record Level(String text) {
    public static final Topic<Level> TOPIC = Topic.state(Level.class);
    public static final Level INITIAL = new Level("0 lines");
}

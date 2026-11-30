package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/**
 * Down a child process's link (clean-slate plan R5b): its parent is closing, so the child closes in order and exits 0,
 * rather than hearing its link drop and exiting {@link Link#LOST}. The link's own message; it names the link, since a
 * parent's bus holds one for each child.
 *
 * @param runtime the link's name
 */
@IntrabufMessage(name = "vexelray.link.CloseChild")
@Stability(Stability.Level.EXPERIMENTAL)
public record CloseChild(String runtime) {

    public static final Topic<CloseChild> TOPIC = Topic.edge(CloseChild.class);
}

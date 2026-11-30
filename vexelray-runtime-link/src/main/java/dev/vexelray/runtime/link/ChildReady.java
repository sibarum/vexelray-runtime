package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/**
 * Up a child process's link (clean-slate plan R5b): the child has run its {@code started}, so its parent's
 * {@code started} may go on. The link's own message, beside what it carries; it names the link, since a parent's bus
 * holds one for each child.
 *
 * @param runtime the link's name
 */
@IntrabufMessage(name = "vexelray.link.ChildReady")
@Stability(Stability.Level.EXPERIMENTAL)
public record ChildReady(String runtime) {

    public static final Topic<ChildReady> TOPIC = Topic.edge(ChildReady.class);
}

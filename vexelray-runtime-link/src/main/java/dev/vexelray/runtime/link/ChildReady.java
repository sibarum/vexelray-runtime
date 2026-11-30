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
 * @param source  what the child was built from ({@code BuildInfo.source}, clean-slate plan Q6), {@code unknown} when its
 *                build did not run {@code vexelray-build-maven-plugin}. A child process is its parent's own binary
 *                (Q13), so the parent does not check it yet; it is here for when they can differ.
 */
@IntrabufMessage(name = "vexelray.link.ChildReady")
@Stability(Stability.Level.EXPERIMENTAL)
public record ChildReady(String runtime, String source) {

    public static final Topic<ChildReady> TOPIC = Topic.edge(ChildReady.class);
}

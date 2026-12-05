package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.api.TopicKind;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/**
 * The state of the link to a spawned runtime, on the parent's bus, one value per child (clean-slate plan §5.1, Q14;
 * the clusters plan §4.1's three states). A daemon hears it as any state: in its mailbox, in order with what the child
 * sent, so it sees the link go down before anything the child sends after.
 *
 * @param runtime the child's name, as it was spawned
 * @param state   {@code connected}, {@code disconnected} or {@code lost}
 */
@IntrabufMessage(name = "vexelray.link.LinkState")
@Stability(Stability.Level.EXPERIMENTAL)
public record LinkState(String runtime, String state) {

    /** Marked, so a daemon in another module may hear it: a class file keeps no initializer to read its kind from. */
    @TopicKind(TopicKind.Kind.KEYED_STATE)
    public static final Topic<LinkState> TOPIC = Topic.state(LinkState.class, LinkState::runtime);

    /** Traffic can flow. */
    public static final String CONNECTED = "connected";
    /** The link went quiet; the child may still be running. */
    public static final String DISCONNECTED = "disconnected";
    /** For good: the child has ended. An in-JVM child is not restarted. */
    public static final String LOST = "lost";
}

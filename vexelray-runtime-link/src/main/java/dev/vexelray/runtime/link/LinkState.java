package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.api.TopicKind;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/**
 * The state of a link, on its runtime's bus, one value per link (clean-slate plan §5.1, Q14; the clusters plan §4.1's
 * three states; Q23's ends). A daemon hears it as any state: in its mailbox, in order with what came over the link, so
 * it sees the link go down before anything sent after.
 *
 * <ul>
 *   <li>A spawned child's link is keyed by the child's name: {@code connected}, {@code disconnected}, {@code lost}.</li>
 *   <li>A peer of an accept end is keyed by {@link Peer#name}, {@code <end>-<id>}: {@code connected} once its hello is
 *       accepted, then {@code lost} when it goes, or {@code closed} when a daemon closes it
 *       ({@link PeerSender#close}) or the end closes. A lost peer is not waited
 *       for: it reconnects as a new peer, or it does not.</li>
 *   <li>A connect end is keyed by its name: {@code connecting} for each attempt, then {@code connected},
 *       {@code disconnected} when the link drops (it tries again, with backoff), {@code refused} with why when the two
 *       programs do not match (final), and {@code closed} when its runtime closes.</li>
 *   <li>A link of a connect end declared many is keyed {@code <name>-<i>}, as {@link Peer#name}. Its states are a connect
 *       end's, but it is tried again after {@code refused}.</li>
 * </ul>
 *
 * @param runtime the link's name: the child's, the peer's, or the connect end's
 * @param state   one of the states below
 * @param why     for {@code refused}, why, naming the topic; else empty
 */
@IntrabufMessage(name = "vexelray.link.LinkState")
@Stability(Stability.Level.EXPERIMENTAL)
public record LinkState(String runtime, String state, String why) {

    /** Marked, so a daemon in another module may hear it: a class file keeps no initializer to read its kind from. */
    @TopicKind(TopicKind.Kind.KEYED_STATE)
    public static final Topic<LinkState> TOPIC = Topic.state(LinkState.class, LinkState::runtime);

    /** A connect end is trying to connect. */
    public static final String CONNECTING = "connecting";
    /** Traffic can flow. */
    public static final String CONNECTED = "connected";
    /** The link went quiet; the child may still be running, and a connect end tries again. */
    public static final String DISCONNECTED = "disconnected";
    /** For good: the child has ended, or the peer has gone. An in-JVM child is not restarted. */
    public static final String LOST = "lost";
    /** The two programs do not match, as {@link #why} says: for good, but for a link of a connect end declared many. */
    public static final String REFUSED = "refused";
    /** For good: this runtime closed the link. */
    public static final String CLOSED = "closed";
}

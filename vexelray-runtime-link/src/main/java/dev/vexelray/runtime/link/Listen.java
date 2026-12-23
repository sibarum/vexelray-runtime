package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Local;
import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.api.TopicKind;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/**
 * Whether an accept end is to listen, said by a daemon of its runtime (clean-slate plan Q25, ruled A): a server that takes
 * clients only while it leads, say, so that a proxy, or a client with several addresses, finds the leader by which port
 * accepts.
 *
 * <pre>{@code
 * @Accept(name = "clients", open = false)          // on the entry: closed until told
 *
 * Replicator(Sender<Listen> listen) { ... }        // a daemon's
 * listen.send(new Listen("clients", true));
 * }</pre>
 *
 * <p>A state, one value per end: the latest wins, and saying it again does nothing.
 * <ul>
 *   <li><b>To open:</b> an end that cannot listen, its port taken, tries again until it can or is told to close.</li>
 *   <li><b>To close:</b> its address stops accepting at once. Each peer is then written what it was sent before, within
 *       {@link Acceptor#CLOSE_BOUND}, and is {@link LinkState#CLOSED}. It listens again, if told to, after that.</li>
 * </ul>
 * What the end does is on {@link Listening}. An end the runtime does not have is logged as an error.
 *
 * @param end  the accept end's name
 * @param open whether it is to listen
 */
@IntrabufMessage(name = "vexelray.link.Listen")
@Stability(Stability.Level.EXPERIMENTAL)
public record Listen(String end, boolean open) {

    /** Marked, so a daemon in another module may send it: a class file keeps no initializer to read its kind from. */
    @Local
    @TopicKind(TopicKind.Kind.KEYED_STATE)
    public static final Topic<Listen> TOPIC = Topic.state(Listen.class, Listen::end);
}

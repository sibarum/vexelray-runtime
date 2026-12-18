package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.api.TopicKind;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/**
 * Where an accept end listens, on its runtime's bus once it does (the engine's G8): the address it bound, as a peer
 * would connect to it. Given {@code tcp:<host>:0}, the end listens at a port the system picks, and this is how the
 * runtime's parts learn which, as a server that tells its clients where to find it must. One value per end.
 *
 * @param end     the accept end's name
 * @param address where it listens: {@code tcp:<host>:<port>}, {@code uds:<path>} or {@code local:<name>}
 */
@IntrabufMessage(name = "vexelray.link.Listening")
@Stability(Stability.Level.EXPERIMENTAL)
public record Listening(String end, String address) {

    /** Marked, so a daemon in another module may hear it: a class file keeps no initializer to read its kind from. */
    @TopicKind(TopicKind.Kind.KEYED_STATE)
    public static final Topic<Listening> TOPIC = Topic.state(Listening.class, Listening::end);
}

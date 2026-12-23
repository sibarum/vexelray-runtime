package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.Stability;
import dev.vexelray.runtime.api.TopicKind;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/**
 * Where an accept end listens, on its runtime's bus once it does (the engine's G8): the address it bound, as a peer
 * would connect to it. Given {@code tcp:<host>:0}, the end listens at a port the system picks, and this is how the
 * runtime's parts learn which, as a server that tells its clients where to find it must. One value per end, and a new one
 * each time a daemon opens or closes it ({@link Listen}).
 *
 * @param end     the accept end's name
 * @param address where it listens: {@code tcp:<host>:<port>}, {@code uds:<path>} or {@code local:<name>}; empty when it
 *                does not
 * @param why     what stops it listening when it was told to, and is trying; empty when it listens, or was told not to
 */
@IntrabufMessage(name = "vexelray.link.Listening")
@Stability(Stability.Level.EXPERIMENTAL)
public record Listening(String end, String address, String why) {

    /** Marked, so a daemon in another module may hear it: a class file keeps no initializer to read its kind from. */
    @TopicKind(TopicKind.Kind.KEYED_STATE)
    public static final Topic<Listening> TOPIC = Topic.state(Listening.class, Listening::end);
}

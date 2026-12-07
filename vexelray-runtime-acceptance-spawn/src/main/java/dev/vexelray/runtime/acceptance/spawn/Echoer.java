package dev.vexelray.runtime.acceptance.spawn;

import dev.vexelray.runtime.api.Daemon;
import dev.vexelray.runtime.api.Subscribe;
import dev.vexelray.runtime.link.Peer;
import dev.vexelray.runtime.link.PeerSender;

/**
 * The spawner's accept end's daemon (clean-slate plan Q23): it hears each {@link Echo} with the peer that sent it, and
 * answers that peer alone. What the accept end carries is what this says: up, what it hears with a {@code Peer}; down,
 * what its {@code PeerSender} sends.
 */
@Daemon
public final class Echoer {
    private final PeerSender<Echoed> echoed;

    public Echoer(PeerSender<Echoed> echoed) {
        this.echoed = echoed;
    }

    @Subscribe
    public void echo(Echo echo, Peer from) {
        echoed.send(from, new Echoed(echo.id(), echo.text(), from.name()));
    }
}

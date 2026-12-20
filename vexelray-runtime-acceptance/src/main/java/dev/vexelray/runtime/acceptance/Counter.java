package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.Component;
import dev.vexelray.runtime.api.Owned;
import dev.vexelray.runtime.api.Subscribe;
import sibarum.atchung.Sender;

/**
 * A component on the logic lane: counts the answers. It also owns {@link Echoes}, which only the {@link Echo} flow
 * writes: the flow's step on it runs here, on this component's lane, because this is where the state lives.
 */
@Component
public final class Counter {
    private final Sender<Tally> tally;
    private final Owned<Echoes> echoes;
    private int n;

    public Counter(Sender<Tally> tally, Owned<Echoes> echoes) {
        this.tally = tally;
        this.echoes = echoes;
    }

    @Subscribe
    public void shouted(Shouted shouted) {
        tally.send(new Tally(++n));
    }
}

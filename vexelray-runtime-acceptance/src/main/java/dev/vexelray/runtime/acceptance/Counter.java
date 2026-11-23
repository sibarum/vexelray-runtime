package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.Component;
import dev.vexelray.runtime.api.Subscribe;
import sibarum.atchung.Sender;

/** A component on the logic lane: counts the answers. */
@Component
public final class Counter {
    private final Sender<Tally> tally;
    private int n;

    public Counter(Sender<Tally> tally) {
        this.tally = tally;
    }

    @Subscribe
    public void shouted(Shouted shouted) {
        tally.send(new Tally(++n));
    }
}

package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.api.Component;
import dev.vexelray.runtime.api.Owned;
import dev.vexelray.runtime.api.Subscribe;
import sibarum.atchung.Sender;

/**
 * A component on the logic lane: counts what is stored, keeps the last shout, and owns the total, the first link of the
 * sample's binding chain (Total, then the gauge's Level, then the board's Mark).
 */
@Component
public final class Counter {
    private final Sender<Counted> counted;
    private final Owned<Total> total;
    private int n;
    private volatile String lastShout;

    public Counter(Sender<Counted> counted, Owned<Total> total) {
        this.counted = counted;
        this.total = total;
    }

    @Subscribe
    public void stored(Stored stored) {
        counted.send(new Counted(++n));
        total.set(new Total(n));
    }

    @Subscribe
    public void shouted(Shouted shouted) {
        lastShout = shouted.text();
    }

    public String lastShout() {
        return lastShout;
    }
}

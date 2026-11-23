package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.api.Component;
import dev.vexelray.runtime.api.Subscribe;
import sibarum.atchung.Sender;

/** A component on the logic lane: counts what is stored, and keeps the last shout. */
@Component
public final class Counter {
    private final Sender<Counted> counted;
    private int n;
    private volatile String lastShout;

    public Counter(Sender<Counted> counted) {
        this.counted = counted;
    }

    @Subscribe
    public void stored(Stored stored) {
        counted.send(new Counted(++n));
    }

    @Subscribe
    public void shouted(Shouted shouted) {
        lastShout = shouted.text();
    }

    public String lastShout() {
        return lastShout;
    }
}

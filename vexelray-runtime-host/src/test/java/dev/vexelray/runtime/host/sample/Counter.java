package dev.vexelray.runtime.host.sample;

import sibarum.atchung.Sender;

/** A component on the logic lane: counts what is stored, and keeps the last shout. */
public final class Counter {
    private final Sender<Counted> counted;
    private int n;
    private volatile String lastShout;

    public Counter(Sender<Counted> counted) {
        this.counted = counted;
    }

    public void stored(Stored stored) {
        counted.send(new Counted(++n));
    }

    public void shouted(Shouted shouted) {
        lastShout = shouted.text();
    }

    public String lastShout() {
        return lastShout;
    }
}

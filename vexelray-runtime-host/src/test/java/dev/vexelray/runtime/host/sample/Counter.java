package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.api.Component;
import dev.vexelray.runtime.api.Owned;
import dev.vexelray.runtime.api.Subscribe;
import sibarum.atchung.Sender;

/**
 * A component on the logic lane: counts what is stored, says what shout it heard, and owns the total, the first link of
 * the sample's binding chain (Total, then the gauge's Level, then the board's Mark).
 */
@Component
public final class Counter {
    private final Sender<Counted> counted;
    private final Sender<Heard> heard;
    private final Owned<Total> total;
    private int n;

    public Counter(Sender<Counted> counted, Sender<Heard> heard, Owned<Total> total) {
        this.counted = counted;
        this.heard = heard;
        this.total = total;
    }

    @Subscribe
    public void stored(Stored stored) {
        counted.send(new Counted(++n));
        total.set(new Total(n));
    }

    @Subscribe
    public void shouted(Shouted shouted) {
        heard.send(new Heard(shouted.text()));
    }
}

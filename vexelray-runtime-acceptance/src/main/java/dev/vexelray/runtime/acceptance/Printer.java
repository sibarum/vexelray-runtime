package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.Changed;
import dev.vexelray.runtime.api.Daemon;
import dev.vexelray.runtime.api.Derive;
import dev.vexelray.runtime.api.Live;
import dev.vexelray.runtime.api.Local;
import dev.vexelray.runtime.api.Started;
import dev.vexelray.runtime.api.Stopping;
import dev.vexelray.runtime.api.Subscribe;
import sibarum.atchung.Sender;

/**
 * A daemon: asks the shouter when it starts, and prints what comes back. At the end of the binding chain, it derives
 * its {@link Progress} from the meter's {@link Level} and prints each one its {@code @Changed} hook is handed. It
 * reads the {@link Echo} flow's {@link Echoes} and prints each count.
 */
@Daemon
public final class Printer {
    private final Shelf shelf;
    private final Greeting greeting;
    private final Sender<Shout> shout;

    public Printer(@Local Shelf shelf, @Local Greeting greeting, Sender<Shout> shout, Live<Echoes> echoes) {
        this.shelf = shelf;
        this.greeting = greeting;
        this.shout = shout;
    }

    @Started
    public void started() {
        System.out.println("shelf " + String.join(",", shelf.names()));
        System.out.println("started on " + Thread.currentThread().getName());
        shout.send(new Shout("1", greeting.text(), System.currentTimeMillis() + 5_000));
    }

    @Subscribe
    public void shouted(Shouted shouted) {
        System.out.println("shouted " + shouted.text());
    }

    @Subscribe
    public void tally(Tally tally) {
        System.out.println("tally " + tally.n());
    }

    @Derive
    static Progress progress(Level level) {
        return new Progress("[" + level.text() + "]");
    }

    @Changed
    void show(Progress now) {
        System.out.println("progress " + now.text() + " on " + Thread.currentThread().getName());
    }

    @Changed
    void echoed(Echoes now) {
        System.out.println("echoed " + now.n() + " " + now.last());
    }

    @Stopping
    public void stopping() {
        System.out.println("stopping printer");
    }
}

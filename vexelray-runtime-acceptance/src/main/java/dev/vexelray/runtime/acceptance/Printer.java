package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.Daemon;
import dev.vexelray.runtime.api.Local;
import dev.vexelray.runtime.api.Started;
import dev.vexelray.runtime.api.Stopping;
import dev.vexelray.runtime.api.Subscribe;
import sibarum.atchung.Sender;

/** A daemon: asks the shouter when it starts, and prints what comes back. */
@Daemon
public final class Printer {
    private final Shelf shelf;
    private final Greeting greeting;
    private final Sender<Shout> shout;

    public Printer(@Local Shelf shelf, @Local Greeting greeting, Sender<Shout> shout) {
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

    @Stopping
    public void stopping() {
        System.out.println("stopping printer");
    }
}

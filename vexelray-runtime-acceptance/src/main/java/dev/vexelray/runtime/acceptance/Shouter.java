package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.Job;

/** A job: shouts back what it is asked. */
@Job
public final class Shouter {
    public Shouted run(Shout shout) {
        return new Shouted(shout.id(), shout.text().toUpperCase() + "!");
    }
}

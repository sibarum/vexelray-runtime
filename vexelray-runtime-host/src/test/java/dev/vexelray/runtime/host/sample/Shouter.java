package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.api.Job;

/** A job: answers a shout. */
@Job
public final class Shouter {
    public Shouted run(Shout shout) {
        return new Shouted(shout.text().toUpperCase() + "!");
    }
}

package dev.vexelray.runtime.host.sample;

/** A job: answers a shout. */
public final class Shouter {
    public Shouted run(Shout shout) {
        return new Shouted(shout.text().toUpperCase() + "!");
    }
}

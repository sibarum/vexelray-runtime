package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.api.All;

/** The sample's recipes: what {@code @Provides} methods would be. */
public final class SampleConfig {

    public Greeting greeting(String text) {
        return new Greeting(text);
    }

    public Piece left() {
        return new Piece("left");
    }

    public Piece right() {
        return new Piece("right");
    }

    public Shelf shelf(All<Piece> pieces) {
        return Shelf.of(pieces);
    }

    public Journal journal() {
        return new Journal();
    }

    /** Only in the session mode. */
    public Banner banner(Greeting greeting) {
        return new Banner(greeting.text().toUpperCase());
    }

    /** Run for its effect. */
    public void announce(Journal journal, Greeting greeting) {
        journal.add("announce " + greeting.text());
    }
}

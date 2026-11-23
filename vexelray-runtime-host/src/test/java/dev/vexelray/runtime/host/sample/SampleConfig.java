package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.api.All;
import dev.vexelray.runtime.api.Configuration;
import dev.vexelray.runtime.api.OnMode;
import dev.vexelray.runtime.api.Provides;
import dev.vexelray.runtime.api.Setting;

/** The sample's recipes. */
@Configuration
public final class SampleConfig {

    @Provides
    public Greeting greeting(@Setting(value = "sample.greeting", def = "hello") String text) {
        return new Greeting(text);
    }

    @Provides
    public Piece left() {
        return new Piece("left");
    }

    @Provides
    public Piece right() {
        return new Piece("right");
    }

    @Provides
    public Shelf shelf(All<Piece> pieces) {
        return Shelf.of(pieces);
    }

    @Provides
    public Journal journal() {
        return new Journal();
    }

    /** Only in the session mode. */
    @Provides
    @OnMode("session")
    public Banner banner(Greeting greeting) {
        return new Banner(greeting.text().toUpperCase());
    }

    /** Run for its effect. */
    @Provides
    public void announce(Journal journal, Greeting greeting) {
        journal.add("announce " + greeting.text());
    }
}

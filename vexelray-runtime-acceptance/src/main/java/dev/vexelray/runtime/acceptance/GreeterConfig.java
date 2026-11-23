package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.All;
import dev.vexelray.runtime.api.Configuration;
import dev.vexelray.runtime.api.OnMode;
import dev.vexelray.runtime.api.Provides;
import dev.vexelray.runtime.api.Setting;

/** The greeter's recipes. */
@Configuration
public final class GreeterConfig {

    @Provides
    public Greeting greeting(@Setting(value = "greeter.greeting", def = "hello") String text) {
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
    public JournalFile journal(@Setting(value = "greeter.journal", def = "greeter.journal") String path) {
        return new JournalFile(java.nio.file.Path.of(path));
    }

    @Provides
    @OnMode("session")
    public Banner banner(Greeting greeting) {
        return new Banner(greeting.text().toUpperCase());
    }

    /** Run for its effect, and only where there is a banner. */
    @Provides
    public void announce(Banner banner) {
        System.out.println("banner " + banner.text());
    }
}

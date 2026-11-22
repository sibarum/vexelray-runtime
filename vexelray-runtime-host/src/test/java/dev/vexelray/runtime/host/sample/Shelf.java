package dev.vexelray.runtime.host.sample;

import dev.vexelray.runtime.api.All;

import java.util.List;

/** What holds the pieces. */
public record Shelf(List<String> names) {
    public static Shelf of(All<Piece> pieces) {
        return new Shelf(pieces.list().stream().map(Piece::name).toList());
    }
}

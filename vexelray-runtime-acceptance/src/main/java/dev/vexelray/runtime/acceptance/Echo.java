package dev.vexelray.runtime.acceptance;

import dev.vexelray.runtime.api.Flow;
import dev.vexelray.runtime.api.Flows;
import java.time.Duration;

/**
 * The greeter's flow (flows plan F2): each line a client writes is shouted back by the {@link Shouter} job and
 * counted into {@link Echoes}, where the counter owns it. Written in one place; the processor reads it and writes the
 * coordinator, the steps' topics and their mailboxes on the job and the counter. The job's reply goes on the flow's
 * own topic, so the printer and the counter, which hear the shouter's own, never hear it.
 */
@Flows
public final class Echo {

    private Echo() {
    }

    static Flow echo() {
        return Flow.on(Line.class)
                .then(Line.class, Flow.decide(Echo::shout))                       // the logic lane
                .then(Shout.class, Flow.work(Shouter.class))                      // the job lane
                .within(Duration.ofSeconds(5))
                .then(Shouted.class, Flow.mutate(Echoes.class, Echo::count))      // the counter's lane
                .queue(8);
    }

    static Shout shout(Line line) {
        return new Shout("echo-" + line.id(), line.text(), Long.MAX_VALUE);
    }

    static Echoes count(Echoes before, Shouted shouted) {
        return new Echoes(before.n() + 1, shouted.text());
    }
}

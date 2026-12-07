package dev.vexelray.runtime.acceptance.spawn;

import dev.vexelray.runtime.acceptance.Line;
import dev.vexelray.runtime.acceptance.Progress;
import dev.vexelray.runtime.api.Daemon;
import dev.vexelray.runtime.api.Started;
import dev.vexelray.runtime.api.Subscribe;
import sibarum.atchung.Sender;

/**
 * Sends the greeter's journal two lines once started, down the link, and prints the greeter's progress as it comes up:
 * what the link carries, derived from both runtimes' ends (Q7), with nothing listed by hand. And sends an {@link Echo}
 * up the spawner's connect end, printing the {@link Echoed} that comes back down (Q23).
 */
@Daemon
public final class Feeder {
    private final Sender<Line> lines;
    private final Sender<Echo> echoes;

    public Feeder(Sender<Line> lines, Sender<Echo> echoes) {
        this.lines = lines;
        this.echoes = echoes;
    }

    @Started
    public void feed() {
        lines.send(new Line("spawner-1", "from the spawner"));
        lines.send(new Line("spawner-2", "and again"));
        echoes.send(new Echo("echo-1", "hello, peer"));
        System.out.println("fed on " + Thread.currentThread().getName() + " in " + ProcessHandle.current().pid());
    }

    @Subscribe
    public void progress(Progress progress) {
        System.out.println("spawner heard " + progress.text() + " on " + Thread.currentThread().getName());
    }

    @Subscribe
    public void echoed(Echoed echoed) {
        System.out.println("spawner heard its echo '" + echoed.text() + "' as " + echoed.peer());
    }
}

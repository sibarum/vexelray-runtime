package dev.vexelray.runtime.link;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/** Where the runtimes {@link SpawnTest} compiles say what they heard: a class both they and the test can see. */
public final class Heard {

    /** Each line a compiled part says, in order. */
    public static final BlockingQueue<String> LINES = new LinkedBlockingQueue<>();

    private Heard() {
    }

    /** Called from a compiled part. */
    public static void say(String line) {
        LINES.add(line);
    }
}

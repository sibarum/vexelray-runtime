package dev.vexelray.runtime.link;

import dev.vexelray.runtime.core.Wiring;
import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A daemon hands a job a handle it owns (the knowledge engine's G7): the request goes on a {@code @Local} topic, which
 * never crosses a link, so it need not be an intrabuf record, and the handle in it is one its library vouches for
 * ({@link LanesVouch}). The job does the slow work on the job pool, and the daemon hears its reply in its mailbox.
 */
final class LocalJobTest {

    /** A handle: mutable, so a declaration cannot prove it shareable, and vouched for by {@link LanesVouch}. */
    static final String HANDLE = """
            package app.lanes;
            public final class Handle {
                private int n;
                public int add(int k) {
                    n += k;
                    return n;
                }
            }
            """;

    static final String RUN = """
            package app.lanes;
            import sibarum.atchung.*;
            import dev.vexelray.runtime.api.*;
            public record Run(long id, Handle handle, int k) {
                @Local public static final Topic<Run> TOPIC = Topic.edge(Run.class);
            }
            """;

    static final String RAN = """
            package app.lanes;
            import sibarum.atchung.*;
            import dev.vexelray.runtime.api.*;
            public record Ran(long id, int n, String thread) {
                @Local public static final Topic<Ran> TOPIC = Topic.edge(Ran.class);
            }
            """;

    static final String JOB = """
            package app.lanes;
            import dev.vexelray.runtime.api.*;
            @Job
            public final class Adder {
                public Ran run(Run r) {
                    return new Ran(r.id(), r.handle().add(r.k()), Thread.currentThread().getName());
                }
            }
            """;

    static final String OWNER = """
            package app.lanes;
            import dev.vexelray.runtime.api.*;
            import sibarum.atchung.*;
            @Daemon
            public final class Owner {
                private final Sender<Run> runs;
                private final Handle handle = new Handle();
                public Owner(Sender<Run> runs) {
                    this.runs = runs;
                }
                @Started
                public void start() {
                    runs.send(new Run(1, handle, 5));
                }
                @Subscribe
                public void ran(Ran r) {
                    dev.vexelray.runtime.link.Heard.say(r.id() + " " + r.n() + " "
                            + !r.thread().equals(Thread.currentThread().getName()));
                    if (r.id() < 3) {
                        runs.send(new Run(r.id() + 1, handle, 5));
                    }
                }
            }
            """;

    static final String ENTRY = """
            package app.lanes;
            import dev.vexelray.runtime.api.*;
            @VexelRuntime(name = "lanes")
            public final class Lanes {
            }
            """;

    @TempDir
    Path dir;

    @BeforeEach
    void clear() {
        Heard.LINES.clear();
    }

    private Compiled compile(String... sources) {
        return Compilation.of(sources).in(dir).run();
    }

    @Test
    void aDaemonHandsAJobAHandleItsLibraryVouchesFor() throws Exception {
        Compiled c = compile(HANDLE, RUN, RAN, JOB, OWNER, ENTRY);
        assertTrue(c.ok(), c.toString());
        try (URLClassLoader loader = new URLClassLoader(new URL[]{c.classes().toUri().toURL()},
                LocalJobTest.class.getClassLoader());
             Runtimes.Running r = Runtimes.of((Wiring) loader.loadClass("app.lanes.LanesWiring").getConstructor()
                     .newInstance()).launch()) {
            assertTrue(r.started());
            for (String want : new String[]{"1 5 true", "2 10 true", "3 15 true"}) {
                assertEquals(want, Heard.LINES.poll(10, TimeUnit.SECONDS),
                        "each reply in turn, the handle's sum, worked on another thread than the daemon's");
            }
            assertEquals(0, r.stop());
        }
    }

    @Test
    void aHandleNobodyVouchesForIsRefused() {
        Compiled c = compile(HANDLE.replace("class Handle", "class Other"), RUN.replace("Handle", "Other"), RAN,
                JOB, OWNER.replace("Handle", "Other"), ENTRY);
        c.errorAt("on a @Local topic, so it never crosses a link, but it crosses a lane",
                "public Owner(Sender<Run> runs) {");
    }

    @Test
    void offALocalTopicADaemonsPayloadIsStillAnIntrabufRecord() {
        Compiled c = compile(HANDLE, RUN.replace("@Local ", ""), RAN, JOB, OWNER, ENTRY);
        c.errorAt("@Daemon Owner sends Run, which is not an intrabuf record", "public Owner(Sender<Run> runs) {");
    }
}

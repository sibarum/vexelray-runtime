// Copied from vexelray-framework 3aded73:vexelray-framework-processor/src/test/java/dev/vexelray/framework/processor/VexelProcessorTest.java
// Departs: the T4.5 ("what a ledger's steps send is declared") and T5.8 ("a delivery never blocks") sections only, on
// -testing's Compilation; the bus-graph assertion, the view's delivery and the template's controller are the GUI's.
package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.Diagnostic;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BodyCheck}'s rules for a ledger's steps' sends (T4.5) and a component's deliveries (T5.8), as the framework's
 * processor tests held them.
 */
final class LedgerAndDeliveryTest {

    @TempDir
    Path out;

    static final String IMPORTS = "package app;\nimport dev.vexelray.runtime.api.*;\n";

    static final String PING = IMPORTS + """
            public record Ping(String a) {
                public static final sibarum.atchung.Topic<Ping> TOPIC = sibarum.atchung.Topic.edge(Ping.class);
            }
            """;
    static final String PONG = IMPORTS + """
            public record Pong(String a) {
                public static final sibarum.atchung.Topic<Pong> TOPIC = sibarum.atchung.Topic.edge(Pong.class);
            }
            """;
    static final String DING = IMPORTS + """
            public record Ding(String a) {
                public static final sibarum.atchung.Topic<Ding> TOPIC = sibarum.atchung.Topic.edge(Ding.class);
            }
            """;

    Compiled compile(String... classes) {
        return Compilation.of(classes).processors(new RuntimeProcessor()).in(out).run();
    }

    /** The errors' messages. */
    static List<String> errors(Compiled c) {
        return c.errors().stream().map(d -> d.getMessage(Locale.ROOT)).toList();
    }

    static List<String> t45Warnings(Compiled c) {
        return c.diagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.WARNING
                || d.getKind() == Diagnostic.Kind.MANDATORY_WARNING).map(d -> d.getMessage(Locale.ROOT))
                .filter(m -> m.startsWith("T4.5")).toList();
    }

    /** Exactly one error, and it says {@code fragment}. */
    static void onlyError(Compiled c, String fragment) {
        List<String> errors = errors(c);
        assertEquals(1, errors.size(), c.toString());
        assertTrue(errors.get(0).contains(fragment), errors.get(0));
    }

    // --- T4.5: what a ledger's steps send is declared ------------------------------------------------------------

    /** A component on a ledger, declared with {@code annotations}, whose one step runs {@code body} then answers. */
    static String counter(String annotations, String params, String body) {
        return IMPORTS + annotations + """

                public final class Counter {
                    public Counter(sibarum.atchung.Inbox inbox%s) {
                        sibarum.atchung.Ledger.Builder<String> b = sibarum.atchung.Ledger.of("");
                        sibarum.atchung.Step<String, Ping> ping = b.step("ping", Counter::ping);
                        b.on(Ping.TOPIC, ping);
                        b.build(inbox, "counter", 16);
                    }
                    private static String ping(String s, Ping p, sibarum.atchung.Out out) {
                        %s
                        return s;
                    }
                    private static void tell(sibarum.atchung.Out out, String what) {
                        out.send(Ding.TOPIC, new Ding(what));
                    }
                }
                """.formatted(params, body);
    }

    @Test
    void aStepsSendOnAChannelItsComponentDoesNotPublishIsAnError() {
        onlyError(compile(PING, PONG, DING, counter("@Component @Hears(Ping.class) @Publishes(Pong.class)", "",
                        "out.send(Pong.TOPIC, new Pong(p.a())); out.send(Ding.TOPIC, new Ding(p.a()));")),
                "T4.5: step 'ping' sends Ding, and Counter does not list it in @Publishes, so the message graph is"
                        + " missing the send: add Ding.class to @Publishes on Counter");
    }

    /** A component that lists nothing is held to an empty list: the fix is the same annotation, written. */
    @Test
    void aComponentWithNoPublishesAtAllIsToldToListWhatItsStepSends() {
        onlyError(compile(PING, PONG, DING, counter("@Component @Hears(Ping.class)", "",
                "out.send(Pong.TOPIC, new Pong(p.a()));")), "add Pong.class to @Publishes on Counter");
    }

    /** Every send a step makes is declared, and nothing is warned: each payload listed is one a step sends. */
    @Test
    void aStepsDeclaredSendsCompile() {
        Compiled c = compile(PING, PONG, DING, counter("@Component @Hears(Ping.class) @Publishes({Pong.class,"
                + " Ding.class})", "", "out.send(Pong.TOPIC, new Pong(p.a())); tell(out, p.a());"));
        assertEquals(List.of(), errors(c));
        assertEquals(List.of(), t45Warnings(c));
    }

    /** A send in a helper the step calls is the step's; a helper two steps reach is reported once. */
    @Test
    void aSendInAHelperIsTheStepsAndIsReportedOnce() {
        String twoSteps = counter("@Component @Hears(Ping.class) @Publishes(Pong.class)", "", "tell(out, p.a());")
                .replace("b.on(Ping.TOPIC, ping);", "b.on(Ping.TOPIC, ping); b.step(\"again\", Counter::ping);");
        onlyError(compile(PING, PONG, DING, twoSteps), "T4.5: step 'ping' sends Ding");
    }

    /** {@code @Publishes} on the step's own method is drawn as the component's send, so it declares it. */
    @Test
    void publishesOnTheStepsMethodDeclaresItsSend() {
        String annotated = counter("@Component @Hears(Ping.class)", "", "out.send(Pong.TOPIC, new Pong(p.a()));")
                .replace("private static String ping(", "@Publishes(Pong.class) private static String ping(");
        assertEquals(List.of(), errors(compile(PING, PONG, DING, annotated)));
    }

    /** A ledger in a class that is no part and lists nothing is a test's or a library's: no graph draws its sends. */
    @Test
    void aStepOutsideAnyPartIsNotHeldToAList() {
        assertEquals(List.of(), errors(compile(PING, PONG, IMPORTS + """
                public final class Harness {
                    static sibarum.atchung.Ledger.Builder<String> steps() {
                        sibarum.atchung.Ledger.Builder<String> b = sibarum.atchung.Ledger.of("");
                        b.step("ping", (String s, Ping p, sibarum.atchung.Out out) -> {
                            out.send(Pong.TOPIC, new Pong(p.a()));
                            return s;
                        });
                        return b;
                    }
                }
                """)));
    }

    /** A send through a {@code Topic<E>} names no one channel, so it is not refused, and no payload is called unsent. */
    @Test
    void aSendWhosePayloadCannotBeNamedIsLetThrough() {
        String generic = counter("@Component @Hears(Ping.class) @Publishes({Pong.class, Ding.class})", "",
                "relay(out, Pong.TOPIC, new Pong(p.a()));").replace("private static void tell(", """
                private static <E> void relay(sibarum.atchung.Out out, sibarum.atchung.Topic<E> topic, E e) {
                        out.send(topic, e);
                    }
                    private static void tell(""");
        Compiled c = compile(PING, PONG, DING, generic);
        assertEquals(List.of(), errors(c));
        assertEquals(List.of(), t45Warnings(c));
    }

    /** The converse: a payload listed that no step sends, when its steps are all it can send with. A warning. */
    @Test
    void aListedPayloadNoStepSendsIsWarnedOf() {
        Compiled c = compile(PING, PONG, DING, counter(
                "@Component @Hears(Ping.class) @Publishes({Pong.class, Ding.class})", "",
                "out.send(Pong.TOPIC, new Pong(p.a()));"));
        assertEquals(List.of(), errors(c));
        assertEquals(List.of("T4.5: @Publishes on Counter lists Ding, and no step of Counter sends it, and nothing"
                + " else of it can, so the graph draws a send that never happens: take Ding out of @Publishes, or send"
                + " it from the step that should"), t45Warnings(c));
    }

    /** Whatever else could send for the component keeps the converse quiet: it is said only when it is certain. */
    @Test
    void theConverseIsNotSaidWhereSomethingElseMaySend() {
        String unsent = "@Component @Hears(Ping.class) @Publishes({Pong.class, Ding.class})";
        String sendsPong = "out.send(Pong.TOPIC, new Pong(p.a()));";
        // A sender of the payload sends it.
        Compiled c = compile(PING, PONG, DING, counter(unsent, ", sibarum.atchung.Sender<Ding> dings", sendsPong));
        assertEquals(List.of(), errors(c));
        assertEquals(List.of(), t45Warnings(c));
        // The inbox makes a sender of its own.
        c = compile(PING, PONG, DING, counter(unsent, "", sendsPong).replace("b.build(inbox, \"counter\", 16);",
                "b.build(inbox, \"counter\", 16); inbox.sender(Ding.TOPIC);"));
        assertEquals(List.of(), t45Warnings(c));
        // The Out goes to code that is not read.
        c = compile(PING, PONG, DING, counter(unsent, "",
                sendsPong + " java.util.function.Consumer<sibarum.atchung.Out> k = o -> {}; k.accept(out);"));
        assertEquals(List.of(), t45Warnings(c));
        // The builder goes where more steps may be declared on it.
        c = compile(PING, PONG, DING, counter(unsent, "", sendsPong)
                .replace("b.on(Ping.TOPIC, ping);", "b.on(Ping.TOPIC, ping); more(b);")
                .replace("private static void tell(",
                        "private static void more(sibarum.atchung.Ledger.Builder<String> b) {}\n"
                                + "    private static void tell("));
        assertEquals(List.of(), t45Warnings(c));
    }

    // --- T5.8: a delivery never blocks -------------------------------------------------------------------------

    static final String OPENED = IMPORTS + """
            public record Opened(String path) {
                public static final sibarum.atchung.Topic<Opened> TOPIC = sibarum.atchung.Topic.edge(Opened.class);
            }
            """;

    /** A component hearing {@code Opened}, whose delivery's body is {@code body}, beside the class members {@code more}. */
    static String loader(String body, String more) {
        return IMPORTS + """
                @Component
                public final class Loader {
                    private String text = "";
                    public Loader() {}
                    @Subscribe public void open(Opened m) {
                        %s
                    }
                    %s
                }
                """.formatted(body, more);
    }

    @Test
    void aComponentsDeliveryThatReadsAFileIsRefused() {
        onlyError(compile(OPENED, loader("""
                try {
                    text = java.nio.file.Files.readString(java.nio.file.Path.of(m.path()));
                } catch (java.io.IOException e) {
                    text = "";
                }
                """, "")), "@Subscribe Loader.open calls Files.readString, which does I/O. A component's delivery never"
                + " blocks, never sleeps and never waits for a reply (docs/threading.md T5.8): make it a @Job");
    }

    @Test
    void aComponentsDeliveryThatSleepsOrWaitsOnAFutureIsRefused() {
        onlyError(compile(OPENED, loader("""
                try { Thread.sleep(10); } catch (InterruptedException e) { text = ""; }
                """, "")), "@Subscribe Loader.open calls Thread.sleep, which blocks its thread");
        onlyError(compile(OPENED, loader("""
                try {
                    text = java.util.concurrent.CompletableFuture.supplyAsync(() -> "x").get();
                } catch (Exception e) {
                    text = "";
                }
                """, "")), "@Subscribe Loader.open calls CompletableFuture.get, which blocks its thread");
    }

    @Test
    void aDeliveryIsReadThroughItsHelpersToTheCallThatBlocks() {
        // A private helper, then a final class's method, then a record's constructor: each certainly runs what is read.
        onlyError(compile(OPENED, loader("text = read(m.path());", """
                private static String read(String path) { return Disk.slurp(path); }
                """), IMPORTS + """
                public final class Disk {
                    public static String slurp(String path) { return new Slurped(path).text(); }
                }
                """, IMPORTS + """
                public record Slurped(String text) {
                    public Slurped {
                        try {
                            text = java.nio.file.Files.readString(java.nio.file.Path.of(text));
                        } catch (java.io.IOException e) {
                            text = "";
                        }
                    }
                }
                """), "@Subscribe Loader.open calls Files.readString, which does I/O");
    }

    /**
     * What it cannot be sure of, it lets through: a call an override may replace, work handed to another thread, a
     * lambda that may run later, a lock that may never be contended, and a thread started.
     */
    @Test
    void aDeliveryIsNotRefusedForWhatTheCheckCannotBeSureBlocks() {
        assertEquals(List.of(), errors(compile(OPENED, loader("""
                java.util.function.Supplier<String> source = () -> slurp("x");
                text = new Store().load(m.path()) + source.get();
                new Thread(() -> slurp(m.path())).start();
                java.util.Optional.of(m.path()).map(Loader::slurp);
                synchronized (this) { text = text.trim(); }
                java.util.concurrent.locks.Lock lock = new java.util.concurrent.locks.ReentrantLock();
                lock.lock();
                lock.unlock();
                """, """
                static String slurp(String path) {
                    try {
                        return java.nio.file.Files.readString(java.nio.file.Path.of(path));
                    } catch (java.io.IOException e) {
                        return "";
                    }
                }
                """), IMPORTS + """
                public class Store {
                    public String load(String path) { return path; }
                }
                """, IMPORTS + """
                public final class Disk extends Store {
                    @Override public String load(String path) { return Loader.slurp(path); }
                }
                """)));
    }

    /** A daemon's delivery is where blocking work belongs: it is not held to T5.8. */
    @Test
    void aDaemonsDeliveryMayBlock() {
        Compiled c = compile(OPENED.replace("String path", "@IdempotencyKey String path")
                        .replace("public record", "@sibarum.intrabuf.annotation.IntrabufMessage(name = \"app.Opened\")"
                                + " public record"),
                IMPORTS + """
                @Daemon
                public final class Reader {
                    public Reader() {}
                    @Subscribe public void open(Opened m) {
                        try { Thread.sleep(1); } catch (InterruptedException e) { }
                    }
                }
                """);
        assertEquals(List.of(), errors(c));
    }

    /**
     * What {@code @Publishes} lists is the component's send, as a sender's is: on its runtime's {@code @Surface} for a
     * parent compiled elsewhere, and a payload with no channel is T4.1 here as anywhere.
     */
    @Test
    void whatPublishesListsIsOnTheSurfaceAndNeedsItsChannel() throws java.io.IOException {
        String entry = IMPORTS + "@VexelRuntime(name = \"app\")\npublic final class App {}\n";
        Compiled c = compile(entry, PING, PONG, DING, counter("@Component @Hears(Ping.class) @Publishes({Pong.class,"
                + " Ding.class})", "", "out.send(Pong.TOPIC, new Pong(p.a())); tell(out, p.a());"));
        assertEquals(List.of(), errors(c));
        String wiring = java.nio.file.Files.readString(c.generated().resolve("app/AppWiring.java"));
        String surface = wiring.substring(wiring.indexOf("sends = {"), wiring.indexOf("hears = {"));
        assertTrue(surface.contains("app.Pong.class") && surface.contains("app.Ding.class"), surface);
        String bare = IMPORTS + "public record Bare(String a) {}\n";
        Compiled missing = compile(entry, PING, PONG, DING, bare, counter("@Component @Hears(Ping.class)"
                + " @Publishes({Pong.class, Ding.class, Bare.class})", "",
                "out.send(Pong.TOPIC, new Pong(p.a())); tell(out, p.a());"));
        assertTrue(errors(missing).stream().anyMatch(e -> e.startsWith("T4.1: @Publishes on Counter lists Bare, and no"
                + " channel of it is declared")), missing.toString());
    }
}

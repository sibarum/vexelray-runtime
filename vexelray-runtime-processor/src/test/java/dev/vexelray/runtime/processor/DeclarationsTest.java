package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.testing.Compilation;
import dev.vexelray.runtime.testing.Compilation.Compiled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Declarations}: the shape checks copied from the framework's, each refused at its element, and the shapes the
 * runtime allows that the framework did not (a daemon's {@code @Subscribe}, a {@code @Setting} on a daemon).
 */
final class DeclarationsTest {

    @TempDir
    Path out;

    static final String IMPORTS = "package app;\nimport dev.vexelray.runtime.api.*;\nimport sibarum.atchung.*;\n";

    static final String PING = IMPORTS + "public record Ping(String a) {\n"
            + "    public static final Topic<Ping> TOPIC = Topic.edge(Ping.class);\n}\n";

    Compiled compile(String... classes) {
        return Compilation.of(classes).processors(new RuntimeProcessor()).in(out).run();
    }

    // --- one kind per class ------------------------------------------------------------------------------------

    @Test
    void aComponentThatIsAlsoAViewIsRefused() {
        compile(IMPORTS + "@Component @View\npublic final class Both {\n    public Both() {}\n}\n")
                .errorAt("Both is both a @Component and a @View", "public final class Both");
    }

    @Test
    void aDaemonThatIsAlsoAJobIsRefused() {
        compile(PING, IMPORTS + "@Daemon @Job\npublic final class Twice {\n    public Twice() {}\n"
                + "    public void run(Ping p) {}\n}\n")
                .errorAt("@Daemon Twice is also @Job", "public final class Twice");
    }

    // --- components ----------------------------------------------------------------------------------------------

    @Test
    void aComponentThatIsARecordIsRefused() {
        compile(IMPORTS + "@Component\npublic record Value(int n) {}\n")
                .errorAt("@Component Value is a record", "public record Value");
    }

    @Test
    void anAbstractComponentIsRefused() {
        compile(IMPORTS + "@Component\npublic abstract class Half {\n    public Half() {}\n}\n")
                .errorAt("@Component Half is abstract", "public abstract class Half");
    }

    @Test
    void aReservedOrMalformedLaneIsRefused() {
        compile(IMPORTS + "@Component(lane = \"logic\")\npublic final class Busy {\n    public Busy() {}\n}\n")
                .errorAt("has the lane \"logic\", which is the runtime's own", "public final class Busy");
        compile(IMPORTS + "@Component(lane = \"1st\")\npublic final class Odd {\n    public Odd() {}\n}\n")
                .errorAt("has the lane \"1st\", which is not a name", "public final class Odd");
    }

    @Test
    void aJobOnTheJobLanesNameIsRefused() {
        compile(PING, IMPORTS + "@Job(lane = \"job\")\npublic final class Read {\n    public Read() {}\n"
                + "    public void run(Ping p) {}\n}\n")
                .errorAt("@Job Read has the lane \"job\", which is the runtime's own", "public final class Read");
    }

    @Test
    void aComponentFieldThatAsksForSynchronisationIsRefused() {
        compile(IMPORTS + "@Component\npublic final class Count {\n"
                + "    private final java.util.concurrent.atomic.AtomicInteger n = null;\n    public Count() {}\n}\n")
                .errorAt("T2.7: Count's field n is a AtomicInteger, from java.util.concurrent", "AtomicInteger n");
    }

    // --- providers and configurations ------------------------------------------------------------------------

    @Test
    void aProviderOutsideAConfigurationOrPrivateIsRefused() {
        Compiled c = compile(IMPORTS + "public final class Loose {\n"
                + "    @Provides public String name() { return \"x\"; }\n}\n");
        c.errorAt("@Provides Loose.name is not inside a @Configuration class", "public String name()");
        c = compile(IMPORTS + "@Configuration\npublic final class Config {\n"
                + "    @Provides private String name() { return \"x\"; }\n}\n");
        c.errorAt("@Provides Config.name is private", "private String name()");
    }

    @Test
    void aDefaultThatIsNoProviderIsRefused() {
        compile(IMPORTS + "@Configuration\npublic final class Config {\n"
                + "    @Default public String name() { return \"x\"; }\n}\n")
                .errorAt("@Default on Config.name, which is not a @Provides method", "public String name()");
    }

    @Test
    void aConfigurationListingTheWrongKindIsTold() {
        compile(PING, IMPORTS + "@Job\npublic final class Read {\n    public Read() {}\n    public void run(Ping p) {}\n}\n",
                IMPORTS + "@Configuration(components = Read.class)\npublic final class Config {}\n")
                .errorAt("lists Read among its components, and it is not a @Component. It is a @Job: list it under"
                        + " jobs", "public final class Config");
    }

    // --- settings ----------------------------------------------------------------------------------------------

    @Test
    void aSettingWithADefaultThatDoesNotParseIsRefused() {
        compile(IMPORTS + "@Configuration\npublic final class Config {\n"
                + "    @Provides public String size(@Setting(value = \"app.size\", def = \"big\") int size) {"
                + " return \"\" + size; }\n}\n")
                .errorAt("@Setting(\"app.size\") size has def = \"big\", which is not an int", "int size");
    }

    @Test
    void aSettingOfATypeWithNoAccessorIsRefused() {
        compile(IMPORTS + "@Configuration\npublic final class Config {\n"
                + "    @Provides public String when(@Setting(\"app.when\") java.time.Instant when) {"
                + " return \"\" + when; }\n}\n")
                .errorAt("is a java.time.Instant, and the settings have no accessor for one", "Instant when");
    }

    @Test
    void aSettingOnADaemonsConstructorIsSupplied() {
        Compiled c = compile(IMPORTS + "@Daemon\npublic final class Store {\n"
                + "    public Store(@Setting(\"store.dir\") String dir) {}\n}\n");
        assertTrue(c.errors().stream().noneMatch(e -> e.getMessage(null).contains("@Setting")), c.toString());
    }

    // --- @Subscribe --------------------------------------------------------------------------------------------

    @Test
    void aSubscribeThatReturnsAValueOrThrowsIsRefused() {
        compile(PING, IMPORTS + "@Component\npublic final class Hears {\n    public Hears() {}\n"
                + "    @Subscribe public String ping(Ping p) { return p.a(); }\n}\n")
                .errorAt("@Subscribe Hears.ping returns a value", "public String ping");
        compile(PING, IMPORTS + "@Component\npublic final class Hears {\n    public Hears() {}\n"
                + "    @Subscribe public void ping(Ping p) throws java.io.IOException {}\n}\n")
                .errorAt("@Subscribe Hears.ping declares java.io.IOException", "public void ping");
    }

    @Test
    void aSubscribeOnAPlainClassIsRefused() {
        compile(PING, IMPORTS + "public final class Nobody {\n    @Subscribe public void ping(Ping p) {}\n}\n")
                .errorAt("@Subscribe Nobody.ping is not on a @Component, a @View or a @Daemon", "public void ping");
    }

    @Test
    void aDaemonsSubscribeTakingSupersededIsItsShape() {
        Compiled c = compile(PING.replace("String a", "@IdempotencyKey String a").replace("public record",
                        "@sibarum.intrabuf.annotation.IntrabufMessage(name = \"app.Ping\") public record"),
                IMPORTS + "@Daemon\npublic final class Store {\n    public Store() {}\n"
                        + "    @Subscribe public void ping(Ping p, Superseded superseded) {}\n}\n");
        assertTrue(c.ok(), c.toString());
    }

    @Test
    void aComponentsSubscribeTakingSupersededIsRefused() {
        compile(PING, IMPORTS + "@Component\npublic final class Hears {\n    public Hears() {}\n"
                + "    @Subscribe public void ping(Ping p, Superseded s) {}\n}\n")
                .errorAt("@Subscribe Hears.ping() takes a Superseded, which is a daemon's", "public void ping");
    }

    // --- jobs and sources --------------------------------------------------------------------------------------

    @Test
    void aJobThatIsNotFinalOrHoldsAMutableFieldIsRefused() {
        compile(PING, IMPORTS + "@Job\npublic class Read {\n    public Read() {}\n    public void run(Ping p) {}\n}\n")
                .errorAt("@Job Read is not final", "public class Read");
        compile(PING, IMPORTS + "@Job\npublic final class Read {\n    private int count;\n    public Read() {}\n"
                + "    public void run(Ping p) {}\n}\n")
                .errorAt("@Job Read has the field count, which is not final", "private int count");
    }

    @Test
    void aJobWhoseRequestCannotCrossIsRefused() {
        compile(IMPORTS + "public record Bytes(byte[] data) {\n"
                        + "    public static final Topic<Bytes> TOPIC = Topic.edge(Bytes.class);\n}\n",
                IMPORTS + "@Job\npublic final class Read {\n    public Read() {}\n    public void run(Bytes b) {}\n}\n")
                .errorAt("T2.4: Read.run's request is app.Bytes, and it cannot cross a lane as itself: Bytes.data:"
                        + " byte[] is an array", "public void run(Bytes b)");
    }

    @Test
    void aSourceWhoseRunReturnsNothingIsRefused() {
        compile(PING, IMPORTS + "@Source\npublic final class Feed {\n    public Feed() {}\n"
                + "    public void run(Ping p) {}\n}\n")
                .errorAt("Feed.run returns nothing. A source's run returns why it ended", "public void run(Ping p)");
    }
}

package dev.vexelray.runtime.model;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static dev.vexelray.runtime.model.ModelTest.bindingDaemon;
import static dev.vexelray.runtime.model.ModelTest.component;
import static dev.vexelray.runtime.model.ModelTest.daemon;
import static dev.vexelray.runtime.model.ModelTest.error;
import static dev.vexelray.runtime.model.ModelTest.model;
import static dev.vexelray.runtime.model.ModelTest.p;
import static dev.vexelray.runtime.model.ModelTest.sender;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a link carries (clean-slate plan Q7, ruled 2026-11-29), on hand-built models: derived from both runtimes' ends,
 * kept home by {@code @Local}, and refused where it would make the program depend on where a runtime runs.
 */
final class LinkModelTest {

    static final Type PING = Type.of("app.Ping");
    static final Type PONG = Type.of("app.Pong");
    static final Type TICK = Type.of("app.Tick");
    static final Type DOC = Type.of("app.Doc");
    static final Type ASK = Type.of("app.Ask");
    static final Type ASKER = Type.of("app.Asker");
    static final Type WORKER = Type.of("app.worker.Worker");

    static final Map<Type, String> CODECS = Map.of(PING, "app.PingIntrabuf.CODEC", PONG, "app.PongIntrabuf.CODEC",
            TICK, "app.TickIntrabuf.CODEC", DOC, "app.DocIntrabuf.CODEC", ASK, "app.AskIntrabuf.CODEC");

    /** Ping, Pong, Tick and Ask as edges, Doc as a state, all wire records a daemon may hear. */
    static Model.Builder parent() {
        Model.Builder b = model();
        for (Type t : List.of(PING, PONG, TICK, ASK)) {
            b.channel(Channel.edge(t, t.name() + ".TOPIC")).value(Value.wire(t, true, true));
        }
        return b.channel(Channel.state(DOC, "app.Doc.TOPIC")).value(Value.wire(DOC, false, false));
    }

    /** The asker: sends Ping, hears Pong. */
    static Part.Daemon asker() {
        return daemon(ASKER, List.of(Mailbox.of("pong", PONG)), p("pings", sender(PING)));
    }

    static Model.Spawn worker(List<Type> sends, List<Type> hears) {
        return Model.Spawn.of(WORKER, "app.worker.WorkerWiring", new Surface("worker", sends, hears), CODECS);
    }

    static List<String> notes(Model.Outcome out) {
        return out.notes().stream().map(Problem::message).toList();
    }

    @Test
    void whatOneSendsAndTheOtherHearsCrossesAndNothingElse() {
        Model model = parent().part(asker()).spawn(worker(List.of(PONG, TICK), List.of(PING, TICK))).build();
        Model.Outcome out = model.check();
        assertFalse(out.failed(), out.problems().toString());
        assertTrue(notes(out).contains("@Spawn worker carries down Ping, and up Pong"), notes(out).toString());
        Surface own = Surface.of("parent", model);
        assertEquals(List.of(PING), own.sends());
        assertEquals(List.of(PONG), own.hears());
        assertEquals(List.of(PING), own.carried(worker(List.of(PONG, TICK), List.of(PING, TICK)).surface()));
    }

    @Test
    void aStateWrittenOnBothSidesOfALinkIsRefused() {
        Model.Outcome out = parent().part(bindingDaemon(ASKER, Bound.owns(DOC)))
                .spawn(worker(List.of(DOC), List.of(DOC))).build().check();
        error(out, "Doc is written here and in worker, and @Spawn worker carries it across. A state has one owner"
                + " across a link");
    }

    @Test
    void anEdgeSentAndHeardOnBothSidesWouldCrossBothWaysAndIsRefused() {
        Model.Outcome out = parent()
                .part(daemon(ASKER, List.of(Mailbox.of("tick", TICK)), p("ticks", sender(TICK))))
                .spawn(worker(List.of(TICK), List.of(TICK))).build().check();
        error(out, "Tick would cross @Spawn worker both ways: it is sent and heard here and in worker. Who hears a"
                + " send must not depend on where a runtime runs: split it into a topic for each way, or mark"
                + " app.Tick.TOPIC @Local");
    }

    /** A topic both runtimes use for their own traffic stays home when marked: no refusal, nothing carried. */
    @Test
    void aLocalTopicNeverCrosses() {
        Model model = model().channel(Channel.edge(TICK, "app.Tick.TOPIC").asLocal())
                .value(Value.wire(TICK, false, true))
                .part(daemon(ASKER, List.of(Mailbox.of("tick", TICK)), p("ticks", sender(TICK))))
                .spawn(worker(List.of(TICK), List.of(TICK))).build();
        Model.Outcome out = model.check();
        assertFalse(out.failed(), out.problems().toString());
        assertTrue(Surface.of("parent", model).empty());
        assertTrue(notes(out).stream().anyMatch(n -> n.startsWith("@Spawn worker carries nothing")),
                notes(out).toString());
    }

    @Test
    void aCrossingPayloadIsAnIntrabufRecord() {
        Type plain = Type.of("app.Plain");
        Model.Outcome out = parent().channel(Channel.edge(plain, "app.Plain.TOPIC")).value(Value.plain(plain))
                .part(component(Type.of("app.Shouter"), p("plains", sender(plain))))
                .spawn(worker(List.of(), List.of(plain))).build().check();
        error(out, "Plain crosses @Spawn worker, and is not an intrabuf record");
    }

    @Test
    void aRequiredRuntimeThatCarriesNothingIsANote() {
        Model.Outcome out = parent().part(asker()).spawn(worker(List.of(TICK), List.of(TICK))).build().check();
        assertFalse(out.failed(), out.problems().toString());
        assertTrue(notes(out).contains("@Spawn worker carries nothing: no part here sends what a part of worker hears,"
                + " or hears what it sends. A required runtime with no link to speak of is likely a mistake"),
                notes(out).toString());
    }

    @Test
    void twoSpawnsNamedAlikeAreRefused() {
        Model.Outcome out = parent().part(asker()).spawn(worker(List.of(PONG), List.of(PING)))
                .spawn(worker(List.of(PONG), List.of(PING))).build().check();
        error(out, "two spawns are named 'worker'");
    }

    /** What a grandchild sends and this runtime hears is not relayed by the runtime between them. */
    @Test
    void aLinkDoesNotRelay() {
        Surface far = new Surface("far", List.of(PONG), List.of());
        Model.Spawn middle = new Model.Spawn("middle", WORKER, "app.worker.WorkerWiring", true, "LOCAL",
                new Surface("middle", List.of(), List.of(PING), List.of(far)), CODECS, Where.named("@Spawn(Middle)"));
        Model.Outcome out = parent().part(asker()).spawn(middle).build().check();
        assertTrue(notes(out).contains("Pong is sent in one of this runtime and far and heard in the other, and a link"
                + " does not relay: middle, between them, neither hears nor sends it. Have a part of middle hear it"
                + " and send it on"), notes(out).toString());
    }

    /** A child process runs over a socket, and only a child process is restarted (Q12, Q14). */
    @Test
    void aChildProcessLeavesTheJvmAndOnlyItIsRestarted() {
        Model.Spawn worker = worker(List.of(PONG), List.of(PING));
        error(parent().part(asker()).spawn(worker.asProcess("LOCAL", 0)).build().check(),
                "@Spawn worker runs as a child process, and the in-VM transport does not leave the JVM");
        Model.Spawn inJvm = new Model.Spawn("worker", WORKER, "app.worker.WorkerWiring", true, "LOCAL",
                worker.surface(), CODECS, Where.named("@Spawn(Worker)"), Model.Spawn.SAME_PROCESS, 2);
        error(parent().part(asker()).spawn(inJvm).build().check(),
                "runs in its parent's JVM and asks for 2 restart(s)");
        Model.Outcome fine = parent().part(asker()).spawn(worker.asProcess("UDS", 3)).build().check();
        assertFalse(fine.failed(), fine.problems().toString());
    }

    /**
     * The child's half of Q7: a runtime spawned only notes what it reads and nothing in it owns, and the replies nothing
     * in it hears, and carries them on its surface; another runtime is still refused, told how to say it is spawned.
     */
    @Test
    void aSpawnedRuntimeLeavesToItsParentWhatNothingInItOwnsOrHears() {
        Part.Job job = new Part.Job(Type.of("app.Answerer"), Part.Job.Kind.JOB, ASK, PONG, List.of(), List.of(),
                List.of(), Set.of(), Where.named("Answerer"));
        Model child = parent().spawned().part(job).part(bindingDaemon(ASKER, Bound.reads(DOC))).build();
        Model.Outcome out = child.check();
        assertFalse(out.failed(), out.problems().toString());
        assertTrue(notes(out).stream().anyMatch(n -> n.startsWith("Asker reads Doc, and nothing in this runtime owns it."
                + " It runs only as a spawned runtime, so the runtime that spawns it must own it")), notes(out).toString());
        assertTrue(notes(out).stream().anyMatch(n -> n.contains("answers with Pong, and nothing in this runtime hears it."
                + " It runs only as a spawned runtime")), notes(out).toString());
        Surface surface = Surface.of("worker", child);
        assertEquals(List.of(DOC), surface.fromParent());
        assertEquals(List.of(PONG), surface.toParent());

        Model.Outcome alone = parent().part(bindingDaemon(ASKER, Bound.reads(DOC))).build().check();
        assertTrue(error(alone, "reads Doc, and nothing in this runtime owns it").message()
                .endsWith("say so: @VexelRuntime(spawned = true)"));
    }

    /** What a spawned-only child leaves to its parent is an error at the parent's spawn when the parent does not do it. */
    @Test
    void aParentMustOwnWhatItsSpawnedChildReadsAndHearWhatItAnswers() {
        Surface needy = new Surface("worker", List.of(PONG), List.of(DOC, ASK), List.of(), List.of(DOC), List.of(PONG));
        Model.Spawn spawn = Model.Spawn.of(WORKER, "app.worker.WorkerWiring", needy, CODECS);
        Model.Outcome neither = parent().part(daemon(ASKER, List.of(), p("asks", sender(ASK)))).spawn(spawn).build()
                .check();
        error(neither, "worker reads Doc, and nothing in it owns it: it runs only as a spawned runtime, so the runtime"
                + " that spawns it must, and nothing here writes Doc");
        error(neither, "worker answers with Pong, and nothing in it hears it");

        Part.Daemon both = new Part.Daemon(ASKER, false, List.of(p("asks", sender(ASK))), List.of(Mailbox.of("pong", PONG)),
                List.of(Bound.owns(DOC)), List.of(), Set.of(), Where.named("Asker"));
        Model.Outcome met = parent().part(both).spawn(spawn).build().check();
        assertFalse(met.failed(), met.problems().toString());
        assertTrue(notes(met).contains("@Spawn worker carries down Ask, Doc, and up Pong"), notes(met).toString());
    }

    /** A job's reply the child hears, and a read the child writes, count as heard and written here. */
    @Test
    void whatTheChildHearsOrWritesCountsHere() {
        Part.Job job = new Part.Job(Type.of("app.Answerer"), Part.Job.Kind.JOB, ASK, PONG, List.of(), List.of(),
                List.of(), Set.of(), Where.named("Answerer"));
        Model.Outcome alone = parent().part(job).part(bindingDaemon(ASKER, Bound.reads(DOC))).build().check();
        error(alone, "answers with Pong, and nothing in this runtime hears it");
        error(alone, "reads Doc, and nothing in this runtime owns it");
        Model.Outcome linked = parent().part(job).part(bindingDaemon(ASKER, Bound.reads(DOC)))
                .spawn(worker(List.of(DOC, ASK), List.of(PONG))).build().check();
        assertFalse(linked.failed(), linked.problems().toString());
    }

    /**
     * Q22: a counted spawn's instances each write what it carries up, so a state carried up must be keyed, or the
     * parent holds whichever instance spoke last; what it carries down reaches every instance, and the note says so.
     */
    @Test
    void aStateCarriedUpFromACountedSpawnMustBeKeyed() {
        Model.Spawn crew = worker(List.of(DOC), List.of(PING)).counted(3);
        Model.Outcome unkeyed = parent().part(asker()).part(bindingDaemon(Type.of("app.Reader"), Bound.reads(DOC)))
                .spawn(crew).build().check();
        error(unkeyed, "Doc is a state @Spawn worker carries up, and the spawn is counted, so each instance writes it"
                + " and it holds whichever spoke last");

        Model.Builder keyed = model();
        for (Type t : List.of(PING, PONG, TICK, ASK)) {
            keyed.channel(Channel.edge(t, t.name() + ".TOPIC")).value(Value.wire(t, true, true));
        }
        Model.Outcome fine = keyed.channel(new Channel(DOC, "app.Doc.TOPIC", true, Where.named("Doc.TOPIC"), true))
                .value(Value.wire(DOC, false, false)).part(asker())
                .part(daemon(Type.of("app.Reader"), List.of(Mailbox.of("doc", DOC)))).spawn(crew).build().check();
        assertFalse(fine.failed(), fine.problems().toString());
        assertTrue(notes(fine).contains("@Spawn worker carries down Ping to every instance, and up Doc"),
                notes(fine).toString());

        Model.Outcome single = parent().part(asker()).part(bindingDaemon(Type.of("app.Reader"), Bound.reads(DOC)))
                .spawn(worker(List.of(DOC), List.of(PING))).build().check();
        assertFalse(single.failed(), "one child writes it once: " + single.problems());
    }

    @Test
    void aSpawnRunsAtLeastOnce() {
        error(parent().part(asker()).spawn(worker(List.of(PONG), List.of(PING)).counted(0)).build().check(),
                "declares a count of 0. A spawn runs at least once");
    }
}

package dev.vexelray.runtime.model;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Every refusal on a hand-built model, with no javac and no annotations (clean-slate plan R3: "refusals live on the
 * model"), and the plan a complete model gets.
 */
final class ModelTest {

    // --- a headless-shaped environment, and a few types ----------------------------------------------------------

    static final String CORE = "dev.vexelray.runtime.core.";
    static final Environment.Root HOST = new Environment.Root(CORE + "Host", "host", "run", false, true);
    static final Environment.Root LAUNCH = new Environment.Root(CORE + "Launch", "host.launch()", "config", false,
            false);
    static final Environment.Root WINDOW = new Environment.Root("app.Window", "host.window()", "run", true, true);

    static final Environment ENV = new Environment(List.of("config", "run"), List.of("session", "fixed"),
            List.of(HOST, LAUNCH, WINDOW), List.of(new Environment.HandBack("app.Look", "look", "config",
                    "The host reads the look before it builds anything")),
            Map.of("app.Forbidden", "forbidden here"), true, "", List.of(Environment.Stage.of("listening"),
                    new Environment.Stage("args-parsed", "app.Args", false),
                    new Environment.Stage("peer-lost", "app.Peer", true)));

    static final Type STORE = Type.of("app.Store");
    static final Type CACHE = Type.of("app.Cache");
    static final Type EDITOR = Type.of("app.Editor");
    static final Type DOC = Type.of("app.Doc");
    static final Type SAVE = Type.of("app.Save");
    static final Type SAVED = Type.of("app.Saved");
    static final Type PIECE = Type.of("app.Piece");
    static final Type HOST_T = Type.of(CORE + "Host");
    static final Type WINDOW_T = Type.of("app.Window");

    static Type sender(Type payload) {
        return Type.of(Environment.SENDER, payload);
    }

    static Param p(String name, Type type) {
        return Param.of(name, type);
    }

    static Part.Provider provider(String method, Type returns, Param... params) {
        return new Part.Provider("app.AppConfig", method, returns, List.of(params), false, false, Set.of(),
                Where.named("AppConfig." + method + "()"));
    }

    static Part.Provider dflt(String method, Type returns, Param... params) {
        return new Part.Provider("app.AppConfig", method, returns, List.of(params), true, false, Set.of(),
                Where.named("AppConfig." + method + "()"));
    }

    static Part.Provider guarded(String method, Type returns, Set<String> modes, Param... params) {
        return new Part.Provider("app.AppConfig", method, returns, List.of(params), false, false, modes,
                Where.named("AppConfig." + method + "()"));
    }

    static Part.Component component(Type type, Param... params) {
        return new Part.Component(type, Part.Component.DEFAULT_LANE, false, List.of(), List.of(params), List.of(), List.of(),
                List.of(), Set.of(), Where.named(type.simple()));
    }

    static Part.Component listening(Type type, List<Mailbox> mailboxes, Param... params) {
        return new Part.Component(type, Part.Component.DEFAULT_LANE, false, List.of(), List.of(params), mailboxes, List.of(),
                List.of(), Set.of(), Where.named(type.simple()));
    }

    static Part.Component binding(Type type, Bound... bound) {
        return new Part.Component(type, Part.Component.DEFAULT_LANE, false, List.of(), List.of(), List.of(), List.of(bound),
                List.of(), Set.of(), Where.named(type.simple()));
    }

    static Part.Job job(Type type, Part.Job.Kind kind, Type request, Type reply, Param... params) {
        return new Part.Job(type, kind, request, reply, List.of(params), List.of(), List.of(), Set.of(),
                Where.named(type.simple()));
    }

    static Part.Daemon daemon(Type type, List<Mailbox> mailboxes, Param... params) {
        return new Part.Daemon(type, false, List.of(params), mailboxes, List.of(), List.of(), Set.of(),
                Where.named(type.simple()));
    }

    static Model.Builder model() {
        return Model.in(ENV);
    }

    /** The one error whose message contains {@code fragment}, failing with every problem when there is not one. */
    static Problem error(Model.Outcome outcome, String fragment) {
        List<Problem> found = outcome.errors().stream().filter(p -> p.message().contains(fragment)).toList();
        if (found.size() != 1) {
            fail("expected one error with '" + fragment + "', got " + found.size() + ":\n"
                    + String.join("\n", outcome.problems().stream().map(Problem::toString).toList()));
        }
        return found.get(0);
    }

    static void clean(Model.Outcome outcome) {
        assertTrue(outcome.errors().isEmpty(),
                () -> String.join("\n", outcome.problems().stream().map(Problem::toString).toList()));
    }

    // --- who supplies a type -------------------------------------------------------------------------------------

    @Test
    void twoProvidersOfOneTypeInOneModeAreAnErrorNamingBoth() {
        Model.Outcome out = model().part(provider("store", STORE)).part(provider("other", STORE)).build().check();
        Problem e = error(out, "Two providers, and neither is a @Default");
        assertTrue(e.message().contains("AppConfig.store()") && e.message().contains("AppConfig.other()"));
        assertEquals("AppConfig.other()", e.where().name());
    }

    @Test
    void aDefaultBacksOffAndDisjointModesNeverMeet() {
        clean(model().part(dflt("store", STORE)).part(provider("mine", STORE)).build().check());
        clean(model().part(guarded("a", STORE, Set.of("session"))).part(guarded("b", STORE, Set.of("fixed")))
                .build().check());
    }

    @Test
    void aModeTheRuntimeDoesNotHaveIsAnError() {
        error(model().part(guarded("a", STORE, Set.of("windowed"))).build().check(), "names the mode 'windowed'");
    }

    @Test
    void allAndOptionalAreTakenOnlyByARecipeAndATypeIsASetOrAPart() {
        Type all = Type.of(Environment.ALL, PIECE);
        Model.Outcome out = model()
                .part(provider("a", PIECE)).part(dflt("b", PIECE))
                .part(provider("holder", STORE, p("pieces", all)))
                .part(component(EDITOR, p("pieces", all)))
                .part(provider("single", CACHE, p("piece", PIECE)))
                .build().check();
        error(out, "only a recipe takes one");
        error(out, "A type is a set or a part, not both");
        error(out, "@Default on AppConfig.b()");
    }

    // --- colour --------------------------------------------------------------------------------------------------

    @Test
    void aComponentTakesNoMainThreadValueAndHoldsNoOtherPart() {
        Model.Outcome out = model()
                .part(component(CACHE))
                .part(component(EDITOR, p("window", WINDOW_T), p("cache", CACHE)))
                .build().check();
        error(out, "T2.2: Editor takes window");
        error(out, "T2.3: Editor holds Cache");
    }

    @Test
    void aProvidedValueAComponentTakesIsShareable() {
        Model.Outcome out = model()
                .value(Value.unshareable(STORE, "it has a mutable field"))
                .part(provider("store", STORE)).part(component(EDITOR, p("store", STORE)))
                .build().check();
        error(out, "T2.6: Editor takes store");
    }

    /**
     * A view drained on the main thread hears its driver's own messages without a crossing (T2.4) and takes a provided
     * value that is not shareable (T2.6), as the old processor's views did; a message of the application's it hears is
     * still a crossing, and a profile whose views are not drained on the main thread is held to T2.6.
     */
    @Test
    void aViewOnTheMainThreadHearsItsDriversMessagesAndTakesWhatARecipeTakes() {
        Type pressed = Type.of("gui.Button.Pressed");
        Type view = Type.of("app.Panel");
        Part.Component panel = new Part.Component(view, Part.Component.DEFAULT_LANE, true, List.of(),
                List.of(p("store", STORE)), List.of(Mailbox.of("pressed", pressed), Mailbox.of("save", SAVE)),
                List.of(), List.of(), Set.of(), Where.named("Panel"));
        Environment onMain = new Environment(ENV.phases(), ENV.modes(), ENV.roots(), ENV.handBacks(), ENV.refused(),
                true, "config", ENV.stages(), Set.of("gui."), true);
        Model.Outcome out = Model.in(onMain)
                .value(Value.unshareable(STORE, "it has a mutable field"))
                .value(Value.unshareable(pressed, "it holds the widget"))
                .value(Value.unshareable(SAVE, "it holds a byte[]"))
                .channel(Channel.edge(pressed, "gui.Button.PRESSED")).channel(Channel.edge(SAVE, "app.Save.TOPIC"))
                .part(provider("store", STORE)).part(panel)
                .build().check();
        assertTrue(out.problems().stream().noneMatch(pr -> pr.message().contains("T2.6")), out.problems()::toString);
        assertTrue(out.problems().stream().noneMatch(pr -> pr.message().contains("receives Pressed")),
                out.problems()::toString);
        error(out, "T2.4: Panel.save() receives Save");

        Environment offMain = new Environment(ENV.phases(), ENV.modes(), ENV.roots(), ENV.handBacks(), ENV.refused(),
                true, "config", ENV.stages(), Set.of("gui."), false);
        error(Model.in(offMain).value(Value.unshareable(STORE, "it has a mutable field"))
                .part(provider("store", STORE)).part(panel).build().check(), "T2.6: Panel takes store");
    }

    @Test
    void theRawBusAnExecutorAndAProfilesRefusalAreRefused() {
        Model.Outcome out = model()
                .part(component(EDITOR, p("bus", Type.of("sibarum.atchung.Atchung")),
                        p("pool", Type.of("java.util.concurrent.ExecutorService")),
                        p("no", Type.of("app.Forbidden"))))
                .build().check();
        error(out, "T4.5: the raw bus");
        error(out, "T2.5: an executor");
        error(out, "forbidden here");
    }

    @Test
    void aRecipeTakesNoPartAndAMainThreadValueOnlyIntoOne() {
        Model.Outcome out = model()
                .part(component(EDITOR))
                .part(provider("store", STORE, p("editor", EDITOR), p("window", WINDOW_T)))
                .build().check();
        error(out, "T3.7: AppConfig.store() takes the @Component Editor");
        error(out, "T2.2: AppConfig.store() takes window");
    }

    @Test
    void onlyASourceSendsAndNothingHoldsAJob() {
        Model.Outcome out = model()
                .channel(Channel.edge(SAVE, "app.Save.TOPIC")).channel(Channel.edge(SAVED, "app.Saved.TOPIC"))
                .part(job(Type.of("app.Saver"), Part.Job.Kind.JOB, SAVE, SAVED, p("out", sender(SAVED))))
                .part(job(Type.of("app.Reader"), Part.Job.Kind.SOURCE, Type.of("app.Read"), null,
                        p("out", sender(SAVED))))
                .part(listening(EDITOR, List.of(Mailbox.of("saved", SAVED)), p("saver", Type.of("app.Saver"))))
                .channel(Channel.edge(Type.of("app.Read"), "app.Read.TOPIC"))
                .build().check();
        error(out, "@Job Saver takes out, a Sender");
        error(out, "Editor takes the @Job Saver");
        assertTrue(out.errors().stream().noneMatch(p -> p.message().contains("@Source Reader takes out")));
    }

    @Test
    void aJobFieldThatIsNotShareableIsRefusedOnlyWhereTheWholeProgramIsInView() {
        Part.Job saver = new Part.Job(Type.of("app.Saver"), Part.Job.Kind.JOB, SAVE, null, List.of(),
                List.of(p("buffer", CACHE)), List.of(), Set.of(), Where.named("Saver"));
        Model.Builder b = model().value(Value.unshareable(CACHE, "it is a StringBuilder"))
                .channel(Channel.edge(SAVE, "app.Save.TOPIC")).part(saver);
        error(b.build().check(), "Saver has the field buffer");
        clean(b.library().build().check());
    }

    // --- daemons and portability ---------------------------------------------------------------------------------

    @Test
    void aDaemonHoldsNoPartAndTakesOnlyWhatIsPortableOrSaidToBeLocal() {
        Model.Outcome out = model()
                .value(Value.wire(Type.of("app.Limits"), false, false))
                .part(provider("limits", Type.of("app.Limits"))).part(provider("store", STORE))
                .part(provider("cache", CACHE))
                .part(component(EDITOR))
                .part(daemon(Type.of("app.Indexer"), List.of(),
                        p("editor", EDITOR), p("store", STORE), p("cache", CACHE).asLocal(),
                        p("limits", Type.of("app.Limits")), p("host", HOST_T), p("launch", Type.of(CORE + "Launch")),
                        p("depth", Type.of("int")).setting("depth", "3")))
                .build().check();
        error(out, "@Daemon Indexer takes the @Component Editor");
        error(out, "takes store, a Store, which is not portable");
        error(out, "takes host, a Host, which is local to its runtime");
        assertEquals(3, out.errors().size(), out.problems().toString());
    }

    @Test
    void oneDaemonAtMostOwnsTheMainThreadAndOnlyWhereTheProfileLetsIt() {
        Part.Daemon a = new Part.Daemon(Type.of("app.A"), true, List.of(), List.of(), List.of(), List.of(), Set.of(),
                Where.named("A"));
        Part.Daemon b = new Part.Daemon(Type.of("app.B"), true, List.of(), List.of(), List.of(), List.of(), Set.of(),
                Where.named("B"));
        error(model().part(a).part(b).build().check(), "at most one daemon declares it");
        Environment gui = new Environment(List.of("config"), List.of("windowed"), List.of(), List.of(), Map.of(),
                false, "", List.of());
        error(Model.in(gui).part(a).build().check(), "keeps the main thread for its host");
    }

    @Test
    void whatADaemonHearsAndSendsCrossesALinkAsItIs() {
        Type ping = Type.of("app.Ping");
        Type ask = Type.of("app.Lookup");
        Type found = Type.of("app.Found");
        Model.Outcome out = model()
                .value(Value.wire(ping, false, false)).value(Value.wire(ask, false, true))
                .value(Value.wire(found, false, false))
                .channel(Channel.edge(ping, "app.Ping.TOPIC")).channel(Channel.edge(ask, "app.Lookup.TOPIC"))
                .channel(Channel.edge(found, "app.Found.TOPIC")).channel(Channel.state(DOC, "app.Doc.TOPIC"))
                .part(job(Type.of("app.Finder"), Part.Job.Kind.JOB, ask, found))
                .part(daemon(Type.of("app.Indexer"), List.of(Mailbox.of("ping", ping), Mailbox.of("doc", DOC),
                        Mailbox.of("found", found)), p("ask", sender(ask))))
                .build().check();
        error(out, "hears the edge Ping, which carries no idempotency key");
        error(out, "hears Doc, which is not an intrabuf record");
        error(out, "asks @Job Finder with Lookup, which carries no deadline");
    }

    // --- daemons: pacing, bounded mailboxes, loops (Q20, R4) ------------------------------------------------------

    @Test
    void aDaemonsPaceIsSpeltAsDurationsAndABatchOfAtLeastOne() {
        Part.Daemon bad = daemon(Type.of("app.Fast"), List.of())
                .paced(new Part.Daemon.Pace("5 ms", -2, "0", "1.5s"));
        Model.Outcome out = model().part(bad).build().check();
        error(out, "@Daemon Fast's frame is '5 ms', which is not a duration");
        error(out, "@Daemon Fast's stall is 0");
        error(out, "@Daemon Fast's busy is '1.5s', which is not a duration");
        error(out, "limits a batch to -2 deliveries");
        clean(model().part(daemon(Type.of("app.Fast"), List.of())
                .paced(new Part.Daemon.Pace("0", Part.Daemon.Pace.MAILBOXES, "2s", "1m"))).build().check());
    }

    @Test
    void aDaemonsMailboxHasABound() {
        Type ping = Type.of("app.Ping");
        Model.Outcome out = model().value(Value.wire(ping, false, true)).channel(Channel.edge(ping, "app.Ping.TOPIC"))
                .part(daemon(Type.of("app.Sink"), List.of(new Mailbox("ping", ping, Integer.MAX_VALUE, List.of(),
                        Where.named("Sink.ping")))))
                .build().check();
        assertEquals("Sink.ping", error(out, "@Daemon Sink's mailbox ping has no bound").where().name());
    }

    /** Ping and Pong answer each other: a note, said once at the first; refused only when nothing paces it. */
    @Test
    void aLoopOfTopicsBetweenDaemonsIsSaidOnceAndRefusedWhenNothingPacesIt() {
        Type ping = Type.of("app.Ping");
        Type pong = Type.of("app.Pong");
        Part.Daemon a = daemon(Type.of("app.A"), List.of(Mailbox.of("ping", ping)), p("pong", sender(pong)));
        Part.Daemon b = daemon(Type.of("app.B"), List.of(Mailbox.of("pong", pong)), p("ping", sender(ping)));
        Part.Daemon c = daemon(Type.of("app.C"), List.of(Mailbox.of("ping", ping)));     // hears, answers nothing
        java.util.function.Function<List<Part.Daemon>, Model.Outcome> check = parts -> {
            Model.Builder m = model().value(Value.wire(ping, false, true)).value(Value.wire(pong, false, true))
                    .channel(Channel.edge(ping, "app.Ping.TOPIC")).channel(Channel.edge(pong, "app.Pong.TOPIC"));
            parts.forEach(m::part);
            return m.build().check();
        };

        Model.Outcome paced = check.apply(List.of(a, b, c));
        clean(paced);
        List<Problem> notes = paced.problems().stream().filter(p -> p.message().contains("in a loop")).toList();
        assertEquals(1, notes.size(), notes.toString());
        assertEquals("Daemons answer each other in a loop, A -Pong-> B -Ping-> A. It is paced to their frames, and"
                + " the watchdog reports a daemon found busy at every frame (clean-slate plan Q20)",
                notes.get(0).message());
        assertEquals("A", notes.get(0).where().name());

        Part.Daemon.Pace fast = new Part.Daemon.Pace("0", 0, "", "");
        clean(check.apply(List.of(a.paced(fast), b, c)));       // one keeps a frame: still paced
        error(check.apply(List.of(a.paced(fast), b.paced(fast), c)), "every one runs back to back");
    }

    /** Q20, item 5: a loop's note says what each turn writes, the states its daemons keep, and who writes each. */
    @Test
    void aLoopsNoteSaysWhatEachTurnWrites() {
        Type ping = Type.of("app.Ping");
        Type pong = Type.of("app.Pong");
        Type tally = Type.of("app.Tally");
        Part.Daemon a = daemon(Type.of("app.A"), List.of(Mailbox.of("ping", ping)), p("pong", sender(pong)),
                p("tally", sender(tally)));
        Part.Daemon b = daemon(Type.of("app.B"), List.of(Mailbox.of("pong", pong)), p("ping", sender(ping)));
        Model.Outcome out = model().value(Value.wire(ping, false, true)).value(Value.wire(pong, false, true))
                .value(Value.wire(tally, false, false)).channel(Channel.edge(ping, "app.Ping.TOPIC"))
                .channel(Channel.edge(pong, "app.Pong.TOPIC")).channel(Channel.state(tally, "app.Tally.TOPIC"))
                .part(a).part(b).build().check();
        assertTrue(out.problems().stream().anyMatch(p -> p.message().startsWith("Daemons answer each other in a loop,"
                + " A -Pong-> B -Ping-> A; each turn writes Tally (A). It is paced")), out.problems().toString());
    }

    static final Type STATUS = Type.of("app.Status");

    /** Two writers of Status, as the test gives them, on a model where Status is a state, keyed or not. */
    static Model.Outcome status(boolean keyed, Part... writers) {
        Model.Builder m = model().value(Value.wire(STATUS, false, false))
                .channel(new Channel(STATUS, "app.Status.TOPIC", true, Where.named("Status.TOPIC"), keyed));
        for (Part w : writers) {
            m.part(w);
        }
        return m.build().check();
    }

    static Part.Daemon statusDaemon(String name, Set<String> modes) {
        return new Part.Daemon(Type.of("app." + name), false, List.of(p("status", sender(STATUS))), List.of(),
                List.of(), List.of(), modes, Where.named(name));
    }

    /**
     * Q20, item 5: a state keeps the latest message sent on it, so one written from two threads holds whichever got
     * there last. Unkeyed, a race, refused at the second writer; keyed, a note, since each may keep to its own keys.
     */
    @Test
    void aStateWrittenFromTwoThreadsIsARaceAndRefusedUnlessKeyed() {
        Model.Outcome race = status(false, statusDaemon("Journal", Set.of()), statusDaemon("Printer", Set.of()));
        Problem p = error(race, "Status is written by Journal (its own thread) and by Printer (its own thread), and a"
                + " state keeps the latest message sent on it: which one it holds depends on which thread got there"
                + " last");
        assertEquals("Printer", p.where().name(), "said at the second writer");

        Model.Outcome mixed = status(false, statusDaemon("Journal", Set.of()),
                component(Type.of("app.Panel"), p("status", sender(STATUS))));
        error(mixed, "Status is written by Journal (its own thread) and by Panel (lane " + Part.Component.DEFAULT_LANE
                + ")");

        Model.Outcome keyed = status(true, statusDaemon("Journal", Set.of()), statusDaemon("Printer", Set.of()));
        assertFalse(keyed.failed(), keyed.problems().toString());
        assertTrue(keyed.notes().stream().anyMatch(n -> n.message().contains("It is keyed, so they do not conflict"
                + " while each writes keys of its own")), keyed.problems().toString());
    }

    /** One thread writes in its own order, and parts never in one build never race: neither is said. */
    @Test
    void writersOnOneLaneOrInModesThatNeverMeetDoNotRace() {
        clean(status(false, component(Type.of("app.Panel"), p("status", sender(STATUS))),
                component(Type.of("app.Gauge"), p("status", sender(STATUS)))));
        clean(status(false, statusDaemon("Journal", Set.of("session")), statusDaemon("Printer", Set.of("fixed"))));
        error(status(false, statusDaemon("Journal", Set.of("session")),
                statusDaemon("Printer", Set.of("session", "fixed"))), "Status is written by Journal");
    }

    /** Two owners of a bound state are the binding rules' to refuse; it is said once, by them. */
    @Test
    void twoBoundWritersAreSaidOnceByTheBindingRules() {
        Model.Outcome out = model().value(Value.wire(STATUS, false, false))
                .channel(Channel.state(STATUS, "app.Status.TOPIC"))
                .part(bindingDaemon(Type.of("app.Journal"), Bound.owns(STATUS)))
                .part(bindingDaemon(Type.of("app.Printer"), Bound.owns(STATUS))).build().check();
        assertEquals(1, out.errors().stream().filter(e -> e.message().contains("Status")).count(), out.toString());
        error(out, "Status has two writers");
    }

    @Test
    void aDaemonAnsweringItselfIsALoopOfOne() {
        Type tick = Type.of("app.Tick");
        Part.Daemon clock = daemon(Type.of("app.Clock"), List.of(Mailbox.of("tick", tick)), p("tick", sender(tick)));
        Model.Outcome out = model().value(Value.wire(tick, false, true)).channel(Channel.edge(tick, "app.Tick.TOPIC"))
                .part(clock).build().check();
        assertTrue(out.problems().stream().anyMatch(p -> p.message().contains("in a loop, Clock -Tick-> Clock.")),
                out.problems().toString());
    }

    // --- hooks ---------------------------------------------------------------------------------------------------

    @Test
    void aHookNamesAStageTheRuntimeFiresOncePerClassAndNeverOnAJob() {
        Part.Daemon d = new Part.Daemon(Type.of("app.Store"), false, List.of(), List.of(), List.of(),
                List.of(Hook.of("started", "open"), Hook.of("started", "openAgain"), Hook.of("window-opened", "w"),
                        Hook.of("listening", "bound"), Hook.of("stopping", "flush"),
                        Hook.of("stopping", "baseFlush").asInherited()),
                Set.of(), Where.named("Store"));
        Part.Job j = new Part.Job(Type.of("app.Saver"), Part.Job.Kind.JOB, SAVE, null, List.of(), List.of(),
                List.of(Hook.of("started", "open")), Set.of(), Where.named("Saver"));
        Model.Outcome out = model().channel(Channel.edge(SAVE, "app.Save.TOPIC")).part(d).part(j).build().check();
        error(out, "has two hooks for 'started'");
        error(out, "hooks the stage 'window-opened'");
        error(out, "@Job Saver has a lifecycle hook");
        assertEquals(3, out.errors().size(), out.problems().toString());
        assertTrue(out.notes().stream().anyMatch(n -> n.message().contains("overrides the inherited baseFlush()")));
    }

    /**
     * Plan §2.9.1, A2 and A4: a hook takes its stage's payload or nothing; a stage that fires each time is a daemon's or
     * a component's, heard in a mailbox, and not a source's or a view's.
     */
    @Test
    void aHookTakesItsStagesPayloadOrNothingAndOnlyADaemonOrAComponentHooksAStageThatFiresEachTime() {
        Type args = Type.of("app.Args");
        Type peer = Type.of("app.Peer");
        Part.Daemon d = new Part.Daemon(Type.of("app.Cli"), false, List.of(), List.of(), List.of(),
                List.of(Hook.of("args-parsed", "parsed", args), Hook.of("listening", "bound", args),
                        Hook.of("stopping", "flush"), Hook.of("peer-lost", "lost", peer)),
                Set.of(), Where.named("Cli"));
        Part.Daemon wrong = new Part.Daemon(Type.of("app.Other"), false, List.of(), List.of(), List.of(),
                List.of(Hook.of("args-parsed", "parsed", peer), Hook.of("peer-lost", "lost")),
                Set.of(), Where.named("Other"));
        Part.Component c = new Part.Component(EDITOR, Part.Component.DEFAULT_LANE, false, List.of(), List.of(),
                List.of(), List.of(), List.of(Hook.of("peer-lost", "lost", peer)), Set.of(), Where.named("Editor"));
        Part.Job source = new Part.Job(Type.of("app.Feed"), Part.Job.Kind.SOURCE, SAVE, null, List.of(), List.of(),
                List.of(Hook.of("peer-lost", "lost", peer)), Set.of(), Where.named("Feed"));
        Model.Outcome out = model().channel(Channel.edge(SAVE, "app.Save.TOPIC"))
                .part(d).part(wrong).part(c).part(source).build().check();
        error(out, "Cli.bound() takes Args, and the stage 'listening' hands nothing");
        error(out, "Other.parsed() takes Peer, and the stage 'args-parsed' hands app.Args");
        error(out, "Feed.lost() hooks 'peer-lost', which fires each time");
        assertEquals(3, out.errors().size(), out.problems().toString());
    }

    /** Plan §2.9.1, B4: after names daemons of this runtime, not itself, on no loop; one it takes already is a note. */
    @Test
    void afterNamesOtherDaemonsOfThisRuntimeWithNoLoop() {
        Type journal = Type.of("app.Journal");
        Type listener = Type.of("app.Listener");
        Type a = Type.of("app.A");
        Type b = Type.of("app.B");
        Model.Outcome fine = model().part(daemon(journal, List.of()))
                .part(daemon(listener, List.of()).after(List.of(journal))).build().check();
        clean(fine);

        Model.Outcome out = model()
                .part(daemon(a, List.of()).after(List.of(b)))
                .part(daemon(b, List.of()).after(List.of(a)))
                .part(daemon(listener, List.of()).after(List.of(listener, STORE)))
                .part(provider("store", STORE))
                .build().check();
        error(out, "Listener comes after itself");
        error(out, "Listener comes after Store, which is not a @Daemon of this runtime");
        assertTrue(out.errors().stream().filter(p -> p.message().contains("makes a loop")).count() == 2,
                out.problems().toString());
    }

    @Test
    void aViewNeedsAProfileThatDrivesOne() {
        Part.Component view = new Part.Component(Type.of("app.Panel"), Part.Component.DEFAULT_LANE, true, List.of(), List.of(), List.of(),
                List.of(), List.of(), Set.of(), Where.named("Panel"));
        error(model().part(view).build().check(), "has no way to drive a view");
    }

    // --- channels ------------------------------------------------------------------------------------------------

    @Test
    void everyEndNamesExactlyOneDeclaredChannel() {
        Model.Outcome out = model()
                .channel(Channel.state(DOC, "app.Doc.TOPIC")).channel(Channel.state(DOC, "app.Doc.OTHER"))
                .part(listening(EDITOR, List.of(Mailbox.of("doc", DOC), Mailbox.of("save", SAVE)),
                        p("raw", Type.of(Environment.SENDER))))
                .build().check();
        error(out, "Editor.save() hears Save, and no channel of it is declared");
        error(out, "2 channels of it are declared (app.Doc.TOPIC, app.Doc.OTHER)");
        error(out, "raw is a Sender with no declared type argument");
    }

    @Test
    void aKeyFilterIsOnAStateAndAComponentHearsOnlyWhatIsShareable() {
        Model.Outcome out = model()
                .value(Value.unshareable(SAVE, "it holds a byte[]"))
                .channel(Channel.edge(SAVE, "app.Save.TOPIC"))
                .part(listening(EDITOR, List.of(Mailbox.of("save", SAVE).keys("a"))))
                .build().check();
        error(out, "T4.8");
        error(out, "T2.4: Editor.save() receives Save");
    }

    @Test
    void aRequestHasOneJobAndAReplySomebodyHears() {
        Model.Builder b = model()
                .channel(Channel.edge(SAVE, "app.Save.TOPIC")).channel(Channel.edge(SAVED, "app.Saved.TOPIC"))
                .part(job(Type.of("app.Saver"), Part.Job.Kind.JOB, SAVE, SAVED))
                .part(job(Type.of("app.Backup"), Part.Job.Kind.JOB, SAVE, null));
        Model.Outcome out = b.build().check();
        error(out, "both run on Save");
        error(out, "answers with Saved, and nothing in this runtime hears it");
        assertEquals(1, b.library().build().check().errors().size());
    }

    // --- bindings (bindings plan §4.1) ---------------------------------------------------------------------------

    @Test
    void aBoundStateHasOneWriter() {
        Model.Outcome out = model().channel(Channel.state(DOC, "app.Doc.TOPIC"))
                .part(binding(STORE, Bound.owns(DOC))).part(binding(EDITOR, Bound.owns(DOC)))
                .build().check();
        error(out, "Doc has two writers, Store and Editor");
    }

    @Test
    void derivationsAcrossPartsFormNoCycle() {
        Type a = Type.of("app.A");
        Type b = Type.of("app.B");
        Model.Outcome out = model().channel(Channel.state(a, "app.A.TOPIC")).channel(Channel.state(b, "app.B.TOPIC"))
                .part(binding(STORE, Bound.reads(b), Bound.derives(a, b)))
                .part(binding(EDITOR, Bound.reads(a), Bound.derives(b, a)))
                .build().check();
        error(out, "Derivations form a cycle");
    }

    @Test
    void aReadHasAWriterInARuntimeButALibraryMayNeedOne() {
        Model.Builder b = model().channel(Channel.state(DOC, "app.Doc.TOPIC")).part(binding(EDITOR, Bound.reads(DOC)));
        error(b.build().check(), "Editor reads Doc, and nothing in this runtime owns it");
        clean(b.library().build().check());
    }

    @Test
    void anEdgeIsNotBoundAndADerivationReadsOnlyItsOwnValues() {
        Model.Outcome out = model().channel(Channel.edge(SAVE, "app.Save.TOPIC"))
                .channel(Channel.state(DOC, "app.Doc.TOPIC")).channel(Channel.state(SAVED, "app.Saved.TOPIC"))
                .part(binding(STORE, Bound.owns(SAVE), Bound.owns(DOC)))
                .part(binding(EDITOR, Bound.derives(SAVED, DOC)))
                .build().check();
        error(out, "app.Save.TOPIC is an edge channel");
        error(out, "Editor derives Saved from Doc, which is not one of its own bound values");
        assertTrue(out.notes().stream().anyMatch(n -> n.message().contains("nothing in this runtime reads it")));
    }

    /** A derivation nothing reads is no orphan when its own part has a {@code @Changed} hook on it (§4.1). */
    @Test
    void aDerivationWithAChangedHookIsNoOrphan() {
        Model.Outcome out = model().channel(Channel.state(DOC, "app.Doc.TOPIC"))
                .channel(Channel.state(SAVED, "app.Saved.TOPIC"))
                .part(binding(STORE, Bound.owns(DOC)))
                .part(binding(EDITOR, Bound.reads(DOC),
                        Bound.derives(SAVED, DOC).onChanged(Bound.OnChanged.of("show"))))
                .build().check();
        assertTrue(out.notes().stream().noneMatch(n -> n.message().contains("nothing in this runtime reads it")),
                out.problems().toString());
    }

    static final Type OUTLINE = Type.of("app.Outline");
    static final Type PAIR = Type.of("app.Pair");
    static final Type SINK = Type.of("app.Sink");

    static Part.Daemon bindingDaemon(Type type, Bound... bound) {
        return new Part.Daemon(type, false, List.of(), List.of(), List.of(bound), List.of(), Set.of(),
                Where.named(type.simple()));
    }

    /** Doc, Outline and Pair: three states on wire records, so a daemon may bind them. */
    static Model.Builder diamondStates() {
        Model.Builder b = model();
        for (Type t : List.of(DOC, OUTLINE, PAIR)) {
            b.channel(Channel.state(t, t.name() + ".TOPIC")).value(Value.wire(t, false, false));
        }
        return b;
    }

    /** The diamond of bindings plan §3 on three daemons: a note at the sink's derivation, naming both paths. */
    @Test
    void aDiamondAcrossDaemonsIsANoteNamingBothPaths() {
        Model.Outcome out = diamondStates()
                .part(bindingDaemon(EDITOR, Bound.owns(DOC)))
                .part(bindingDaemon(STORE, Bound.reads(DOC), Bound.derives(OUTLINE, DOC)))
                .part(bindingDaemon(SINK, Bound.reads(DOC), Bound.reads(OUTLINE), Bound.derives(PAIR, DOC, OUTLINE)))
                .build().check();
        assertFalse(out.failed(), out.problems().toString());
        List<Problem> diamonds = out.notes().stream().filter(n -> n.message().contains("by two ways")).toList();
        assertEquals(1, diamonds.size(), out.problems().toString());
        assertEquals("Sink derives Pair from Doc and Outline, which both follow from Doc by two ways: Doc (Editor)"
                + " -> Sink, and Doc (Editor) -> Outline (Store) -> Sink. They reach Sink as separate deliveries from"
                + " another thread, so for a batch Pair can be derived from one new and one old (bindings plan BQ3:"
                + " eventually consistent, settled at the next batch). If it must see them agree, derive it where both"
                + " are written", diamonds.get(0).message());
        assertEquals("@Derive Pair", diamonds.get(0).where().name());
    }

    /** Two values derived on one thread from one source still arrive as two deliveries: a diamond. */
    @Test
    void twoValuesFromOneOtherDaemonAreADiamond() {
        Type tens = Type.of("app.Tens");
        Model.Outcome out = diamondStates().channel(Channel.state(tens, "app.Tens.TOPIC"))
                .value(Value.wire(tens, false, false))
                .part(bindingDaemon(EDITOR, Bound.owns(DOC), Bound.derives(OUTLINE, DOC), Bound.derives(tens, DOC)))
                .part(bindingDaemon(SINK, Bound.reads(OUTLINE), Bound.reads(tens), Bound.derives(PAIR, OUTLINE, tens)))
                .build().check();
        assertTrue(out.notes().stream().anyMatch(n -> n.message().contains("Sink derives Pair from Outline and Tens,"
                + " which both follow from Doc by two ways")), out.problems().toString());
    }

    /** The same diamond is no diamond where it is consistent: on one lane's components, or derived on the sink. */
    @Test
    void aDiamondOnOneLaneOrDerivedOnItsOwnThreadIsNoNote() {
        Model.Outcome lane = diamondStates()
                .part(binding(EDITOR, Bound.owns(DOC)))
                .part(binding(STORE, Bound.reads(DOC), Bound.derives(OUTLINE, DOC)))
                .part(binding(SINK, Bound.reads(DOC), Bound.reads(OUTLINE), Bound.derives(PAIR, DOC, OUTLINE)))
                .build().check();
        assertTrue(lane.notes().stream().noneMatch(n -> n.message().contains("by two ways")), lane.toString());
        Model.Outcome own = diamondStates()
                .part(bindingDaemon(EDITOR, Bound.owns(DOC)))
                .part(bindingDaemon(SINK, Bound.reads(DOC), Bound.derives(OUTLINE, DOC),
                        Bound.derives(PAIR, DOC, OUTLINE)))
                .build().check();
        assertTrue(own.notes().stream().noneMatch(n -> n.message().contains("by two ways")), own.toString());
        // A daemon reading a lane's consistent pair still gets them as two deliveries.
        Model.Outcome across = diamondStates()
                .part(binding(EDITOR, Bound.owns(DOC)))
                .part(binding(STORE, Bound.reads(DOC), Bound.derives(OUTLINE, DOC)))
                .part(bindingDaemon(SINK, Bound.reads(DOC), Bound.reads(OUTLINE), Bound.derives(PAIR, DOC, OUTLINE)))
                .build().check();
        assertTrue(across.notes().stream().anyMatch(n -> n.message().contains("by two ways")), across.toString());
    }

    @Test
    void aDaemonsBoundStateIsPortable() {
        Part.Daemon d = new Part.Daemon(STORE, false, List.of(), List.of(), List.of(Bound.owns(DOC)), List.of(),
                Set.of(), Where.named("Store"));
        error(model().channel(Channel.state(DOC, "app.Doc.TOPIC")).part(d).build().check(),
                "binds Doc, which is not an intrabuf record");
    }

    // --- the plan ------------------------------------------------------------------------------------------------

    @Test
    void phaseIsTheLatestOfAnythingTakenAndEverythingIsBuiltAfterWhatItNeeds() {
        Part.Provider cache = provider("cache", CACHE, p("store", STORE));
        Part.Provider store = provider("store", STORE, p("launch", Type.of(CORE + "Launch")));
        Part.Component editor = component(EDITOR, p("cache", CACHE), p("host", HOST_T));
        Model.Outcome out = model().part(editor).part(cache).part(store).build().check();
        clean(out);
        Plan plan = out.plan();
        assertNotNull(plan);
        assertEquals(List.of(store, cache, editor), plan.steps().stream().map(Plan.Step::part).toList());
        assertEquals("config", plan.step(store).phase());
        assertEquals("config", plan.step(cache).phase());
        assertEquals("run", plan.step(editor).phase());
        assertEquals(new Plan.Arg.Built(CACHE, List.of(cache)), plan.step(editor).args().get(0));
        assertEquals(new Plan.Arg.FromHost(HOST), plan.step(editor).args().get(1));
    }

    @Test
    void aLatePhaseIsInheritedThroughWhatTakesIt() {
        Part.Provider store = provider("store", STORE, p("host", HOST_T));
        Part.Provider cache = provider("cache", CACHE, p("store", STORE));
        Part.Component editor = component(EDITOR, p("cache", CACHE));
        Plan plan = model().part(editor).part(cache).part(store).build().check().plan();
        assertEquals(List.of("run", "run", "run"), List.of(plan.step(store).phase(), plan.step(cache).phase(),
                plan.step(editor).phase()));
        assertTrue(plan.phase("config").isEmpty());
    }

    @Test
    void aPartIsBuiltOnlyInTheModesEverythingItTakesExistsIn() {
        Part.Provider store = guarded("store", STORE, Set.of("session"));
        Part.Component editor = component(EDITOR, p("store", STORE));
        Model.Outcome out = model().part(store).part(editor).build().check();
        clean(out);
        assertEquals(Set.of("session"), out.plan().step(editor).modes());
        assertTrue(out.notes().stream().anyMatch(n -> n.message().contains("Editor is built only in [session]")));

        Part.Component fixedOnly = new Part.Component(EDITOR, Part.Component.DEFAULT_LANE, false, List.of(), List.of(p("store", STORE)),
                List.of(), List.of(), List.of(), Set.of("fixed"), Where.named("Editor"));
        error(model().part(store).part(fixedOnly).build().check(), "Editor is never built");
    }

    @Test
    void aCycleOfReferencesIsAnErrorWithItsPath() {
        Model.Outcome out = model().part(provider("store", STORE, p("cache", CACHE)))
                .part(provider("cache", CACHE, p("store", STORE))).build().check();
        error(out, "A cycle: AppConfig.store() -> AppConfig.cache() -> AppConfig.store()");
        assertNull(out.plan());
    }

    @Test
    void whatNothingProvidesIsAnErrorOnlyWhereTheWholeProgramIsInView() {
        Model.Builder b = model().part(component(EDITOR, p("store", STORE), p("size", Type.of("int"))));
        Model.Outcome out = b.build().check();
        error(out, "Editor takes store, a Store, and nothing provides one");
        error(out, "Editor takes size, a int, and nothing supplies a bare value. Bind it with @Setting");
        Model.Outcome library = b.library().build().check();
        clean(library);
        assertNull(library.plan());
    }

    @Test
    void allGathersEveryProviderByNameAndOptionalMayBeEmpty() {
        Part.Provider b = new Part.Provider("app.B", "piece", PIECE, List.of(), false, false, Set.of(),
                Where.named("B.piece()"));
        Part.Provider a = new Part.Provider("app.A", "piece", PIECE, List.of(), false, false, Set.of(),
                Where.named("A.piece()"));
        Part.Provider holder = provider("holder", STORE, p("pieces", Type.of(Environment.ALL, PIECE)),
                p("cache", Type.of(Environment.OPTIONAL, CACHE)));
        Model.Outcome out = model().part(b).part(a).part(holder).build().check();
        clean(out);
        List<Plan.Arg> args = out.plan().step(holder).args();
        assertEquals(new Plan.Arg.Every(PIECE, List.of(a, b)), args.get(0));
        assertEquals(new Plan.Arg.Maybe(CACHE, List.of()), args.get(1));
    }

    @Test
    void whatTheHostTakesBackIsBuiltByThePhaseItIsTakenIn() {
        Model.Outcome out = model().part(provider("look", Type.of("app.Look"), p("host", HOST_T))).build().check();
        error(out, "provides the Look, and takes something that exists only from run");
    }

    @Test
    void aComponentsOwnInboxAndSendersAreTheWirings() {
        Part.Component editor = new Part.Component(EDITOR, Part.Component.DEFAULT_LANE, false, List.of(DOC),
                List.of(p("inbox", Type.of(Environment.INBOX)), p("out", sender(SAVE))), List.of(), List.of(),
                List.of(), Set.of(), Where.named("Editor"));
        Channel doc = Channel.state(DOC, "app.Doc.TOPIC");
        Channel save = Channel.edge(SAVE, "app.Save.TOPIC");
        Model.Outcome out = model().channel(doc).channel(save).part(editor).build().check();
        clean(out);
        assertEquals(List.of(new Plan.Arg.OwnInbox(Part.Component.DEFAULT_LANE, List.of(doc)), new Plan.Arg.Sends(save, editor)),
                out.plan().step(editor).args());
        assertEquals("config", out.plan().step(editor).phase());
    }

    // --- a profile's own rules -----------------------------------------------------------------------------------

    @Test
    void aProfilesRuleAddsARefusalAndRunsOverTheSameModel() {
        Rule noEditors = (m, report) -> {
            for (Part p : m.parts()) {
                if (p.type().equals(EDITOR)) {
                    report.accept(new Problem(true, p.where(), "no editors in this profile"));
                }
            }
        };
        Model.Outcome out = model().part(component(EDITOR)).build().check(List.of(noEditors));
        error(out, "no editors in this profile");
        assertNull(out.plan());
    }
}

package dev.vexelray.runtime.flow;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.vexelray.runtime.api.Retrigger;
import dev.vexelray.runtime.flow.Flow.Cancelled;
import dev.vexelray.runtime.flow.Flow.Ended;
import sibarum.atchung.Atchung;
import sibarum.atchung.Branch;
import sibarum.atchung.Fatal;
import sibarum.atchung.HandClock;
import sibarum.atchung.Inbox;
import sibarum.atchung.Ledger;
import sibarum.atchung.Step;
import sibarum.atchung.Tick;
import sibarum.atchung.TimedOut;
import sibarum.atchung.Topic;
import sibarum.probe.Cause;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F0 of {@code docs/plans/flows.md}: a flow's coordinator, written by hand, over a decision, a state's owner and a job,
 * with each retrigger policy and the bounds. A hand clock and a job lane this test runs by hand, so nothing sleeps.
 */
class FlowTest {

    /** The trigger: Save pressed, with what is to be written. */
    record Pressed(String text) {
        static final Topic<Pressed> TOPIC = Topic.of("test.pressed", Pressed.class);
    }

    record Valid(String text) {
    }

    record Invalid(String why) {
    }

    record Written(String text) {
    }

    record Saved(String text) {
    }

    /** The document, owned by its own ledger: how often a save began, what was saved, and what was said. */
    record Doc(int attempts, String saved, String log) {
        static final Doc EMPTY = new Doc(0, "", "");

        Doc did(String what) {
            return new Doc(attempts, saved, log + what + ";");
        }
    }

    private static final Duration SLOW = Duration.ofSeconds(5);

    private Fatal previous;

    @BeforeEach
    void substituteTheFatalPolicy() {
        previous = Atchung.fatal();
        Atchung.onFatal(Fatal.THROW);
    }

    @AfterEach
    void restoreIt() {
        Atchung.onFatal(previous);
    }

    /** A bus, a hand clock, the document's ledger and its steps, a job lane run by hand, and every run's end heard. */
    private static final class Rig {
        final Atchung bus = Atchung.create();
        final HandClock clock = new HandClock(bus);
        final Tick tick = bus.tick(null).alarm(clock).whenOverdue(Tick.Overdue.FAIL);
        final Ledger.Builder<Doc> docs = Ledger.of(Doc.EMPTY);
        final Step<Doc, Valid> begin = docs.step("begin", (d, v, out) -> {
            out.result(v);
            return new Doc(d.attempts + 1, d.saved, d.log).did("begin " + v.text());
        });
        final Step<Doc, Written> markSaved = docs.step("markSaved", (d, w, out) -> {
            out.result(new Saved(w.text()));
            return new Doc(d.attempts, w.text(), d.log).did("saved " + w.text());
        });
        final Step<Doc, Object> note = docs.step("note", (d, o, out) -> d.did("note " + name(o)));
        final Ledger<Doc> doc = docs.build(tick.inbox("doc"), "test.doc", 256);   // a hundred keys' runs at once

        /** Requests waiting for the job lane; {@link #work()} runs them, as the job lane would. */
        final ArrayDeque<Runnable> waiting = new ArrayDeque<>();
        final Executor jobs = waiting::add;
        final List<Object> ended = new ArrayList<>();
        final List<String> wrote = new ArrayList<>();
        /** The cause each job and each commit of the document worked in, in order. */
        final List<Long> causes = new ArrayList<>();

        Flow flow;

        Flow build(Flow.Builder<?> b) {
            flow = b.build(tick.inbox("flow"), bus, jobs);
            bus.subscribe(flow.ended(), e -> ended.add(e.outcome()));
            return flow;
        }

        /** The usual save: validate, begin on the document, write on the job lane, then mark it saved. */
        Flow.Builder<Pressed> save() {
            return Flow.on("save", Pressed.TOPIC)
                    .then(Pressed.class, Flow.decide(FlowTest::validate))
                    .then(Valid.class, Flow.mutate(doc, begin))
                    .then(Valid.class, Flow.work(this::write))
                    .within(SLOW)
                    .then(Written.class, Flow.mutate(doc, markSaved));
        }

        Written write(Valid v) {
            wrote.add(v.text());
            causes.add(Cause.current());
            return new Written(v.text());
        }

        void press(String text) {
            bus.publish(Pressed.TOPIC, new Pressed(text));
            settle();
        }

        /** Run every job waiting, oldest first, then let the replies through. */
        void work() {
            while (!waiting.isEmpty()) {
                waiting.poll().run();
            }
            settle();
        }

        /** Run the newest waiting job only. */
        void workNewest() {
            waiting.pollLast().run();
            settle();
        }

        void settle() {
            tick.run(System.nanoTime() + 60_000_000_000L);
        }

        void later(Duration by) {
            clock.advance(by);
            settle();
        }

        Doc doc() {
            return doc.state().value();
        }
    }

    static Object validate(Pressed p) {
        return p.text().isBlank() ? new Invalid("nothing to save") : new Valid(p.text());
    }

    private static String name(Object o) {
        return o instanceof TimedOut ? "TimedOut" : String.valueOf(o);
    }

    // ------------------------------------------------------------------------------------------- places

    @Test
    void aRunGoesThroughADecisionAMutationAJobAndAMutation() {
        Rig r = new Rig();
        r.build(r.save().retrigger(Retrigger.IGNORE));

        r.press("hello");
        assertEquals(1, r.waiting.size(), "the write waits on the job lane");
        assertEquals("begin hello;", r.doc().log(), "the mutation before the job ran on the document's owner");
        assertEquals(1, r.flow.open());

        r.work();

        assertEquals(List.of("hello"), r.wrote);
        assertEquals(new Doc(1, "hello", "begin hello;saved hello;"), r.doc());
        assertEquals(List.of(new Saved("hello")), r.ended, "the run ended with the last step's outcome");
        assertEquals(0, r.flow.open());
    }

    @Test
    void theOutcomesTypePicksTheNextStep() {
        Rig r = new Rig();
        r.build(Flow.on("save", Pressed.TOPIC)
                .then(Pressed.class, Flow.decide(FlowTest::validate))
                .then(Valid.class, Flow.work(r::write))
                .within(SLOW)
                .or(Invalid.class, Flow.mutate(r.doc, r.note))
                .retrigger(Retrigger.IGNORE));

        r.press("  ");

        assertEquals("note Invalid[why=nothing to save];", r.doc().log());
        assertTrue(r.waiting.isEmpty(), "an invalid save asks no job");
        assertEquals(1, r.ended.size());
    }

    @Test
    void aJobThatOutlivesItsLinksBoundTimesOutAndItsLateReplyIsDropped() {
        Rig r = new Rig();
        r.build(Flow.on("save", Pressed.TOPIC)
                .then(Pressed.class, Flow.decide(FlowTest::validate))
                .then(Valid.class, Flow.work(r::write))
                .within(Duration.ofMillis(500))
                .then(Written.class, Flow.mutate(r.doc, r.markSaved))
                .or(TimedOut.class, Flow.mutate(r.doc, r.note))
                .retrigger(Retrigger.IGNORE));

        r.press("slow");
        r.later(Duration.ofSeconds(1));

        assertEquals("note TimedOut;", r.doc().log(), "the timeout is an outcome the next link takes");
        assertEquals(0, r.flow.open());

        r.work();

        assertEquals(List.of("slow"), r.wrote, "the job still ran");
        assertEquals("", r.doc().saved(), "and its reply reached nothing: the run was over");
        assertEquals(1, r.ended.size());
    }

    // ------------------------------------------------------------------------------------------- retrigger

    @Test
    void aFlowThatSaysNothingOfRetriggeringDoesNotBuild() {
        Rig r = new Rig();
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> r.build(r.save()));
        assertTrue(e.getMessage().contains("FQ4"), e.getMessage());
    }

    @Test
    void ignoreDropsATriggerWhileARunIsOpen() {
        Rig r = new Rig();
        r.build(r.save().retrigger(Retrigger.IGNORE));

        r.press("a");
        r.press("b");
        r.work();

        assertEquals(List.of("a"), r.wrote);
        assertEquals(1, r.flow.dropped());
        assertEquals(List.of(new Saved("a")), r.ended);

        r.press("c");
        r.work();

        assertEquals(List.of("a", "c"), r.wrote, "once the run ended, a trigger starts one again");
    }

    @Test
    void restartCutsTheOpenRunKeepsWhatItCommittedAndDropsItsLateReply() {
        Rig r = new Rig();
        r.build(r.save().retrigger(Retrigger.RESTART));

        r.press("a");
        r.press("b");

        assertEquals(List.of(new Cancelled("save", Cancelled.Why.RESTARTED)), r.ended, "a was cut when b came");
        assertEquals(1, r.flow.open(), "and b is the one run open");

        r.work();   // a's job, then b's

        assertEquals(List.of("a", "b"), r.wrote, "a's job had been asked, so it ran");
        assertEquals(2, r.doc().attempts(), "a's begin stays committed (FQ5)");
        assertEquals("b", r.doc().saved(), "a's reply went to no run");
        assertEquals("begin a;begin b;saved b;", r.doc().log());
        assertEquals(List.of(new Cancelled("save", Cancelled.Why.RESTARTED), new Saved("b")), r.ended);
    }

    @Test
    void aCutRunLetsGoOfWhatItHeldAndSaysSoToWhoeverItAsked() {
        Rig r = new Rig();
        Topic<Flow.Asked> asked = Flow.asked("ask", "step");
        List<String> heard = new ArrayList<>();
        r.bus.subscribe(asked, a -> heard.add("asked " + a.run()));
        r.bus.subscribe(Flow.cut(asked), c -> heard.add("cut " + c.run()));
        r.build(Flow.on("ask", Pressed.TOPIC)
                .then(Pressed.class, Flow.ask(asked)).within(SLOW)
                .retrigger(Retrigger.RESTART));

        r.press("a");
        r.press("b");

        assertEquals(3, heard.size(), heard.toString());
        assertEquals(heard.get(0).replace("asked", "cut"), heard.get(1), "a's ask is cut, by the run it named");
        assertEquals(1, r.flow.held(), "only b is held: no answer to a need come to release it");

        r.later(SLOW.plusSeconds(1));   // b's step runs out of time, and no link takes that
        assertEquals(heard.get(2).replace("asked", "cut"), heard.get(3), heard.toString());
        assertEquals(0, r.flow.held());
        assertEquals(0, r.flow.open());
    }

    @Test
    void aRunAnsweredInTimeIsNotCut() {
        Rig r = new Rig();
        Topic<Flow.Asked> asked = Flow.asked("ask", "step");
        List<Object> cut = new ArrayList<>();
        r.bus.subscribe(asked, a -> Flow.answer(r.bus, "ask", a, "done"));
        r.bus.subscribe(Flow.cut(asked), cut::add);
        r.build(Flow.on("ask", Pressed.TOPIC)
                .then(Pressed.class, Flow.ask(asked)).within(SLOW)
                .then(String.class, Flow.decide(s -> s + "!"))
                .retrigger(Retrigger.RESTART));

        r.press("a");
        r.settle();   // the answer, published inside the tick, is the next tick's

        assertEquals(List.of("done!"), r.ended);
        assertEquals(List.of(), cut);
        assertEquals(0, r.flow.held());
    }

    @Test
    void restartingTwiceInARowLeavesOnlyTheLast() {
        Rig r = new Rig();
        r.build(r.save().retrigger(Retrigger.RESTART));

        r.press("a");
        r.press("b");
        r.press("c");
        r.work();

        assertEquals("c", r.doc().saved());
        assertEquals(0, r.flow.open());
        assertEquals(List.of(new Cancelled("save", Cancelled.Why.RESTARTED),
                new Cancelled("save", Cancelled.Why.RESTARTED), new Saved("c")), r.ended);
    }

    @Test
    void queueRunsEachTriggerInTurn() {
        Rig r = new Rig();
        r.build(r.save().queue(1));

        r.press("a");
        r.press("b");
        r.press("c");   // over the queue's one

        assertEquals(1, r.flow.dropped());
        r.work();   // a's job; its run ends and b's starts, asking its own
        assertEquals(1, r.waiting.size());
        r.work();

        assertEquals(List.of("a", "b"), r.wrote);
        assertEquals(List.of(new Saved("a"), new Saved("b")), r.ended);
        assertEquals(0, r.flow.open());
    }

    // ------------------------------------------------------------------------------- a run is a cause (flows-first P2)

    private static final Cause.Source CLICKS = Cause.source("flow test clicks", Cause.Kind.INPUT);

    /** A press, as a click would make it: inside a cause of its own, which is returned. */
    private static long click(Rig r, String text) {
        long click = CLICKS.next();
        Cause.within(click, () -> r.bus.publish(Pressed.TOPIC, new Pressed(text)));
        r.settle();
        return click;
    }

    @Test
    void aRunIsACauseOfItsOwnAndItsJobAndItsCommitsWorkInIt() {
        Rig r = new Rig();
        r.build(r.save().retrigger(Retrigger.IGNORE));
        r.doc.state().onCommit(v -> r.causes.add(Cause.current()));
        List<Long> ended = new ArrayList<>();
        r.bus.subscribe(r.flow.ended(), e -> ended.add(Cause.current()));

        long click = click(r, "a");
        r.work();

        assertEquals(3, r.causes.size(), "the begin commit, the job, the saved commit: " + r.causes);
        long run = r.causes.get(0);
        assertEquals(Cause.Kind.RUN, Cause.kindOf(run));
        assertTrue(run != click, "the run is a cause of its own, not the click's");
        assertEquals(List.of(run, run, run), r.causes, "the job and both commits are the run's, though the second"
                + " step was delivered in the click and the last in the job's reply");
        assertEquals(List.of(run), ended, "and its end is said in it");
    }

    @Test
    void eachQueuedRunIsACauseOfItsOwn() {
        Rig r = new Rig();
        r.build(r.save().queue(1));

        click(r, "a");
        click(r, "b");
        r.work();
        r.work();

        assertEquals(2, r.causes.size(), r.causes.toString());
        assertTrue(!r.causes.get(0).equals(r.causes.get(1)), "b's run is not a's, though a's end began it: "
                + r.causes);
        assertEquals(Cause.sourceOf(r.causes.get(0)), Cause.sourceOf(r.causes.get(1)), "both the flow's");
    }

    @Test
    void manyRunsAreIndependentAndEachReplyFindsItsOwnRun() {
        Rig r = new Rig();
        r.build(r.save().retrigger(Retrigger.MANY));

        r.press("a");
        r.press("b");
        assertEquals(2, r.flow.open());

        r.workNewest();   // b's reply first
        r.workNewest();

        assertEquals(List.of("b", "a"), r.wrote);
        assertEquals(List.of(new Saved("b"), new Saved("a")), r.ended, "each reply went on in the run that asked");
        assertEquals("begin a;begin b;saved b;saved a;", r.doc().log());
    }

    // ------------------------------------------------------------------------------------------- the whole run

    @Test
    void aBoundOnTheWholeRunCutsItAndOnCancelHearsIt() {
        Rig r = new Rig();
        r.build(r.save()
                .runWithin(Duration.ofSeconds(1))
                .onCancel(Flow.mutate(r.doc, r.note))
                .retrigger(Retrigger.IGNORE));

        r.press("a");
        r.later(Duration.ofSeconds(2));

        Cancelled bound = new Cancelled("save", Cancelled.Why.BOUND);
        assertEquals(List.of(bound), r.ended);
        assertEquals("begin a;note " + bound + ";", r.doc().log());
        assertEquals(0, r.flow.open());

        r.work();

        assertEquals("", r.doc().saved(), "the cut run's reply went nowhere");
    }

    @Test
    void aRunThatEndsInTimeIsNotCancelled() {
        Rig r = new Rig();
        r.build(r.save()
                .runWithin(Duration.ofSeconds(1))
                .onCancel(Flow.mutate(r.doc, r.note))
                .retrigger(Retrigger.IGNORE));

        r.press("a");
        r.work();
        r.later(Duration.ofSeconds(2));

        assertEquals(List.of(new Saved("a")), r.ended);
        assertEquals("begin a;saved a;", r.doc().log(), "onCancel ran for no run");
    }

    // ------------------------------------------------------------------------------------------- asked (F2)

    @Test
    void anAskedStepIsAnsweredByWhoeverHearsItsTopicAndTheRunGoesOn() {
        Rig r = new Rig();
        Topic<Flow.Asked> count = Flow.asked("save", "count");
        assertEquals("flow.save.count", count.name());
        // An owner elsewhere, as a generated wiring places one: it hears the step's topic on its own inbox and answers.
        List<String> heard = new ArrayList<>();
        Inbox owner = r.tick.inbox("owner");
        owner.subscribe(count, a -> {
            heard.add(Thread.currentThread().getName() + ":" + a.request());
            Flow.answer(r.bus, "save", a, new Saved(((Valid) a.request()).text()));
        }, 64);
        r.flow = Flow.on("save", Pressed.TOPIC)
                .then(Pressed.class, Flow.decide(FlowTest::validate))
                .then(Valid.class, Flow.ask(count))
                .within(SLOW)
                .retrigger(Retrigger.IGNORE)
                .build(r.tick.inbox("flow"), r.bus);
        r.bus.subscribe(r.flow.ended(), e -> r.ended.add(e.outcome()));

        r.press("hi");
        assertEquals(1, r.flow.open(), "the answer, published inside the tick, is the next tick's");
        r.settle();

        assertEquals(1, heard.size(), heard.toString());
        assertEquals(List.of(new Saved("hi")), r.ended, "the answer went on as the step's outcome");
        assertEquals(0, r.flow.open());
    }

    @Test
    void aStepAnsweredWithNullIsRefusedAndAFlowWithNoJobLaneTakesNoWork() {
        Rig r = new Rig();
        assertThrows(IllegalStateException.class,
                () -> Flow.answer(r.bus, "save", new Flow.Asked(1, "x"), null));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> r.save().retrigger(Retrigger.IGNORE).build(r.tick.inbox("flow"), r.bus));
        assertTrue(e.getMessage().contains("has a work step and no job lane"), e.getMessage());
    }

    @Test
    void aToldStepIsHeardWhereItIsToldAndEndsTheRunWithNothingWaiting() {
        Rig r = new Rig();
        Topic<Flow.Asked> shake = Flow.asked("save", "shake");
        // A view elsewhere, as a generated wiring places one on a profile's told place: it hears and never answers.
        List<Object> told = new ArrayList<>();
        r.tick.inbox("view").subscribe(shake, a -> told.add(a.request()), 64);
        r.flow = Flow.on("save", Pressed.TOPIC)
                .then(Pressed.class, Flow.tell(shake))
                .retrigger(Retrigger.IGNORE)
                .build(r.tick.inbox("flow"), r.bus);
        r.bus.subscribe(r.flow.ended(), e -> r.ended.add(e.outcome()));

        r.press("hi");
        r.settle();

        assertEquals(List.of(new Pressed("hi")), told);
        assertEquals(0, r.flow.open(), "nothing waits on a told step: " + r.ended);
        assertEquals(1, r.ended.size(), r.ended.toString());
        assertTrue(r.ended.getFirst() instanceof sibarum.atchung.Stopped, "the run stops where it told: " + r.ended);
    }

    /**
     * flows-first P5: a told link of its own is a progress report, and the run goes on past it with what came before;
     * a told alternative is a branch that reports and ends its run.
     */
    @Test
    void aViewReadAnsweredWithNothingEndsItsRunAndOneAnsweredGoesOn() {
        Rig r = new Rig();
        Topic<Flow.Asked> read = Flow.asked("save", "textOf");
        // The view's drain, as a generated read's mailbox answers: what the view knows, or nothing (flows-first FFQ5).
        r.tick.inbox("view").subscribe(read, a -> Flow.answerOrStop(r.bus, "save", "textOf", a,
                ((Pressed) a.request()).text().isEmpty() ? null : new Saved(((Pressed) a.request()).text())), 64);
        r.flow = Flow.on("save", Pressed.TOPIC)
                .then(Pressed.class, Flow.ask(read))
                .then(Saved.class, Flow.decide(s -> s))
                .retrigger(Retrigger.MANY)
                .build(r.tick.inbox("flow"), r.bus);
        r.bus.subscribe(r.flow.ended(), e -> r.ended.add(e.outcome()));

        r.press("hi");
        r.press("");
        r.settle();

        assertEquals(2, r.ended.size(), r.ended.toString());
        assertTrue(r.ended.contains(new Saved("hi")), "the answered read went on: " + r.ended);
        assertTrue(r.ended.contains(new sibarum.atchung.Stopped("save", "textOf")),
                "the read that found nothing ended its run, at the step: " + r.ended);
        assertEquals(0, r.flow.open());
    }

    @Test
    void aToldLinkOfItsOwnPassesOnWhatItTookAndAToldAlternativeEndsItsRun() {
        Rig r = new Rig();
        Topic<Flow.Asked> working = Flow.asked("save", "working");
        Topic<Flow.Asked> refused = Flow.asked("save", "refused");
        List<Object> told = new ArrayList<>();
        r.tick.inbox("view").subscribe(working, a -> told.add("working " + a.request()), 64);
        r.tick.inbox("view").subscribe(refused, a -> told.add("refused " + a.request()), 64);
        r.flow = Flow.on("save", Pressed.TOPIC)
                .then(Pressed.class, Flow.tell(working))
                .then(Pressed.class, Flow.decide(p -> p.text().isEmpty() ? p : new Saved(p.text())))
                .then(Saved.class, Flow.decide(s -> s))
                .or(Pressed.class, Flow.tell(refused))
                .retrigger(Retrigger.MANY)
                .build(r.tick.inbox("flow"), r.bus);
        r.bus.subscribe(r.flow.ended(), e -> r.ended.add(e.outcome()));

        r.press("hi");
        r.press("");
        r.settle();

        assertEquals(List.of("working " + new Pressed("hi"), "working " + new Pressed(""),
                "refused " + new Pressed("")), told);
        assertEquals(2, r.ended.size(), r.ended.toString());
        assertTrue(r.ended.contains(new Saved("hi")), "the run went on past its report: " + r.ended);
        assertTrue(r.ended.stream().anyMatch(o -> o instanceof sibarum.atchung.Stopped),
                "the told alternative ended its run: " + r.ended);
    }

    @Test
    void aTriggerTheFlowsFilterRefusesStartsNoRunAndMeetsNoRetriggerPolicy() {
        Rig r = new Rig();
        r.flow = Flow.on("save", Pressed.TOPIC)
                .where(p -> p.text().equals("save"))
                .then(Pressed.class, Flow.decide(p -> new Saved(p.text())))
                .retrigger(Retrigger.IGNORE)
                .build(r.tick.inbox("flow"), r.bus);
        r.bus.subscribe(r.flow.ended(), e -> r.ended.add(e.outcome()));

        r.press("other");
        r.press("save");
        r.press("another");
        r.settle();

        assertEquals(List.of(new Saved("save")), r.ended, "only the press it is for ran, and IGNORE dropped none");
        assertEquals(0, r.flow.dropped());
    }

    // ------------------------------------------------------------------------------------------- waits (flows-first P1)

    /** A press of a widget by its address, as the GUI's {@code Button.Pressed} is. */
    record Tap(String address) {
        static final Topic<Tap> TOPIC = Topic.of("test.tap", Tap.class);
    }

    record Confirmed(Tap by) {
    }

    record Declined(Tap by) {
    }

    /** Delete, then wait for the dialog's OK or Cancel: two presses of one type, told apart by address. */
    private static Flow.Builder<Pressed> confirmDelete(Rig r) {
        return Flow.on("delete", Pressed.TOPIC)
                .any(Branch.of(Tap.TOPIC, (in, t) -> t.address().equals("dialog.ok"), Confirmed::new),
                        Branch.of(Tap.TOPIC, (in, t) -> t.address().equals("dialog.cancel"), Declined::new))
                .within(SLOW)
                .then(Confirmed.class, Flow.mutate(r.doc, r.note))
                .or(Declined.class, Flow.mutate(r.doc, r.note))
                .or(TimedOut.class, Flow.mutate(r.doc, r.note))
                .retrigger(Retrigger.IGNORE);
    }

    private static void tap(Rig r, String address) {
        r.bus.publish(Tap.TOPIC, new Tap(address));
        r.settle();
    }

    @Test
    void aDialogsConfirmOrCancelIsAWaitForTheFirstOfTwoPressesToldApartByAddress() {
        Rig r = new Rig();
        r.build(confirmDelete(r));

        r.press("row 3");
        tap(r, "toolbar.zoom");    // another press: not this wait's
        tap(r, "dialog.cancel");
        r.press("row 4");
        tap(r, "dialog.ok");

        assertEquals("note Declined[by=Tap[address=dialog.cancel]];note Confirmed[by=Tap[address=dialog.ok]];",
                r.doc().log());
        assertEquals(0, r.flow.open());
    }

    @Test
    void aDialogNobodyAnswersEndsAtItsBound() {
        Rig r = new Rig();
        r.build(confirmDelete(r));

        r.press("row 3");
        r.later(SLOW);
        tap(r, "dialog.ok");

        assertEquals("note TimedOut;", r.doc().log(), "and the late OK reached no run");
        assertEquals(0, r.flow.open());
    }

    @Test
    void aWaitThatStatesNoBoundIsHeldToTheRuns() {
        Rig r = new Rig();
        r.build(Flow.on("delete", Pressed.TOPIC)
                .any(Branch.of(Tap.TOPIC))
                .then(Tap.class, Flow.mutate(r.doc, r.note))
                .runWithin(Duration.ofSeconds(1))
                .retrigger(Retrigger.IGNORE));

        r.press("row 3");
        r.later(Duration.ofSeconds(2));

        assertEquals(List.of(new Cancelled("delete", Cancelled.Why.BOUND)), r.ended,
                "the run's bound cut it; the tick's default, which fails, was never reached");
    }

    // ------------------------------------------------------------------------------------------- keyed (flows-first P1)

    @Test
    void keyedIgnoreDropsASecondTriggerOfOneKeyAndLeavesEveryOtherKeyFree() {
        Rig r = new Rig();
        r.build(r.save().keyed(Pressed::text).retrigger(Retrigger.IGNORE));

        r.press("a");
        r.press("b");
        r.press("a");

        assertEquals(1, r.flow.dropped(), "the second a, while a's run was open");
        assertEquals(1, r.flow.open("a"));
        assertEquals(1, r.flow.open("b"));
        r.work();

        assertEquals(List.of("a", "b"), r.wrote);
        assertEquals(List.of(new Saved("a"), new Saved("b")), r.ended);
        assertEquals(0, r.flow.open());
    }

    @Test
    void keyedRestartCutsOnlyTheRunOfTheTriggersKey() {
        Rig r = new Rig();
        r.build(r.save().keyed(Pressed::text).retrigger(Retrigger.RESTART));

        r.press("a");
        r.press("b");
        r.press("a");

        assertEquals(List.of(new Cancelled("save", Cancelled.Why.RESTARTED)), r.ended, "only the first a was cut");
        assertEquals(2, r.flow.open());
        r.work();

        assertEquals(List.of("a", "b", "a"), r.wrote, "every job asked ran");
        assertEquals(3, r.ended.size(), r.ended.toString());
        assertTrue(r.ended.containsAll(List.of(new Saved("a"), new Saved("b"))), r.ended.toString());
        assertEquals(0, r.flow.open());
    }

    @Test
    void keyedQueueHoldsItsBoundForEachKey() {
        Rig r = new Rig();
        r.build(r.save().keyed(Pressed::text).queue(1));

        r.press("a");
        r.press("a");   // queued behind a
        r.press("a");   // over a's one
        r.press("b");   // its own key: runs at once

        assertEquals(1, r.flow.dropped());
        assertEquals(2, r.flow.open());
        r.work();       // a's and b's jobs; a's run ends and the queued a starts
        r.work();

        assertEquals(List.of("a", "b", "a"), r.wrote);
        assertEquals(0, r.flow.open());
    }

    /**
     * A run per key, and every key moving in one round, as typing into a hundred documents in one frame is: the
     * coordinator queues a step for each, more than an unkeyed flow's mailboxes hold, and none is a fault.
     */
    @Test
    void aHundredKeysMovingInOneRoundAreNoOverflow() {
        Rig r = new Rig();
        r.build(r.save().keyed(Pressed::text).retrigger(Retrigger.RESTART));
        for (int i = 0; i < 100; i++) {
            r.press("doc" + i);
        }
        assertEquals(100, r.flow.open());

        r.work();   // every job's reply comes back in the same round

        assertEquals(100, r.wrote.size());
        assertEquals(100, r.ended.size());
        assertEquals(0, r.flow.open());
    }

    @Test
    void aKeyedManyFlowDoesNotBuild() {
        Rig r = new Rig();
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> r.build(r.save().keyed(Pressed::text).retrigger(Retrigger.MANY)));
        assertTrue(e.getMessage().contains("keyed and MANY"), e.getMessage());
    }

    // ------------------------------------------------------------------------------- during (flows-first P3)

    /** A drag's end, at the address of what it dragged, as the GUI's {@code Slider.Committed} is. */
    record Drop(String address) {
        static final Topic<Drop> TOPIC = Topic.of("test.drop", Drop.class);
    }

    /** A drag that follows its own widget: started by its first move, each move told on, ended by its drop. */
    private static Flow.Builder<Tap> drag(Topic<Flow.Asked> moved) {
        return Flow.on("drag", Tap.TOPIC)
                .keyed(Tap::address)
                .during(Branch.ofRun(Tap.TOPIC, (first, t) -> t.address().equals(((Tap) first).address())),
                        Flow.tell(moved))
                .until(Branch.ofRun(Drop.TOPIC, (first, d) -> d.address().equals(((Tap) first).address())))
                .within(SLOW)
                .retrigger(Retrigger.IGNORE);
    }

    @Test
    void aDragIsOneRunItsMovesEachToldAndItsDropItsEnd() {
        Rig r = new Rig();
        Topic<Flow.Asked> moved = Flow.asked("drag", "moved");
        List<Object> told = new ArrayList<>();
        r.tick.inbox("view").subscribe(moved, a -> told.add(a.request()), 64);
        r.flow = drag(moved).build(r.tick.inbox("flow"), r.bus);
        r.bus.subscribe(r.flow.ended(), e -> r.ended.add(e.outcome()));

        tap(r, "s1");
        tap(r, "s1");
        tap(r, "s1");
        assertEquals(1, r.flow.open(), "one run, though three moves");
        assertEquals(0, r.flow.dropped(), "a move of the run's own widget is its item, not a retrigger IGNORE drops");
        r.bus.publish(Drop.TOPIC, new Drop("s1"));
        r.settle();

        assertEquals(List.of(new Tap("s1"), new Tap("s1"), new Tap("s1")), told, "the first move is the stream's too");
        assertEquals(0, r.flow.open());
        assertEquals(List.of(new Drop("s1")), r.ended, "it ends with its drop");
    }

    @Test
    void twoDragsAtOnceEachHearOnlyTheirOwnWidget() {
        Rig r = new Rig();
        Topic<Flow.Asked> moved = Flow.asked("drag", "moved");
        List<Object> told = new ArrayList<>();
        r.tick.inbox("view").subscribe(moved, a -> told.add(a.request()), 64);
        r.flow = drag(moved).build(r.tick.inbox("flow"), r.bus);
        r.bus.subscribe(r.flow.ended(), e -> r.ended.add(e.outcome()));

        tap(r, "a");
        tap(r, "b");
        tap(r, "a");
        r.bus.publish(Drop.TOPIC, new Drop("b"));
        r.settle();
        tap(r, "a");

        assertEquals(List.of(new Tap("a"), new Tap("b"), new Tap("a"), new Tap("a")), told,
                "each move told once, by its own widget's run");
        assertEquals(1, r.flow.open("a"), "a still drags");
        assertEquals(List.of(new Drop("b")), r.ended);
    }

    @Test
    void aDuringRunsOnlyAToldStepOrAMutationAndNeedsItsUntil() {
        Topic<Flow.Asked> moved = Flow.asked("drag", "moved");
        assertThrows(IllegalArgumentException.class, () -> Flow.on("drag", Tap.TOPIC)
                .during(Branch.of(Tap.TOPIC), Flow.ask(moved)));
        Rig r = new Rig();
        assertThrows(IllegalStateException.class, () -> Flow.on("drag", Tap.TOPIC)
                .during(Branch.of(Tap.TOPIC), Flow.tell(moved)).within(SLOW).retrigger(Retrigger.IGNORE)
                .build(r.tick.inbox("flow"), r.bus));
        assertThrows(IllegalStateException.class, () -> Flow.on("drag", Tap.TOPIC)
                .then(Tap.class, Flow.tell(moved)).until(Branch.of(Drop.TOPIC)));
    }

    // ------------------------------------------------------------------------- several triggers (flows plan §7.11)

    /** The same save asked by a key, which carries a chord. */
    record Chord(String keys, String text) {
        static final Topic<Chord> TOPIC = Topic.of("test.chord", Chord.class);
    }

    private static Flow.Builder<Object> pressedOrChord(Rig r) {
        return Flow.on("save", Pressed.TOPIC).where(p -> !p.text().equals("not this"))
                .orOn(Chord.TOPIC, c -> c.keys().equals("ctrl+s"))
                .then(Pressed.class, Flow.decide(FlowTest::validate))
                .or(Chord.class, Flow.decide(c -> new Valid(c.text())))
                .then(Valid.class, Flow.work(r::write));
    }

    @Test
    void eachTriggerStartsARunThroughItsOwnFirstStepAndTheRestIsShared() {
        Rig r = new Rig();
        r.build(pressedOrChord(r).retrigger(Retrigger.MANY));
        r.press("a");
        r.bus.publish(Chord.TOPIC, new Chord("ctrl+s", "b"));
        r.bus.publish(Chord.TOPIC, new Chord("ctrl+w", "no"));
        r.press("not this");
        r.work();
        assertEquals(List.of("a", "b"), r.wrote);
        assertEquals(List.of(new Written("a"), new Written("b")), r.ended);
        assertEquals(0, r.flow.open());
    }

    @Test
    void thePolicyComparesRunsWhicheverTriggerStartedThem() {
        Rig r = new Rig();
        r.build(pressedOrChord(r).retrigger(Retrigger.RESTART));
        r.press("a");
        r.bus.publish(Chord.TOPIC, new Chord("ctrl+s", "b"));
        r.settle();
        assertEquals(List.of(new Cancelled("save", Cancelled.Why.RESTARTED)), r.ended);
        assertEquals(1, r.flow.open());

        Rig i = new Rig();
        i.build(pressedOrChord(i).retrigger(Retrigger.IGNORE));
        i.press("a");
        i.bus.publish(Chord.TOPIC, new Chord("ctrl+s", "b"));
        i.settle();
        assertEquals(1, i.flow.dropped());
        i.work();
        assertEquals(List.of("a"), i.wrote);
    }

    @Test
    void aQueuedTriggerOfAnotherTypeRunsNextAndAKeyIsReadFromEither() {
        Rig r = new Rig();
        r.build(pressedOrChord(r)
                .keyed(t -> t instanceof Pressed p ? p.text() : ((Chord) t).text())
                .queue(4));
        r.press("a");
        r.bus.publish(Chord.TOPIC, new Chord("ctrl+s", "a"));
        r.bus.publish(Chord.TOPIC, new Chord("ctrl+s", "b"));
        r.settle();
        assertEquals(1, r.flow.open("a"), "the chord on a waits behind the press on a");
        assertEquals(1, r.flow.open("b"));
        r.work();
        r.work();
        assertEquals(List.of("a", "b", "a"), r.wrote);
    }

    /** Two triggers on one topic, each its own filter: a message both pass starts one run. */
    @Test
    void twoTriggersOnOneTopicStartOneRunForOneMessage() {
        Rig r = new Rig();
        r.build(Flow.on("save", Pressed.TOPIC).where(p -> p.text().startsWith("a"))
                .orOn(Pressed.TOPIC, p -> p.text().endsWith("z"))
                .then(Pressed.class, Flow.decide(FlowTest::validate))
                .retrigger(Retrigger.MANY));
        r.press("az");
        r.press("a");
        r.press("z");
        r.press("m");
        assertEquals(List.of(new Valid("az"), new Valid("a"), new Valid("z")), r.ended);
    }

    @Test
    void aTriggerIsNamedBeforeTheKeyAndAFilterBeforeTheNextTrigger() {
        assertThrows(IllegalStateException.class,
                () -> Flow.on("save", Pressed.TOPIC).keyed(Pressed::text).orOn(Chord.TOPIC));
        assertThrows(IllegalStateException.class,
                () -> Flow.on("save", Pressed.TOPIC).orOn(Chord.TOPIC).where(t -> true));
    }
}

package dev.vexelray.runtime.model;

import static dev.vexelray.runtime.model.ModelTest.DOC;
import static dev.vexelray.runtime.model.ModelTest.ENV;
import static dev.vexelray.runtime.model.ModelTest.binding;
import static dev.vexelray.runtime.model.ModelTest.clean;
import static dev.vexelray.runtime.model.ModelTest.error;
import static dev.vexelray.runtime.model.ModelTest.job;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.vexelray.runtime.model.Flow.Retrigger;
import dev.vexelray.runtime.model.Flow.Step;
import dev.vexelray.runtime.model.Flow.Wait;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The flows plan's checks (§5) on hand-built models (F1): each fails at the model, naming the flow and the step.
 */
final class FlowModelTest {

    static final Type SAVING = Type.of("app.Saving");
    static final Type PRESSED = Type.of("app.Pressed");
    static final Type VALID = Type.of("app.Valid");
    static final Type INVALID = Type.of("app.Invalid");
    static final Type WRITE = Type.of("app.Write");
    static final Type WRITTEN = Type.of("app.Written");
    static final Type WRITE_FAILED = Type.of("app.WriteFailed");
    static final Type SAVE_FAILED = Type.of("app.SaveFailed");
    static final Type SETTLED = Type.of("app.Settled");
    static final Type WRITER = Type.of("app.WriteFile");
    static final Type DOCS = Type.of("app.Docs");
    static final Type TIMED_OUT = Type.of("sibarum.atchung.TimedOut");

    /** ENV, with the GUI profile's two places: a view that is told, a timeline that answers. */
    static final Environment GUI = new Environment(ENV.phases(), ENV.modes(), ENV.roots(), ENV.handBacks(),
            ENV.refused(), ENV.applicationMainThread(), ENV.viewFloor(), ENV.stages(), Set.of(), false,
            List.of(new Environment.Place("view", true), new Environment.Place("timeline", false)));

    /**
     * The plan's §1 save: validate, shake if invalid, else fade, write the file off the GUI thread, mark the document
     * saved, and end with SaveFailed if the write failed.
     */
    static Flow.Builder save() {
        return Flow.on("save", SAVING, PRESSED)
                .then(Step.decide("validate", PRESSED, VALID, INVALID))
                .then(Step.at("timeline", "fade", VALID, WRITE),
                        Step.at("view", "shake", INVALID))
                .then(Step.work("write", WRITER, WRITE, WRITTEN, WRITE_FAILED))
                .then(Step.mutate("markSaved", DOC, WRITTEN),
                        Step.decide("failed", WRITE_FAILED, SAVE_FAILED))
                .ends(SAVE_FAILED)
                .retrigger(Retrigger.IGNORE);
    }

    /** A runtime that has what the save flow needs: its trigger's edge, Doc's owner, the writing job. */
    static Model.Builder runtime(Environment env) {
        return Model.in(env)
                .channel(Channel.edge(PRESSED, "app.Pressed.TOPIC"))
                .channel(Channel.edge(WRITE, "app.Write.TOPIC"))
                .channel(Channel.edge(WRITTEN, "app.Written.TOPIC"))
                .channel(Channel.state(DOC, "app.Doc.TOPIC"))
                .part(binding(DOCS, Bound.owns(DOC)))
                .part(job(WRITER, Part.Job.Kind.JOB, WRITE, WRITTEN));
    }

    /** {@code flow} in a runtime that has what it needs; the writing job only if a step runs it, or its reply is lost. */
    static Model.Outcome check(Flow flow) {
        boolean works = flow.links().stream().flatMap(l -> l.alternatives().stream())
                .anyMatch(s -> s.place() == Flow.Place.JOB);
        if (works) {
            return runtime(GUI).flow(flow).build().check();
        }
        return Model.in(GUI)
                .channel(Channel.edge(PRESSED, "app.Pressed.TOPIC"))
                .channel(Channel.state(DOC, "app.Doc.TOPIC"))
                .part(binding(DOCS, Bound.owns(DOC)))
                .flow(flow).build().check();
    }

    @Test
    void thePlansSaveFlowPasses() {
        clean(check(save().build()));
        assertEquals("save.markSaved", save().build().topic(Step.decide("markSaved", DOC)));
    }

    // --- stated ---------------------------------------------------------------------------------------------------

    @Test
    void aFlowThatDoesNotSayWhatASecondTriggerDoesFails() {
        Problem e = error(check(save().retrigger(null).build()), "does not say what a second Pressed does");
        assertEquals("Saving.save", e.where().name());
        error(check(save().queue(0).build()), "queues at most 0 triggers");
        clean(check(save().queue(4).build()));
    }

    @Test
    void aTriggerIsAnEdgeWithOneTopic() {
        Model.Outcome none = Model.in(GUI).library().flow(save().build()).build().check();
        error(none, "starts on Pressed, which declares no Topic");
        Flow onDoc = Flow.on("watch", SAVING, DOC).then(Step.decide("look", DOC)).retrigger(Retrigger.MANY).build();
        error(check(onDoc), "starts on Doc, a state");
        clean(check(Flow.on("follow", SAVING, DOC).then(Step.decide("look", DOC)).retrigger(Retrigger.RESTART)
                .build()));
    }

    /**
     * flows-first P5: a told link of its own passes on what it took; the save flow's told shake, an alternative, ends
     * its run.
     */
    @Test
    void aToldLinkOfItsOwnFeedsTheNextLink() {
        clean(check(Flow.on("save", SAVING, PRESSED)
                .then(Step.at("view", "working", PRESSED))
                .then(Step.decide("validate", PRESSED, VALID, INVALID))
                .then(Step.at("timeline", "fade", VALID, WRITE),
                        Step.at("view", "shake", INVALID))
                .then(Step.work("write", WRITER, WRITE, WRITTEN, WRITE_FAILED))
                .then(Step.mutate("markSaved", DOC, WRITTEN),
                        Step.decide("failed", WRITE_FAILED, SAVE_FAILED))
                .ends(SAVE_FAILED)
                .retrigger(Retrigger.IGNORE).build()));
        error(check(Flow.on("save", SAVING, PRESSED)
                .then(Step.at("view", "working", PRESSED))
                .then(Step.work("write", WRITER, WRITE, WRITTEN, WRITE_FAILED))
                .ends(WRITTEN, WRITE_FAILED)
                .retrigger(Retrigger.IGNORE).build()),
                "takes Write, and no step before it gives one (they give [Pressed])");
    }

    @Test
    void twoFlowsOrTwoStepsOfOneFlowShareNoName() {
        error(runtime(GUI).flow(save().build()).flow(save().build()).build().check(), "two flows are named 'save'");
        Flow twice = Flow.on("twice", SAVING, PRESSED)
                .then(Step.decide("look", PRESSED, VALID))
                .then(Step.decide("look", VALID))
                .retrigger(Retrigger.IGNORE).build();
        error(check(twice), "has two steps named 'look'. Each step's topic is twice.look");
    }

    // --- a place exists --------------------------------------------------------------------------------------------

    @Test
    void aStepOnAStateNothingOwnsFailsInAWholeRuntimeOnly() {
        Model.Builder noOwner = Model.in(GUI)
                .channel(Channel.edge(PRESSED, "app.Pressed.TOPIC"))
                .channel(Channel.edge(WRITE, "app.Write.TOPIC"))
                .channel(Channel.edge(WRITTEN, "app.Written.TOPIC"))
                .part(job(WRITER, Part.Job.Kind.JOB, WRITE, WRITTEN));
        Problem e = error(noOwner.flow(save().build()).build().check(),
                "step 'markSaved' is on Doc, and nothing in this runtime owns it");
        assertEquals("markSaved", e.where().name());

        Model.Outcome library = Model.in(GUI).library()
                .channel(Channel.edge(PRESSED, "app.Pressed.TOPIC"))
                .channel(Channel.edge(WRITE, "app.Write.TOPIC"))
                .channel(Channel.edge(WRITTEN, "app.Written.TOPIC"))
                .flow(save().build()).build().check();
        clean(library);
    }

    @Test
    void aStepOnAStateOwnedBehindALinkFails() {
        Model.Spawn worker = Model.Spawn.of(Type.of("app.worker.Worker"), "app.worker.WorkerWiring",
                new Surface("worker", List.of(DOC), List.of()), Map.of(DOC, "app.DocCodec.CODEC"));
        Model.Outcome out = Model.in(GUI)
                .channel(Channel.edge(PRESSED, "app.Pressed.TOPIC"))
                .channel(Channel.edge(WRITE, "app.Write.TOPIC"))
                .channel(Channel.edge(WRITTEN, "app.Written.TOPIC"))
                .channel(Channel.state(DOC, "app.Doc.TOPIC"))
                .part(job(WRITER, Part.Job.Kind.JOB, WRITE, WRITTEN))
                .spawn(worker)
                .flow(save().build()).build().check();
        error(out, "is on Doc, which is owned in the runtime 'worker', behind a link");
    }

    @Test
    void aWorkStepRunsAJobOnWhatItHandsIt() {
        Model.Builder wrongRequest = Model.in(GUI)
                .channel(Channel.edge(PRESSED, "app.Pressed.TOPIC"))
                .channel(Channel.edge(WRITE, "app.Write.TOPIC"))
                .channel(Channel.edge(WRITTEN, "app.Written.TOPIC"))
                .channel(Channel.state(DOC, "app.Doc.TOPIC"))
                .part(binding(DOCS, Bound.owns(DOC)))
                .part(job(WRITER, Part.Job.Kind.JOB, DOC, WRITTEN));
        error(wrongRequest.flow(save().build()).build().check(), "hands WriteFile a Write, and it runs on Doc");

        Model.Builder source = Model.in(GUI)
                .channel(Channel.edge(PRESSED, "app.Pressed.TOPIC"))
                .channel(Channel.edge(WRITE, "app.Write.TOPIC"))
                .channel(Channel.edge(WRITTEN, "app.Written.TOPIC"))
                .channel(Channel.state(DOC, "app.Doc.TOPIC"))
                .part(binding(DOCS, Bound.owns(DOC)))
                .part(job(WRITER, Part.Job.Kind.SOURCE, WRITE, WRITTEN));
        error(source.flow(save().build()).build().check(), "works with WriteFile, a @Source");

        Model.Builder none = Model.in(GUI)
                .channel(Channel.edge(PRESSED, "app.Pressed.TOPIC"))
                .channel(Channel.edge(WRITE, "app.Write.TOPIC"))
                .channel(Channel.edge(WRITTEN, "app.Written.TOPIC"))
                .channel(Channel.state(DOC, "app.Doc.TOPIC"))
                .part(binding(DOCS, Bound.owns(DOC)));
        error(none.flow(save().build()).build().check(), "works with WriteFile, which is no @Job");

        Model.Builder component = Model.in(GUI)
                .channel(Channel.edge(PRESSED, "app.Pressed.TOPIC"))
                .channel(Channel.edge(WRITE, "app.Write.TOPIC"))
                .channel(Channel.edge(WRITTEN, "app.Written.TOPIC"))
                .channel(Channel.state(DOC, "app.Doc.TOPIC"))
                .part(binding(DOCS, Bound.owns(DOC)))
                .part(ModelTest.component(WRITER));
        error(component.flow(save().build()).build().check(), "works with WriteFile, a @Component");
    }

    @Test
    void aHeadlessRuntimeHasNoViewOrTimeline() {
        Model.Outcome out = runtime(ENV).flow(save().build()).build().check();
        error(out, "step 'fade' runs on the place 'timeline', which this profile does not have (it has none)");
        error(out, "step 'shake' runs on the place 'view'");
    }

    // --- the GUI is told -------------------------------------------------------------------------------------------

    @Test
    void aStepOnTheViewGivesNothingAndADaemonFlowHasNone() {
        Flow answering = Flow.on("save", SAVING, PRESSED)
                .then(Step.at("view", "ask", PRESSED, VALID))
                .then(Step.decide("go", VALID))
                .retrigger(Retrigger.IGNORE).build();
        error(check(answering), "step 'ask' is told on 'view' and gives [Valid]");

        Model.Outcome daemon = check(save().daemon().build());
        error(daemon, "step 'shake' runs on the profile's place 'view', and the flow's coordinator is a daemon");
        error(daemon, "step 'fade' runs on the profile's place 'timeline'");
    }

    // --- outcomes covered ------------------------------------------------------------------------------------------

    @Test
    void anOutcomeNoLinkTakesMustBeOneTheFlowEndsWith() {
        Flow dropped = Flow.on("save", SAVING, PRESSED)
                .then(Step.decide("validate", PRESSED, VALID, INVALID))
                .then(Step.at("timeline", "fade", VALID, WRITE))
                .then(Step.work("write", WRITER, WRITE, WRITTEN, WRITE_FAILED))
                .then(Step.mutate("markSaved", DOC, WRITTEN))
                .ends(SAVE_FAILED)
                .retrigger(Retrigger.IGNORE).build();
        Model.Outcome out = check(dropped);
        Problem invalid = error(out, "step 'validate' may give Invalid, which is taken by no step of the next link");
        assertEquals("validate", invalid.where().name());
        error(out, "step 'write' may give WriteFailed");
        assertEquals(2, out.errors().size(), out.errors().toString());

        clean(check(Flow.on("save", SAVING, PRESSED)
                .then(Step.decide("validate", PRESSED, VALID, INVALID))
                .retrigger(Retrigger.IGNORE).build()));
        error(check(Flow.on("save", SAVING, PRESSED)
                .then(Step.decide("validate", PRESSED, VALID, INVALID))
                .ends(VALID)
                .retrigger(Retrigger.IGNORE).build()), "may give Invalid, which is what the last link gives");
    }

    @Test
    void aStepNothingBeforeItGivesNeverRuns() {
        Flow f = Flow.on("save", SAVING, PRESSED)
                .then(Step.decide("validate", PRESSED, VALID))
                .then(Step.decide("ok", VALID), Step.decide("bad", INVALID), Step.decide("late", TIMED_OUT))
                .retrigger(Retrigger.IGNORE).build();
        error(check(f), "step 'bad' takes Invalid, and no step before it gives one (they give [Valid])");
        assertEquals(1, check(f).errors().size(), "a failure may always arrive, so 'late' is fine");

        Flow first = Flow.on("save", SAVING, PRESSED).then(Step.decide("validate", VALID))
                .retrigger(Retrigger.IGNORE).build();
        error(check(first), "first step 'validate' takes Valid, and the flow starts on Pressed");
    }

    @Test
    void anAlternativeAfterOneThatTakesItNeverRuns() {
        Flow f = Flow.on("save", SAVING, PRESSED)
                .then(Step.decide("validate", PRESSED, VALID, INVALID))
                .then(Step.decide("any", Flow.ANY), Step.decide("ok", VALID))
                .retrigger(Retrigger.IGNORE).build();
        error(check(f), "step 'ok' takes Valid, which a step before it in the same link already takes");
    }

    @Test
    void aStepThatCannotSayWhatItGivesIsTakenOnTrust() {
        Flow f = Flow.on("save", SAVING, PRESSED)
                .then(Step.decide("validate", PRESSED, Flow.ANY))
                .then(Step.decide("ok", VALID), Step.decide("bad", INVALID))
                .retrigger(Retrigger.IGNORE).build();
        clean(check(f));
    }

    // --- bounded ---------------------------------------------------------------------------------------------------

    @Test
    void everyWaitIsBounded() {
        Flow none = Flow.on("debounce", SAVING, PRESSED)
                .then(Step.waiting(Wait.NONE, "quiet", PRESSED, SETTLED))
                .retrigger(Retrigger.RESTART).build();
        error(check(none), "step 'quiet' waits for nothing to arrive, and says for how long nowhere");

        Flow any = Flow.on("race", SAVING, PRESSED)
                .then(Step.waiting(Wait.ANY, "first", PRESSED, SETTLED))
                .retrigger(Retrigger.MANY).build();
        error(check(any), "step 'first' is a wait with no bound, in a flow with none on its run");

        Flow onRun = Flow.on("race", SAVING, PRESSED)
                .then(Step.waiting(Wait.ANY, "first", PRESSED, SETTLED))
                .runWithin(Duration.ofSeconds(10))
                .retrigger(Retrigger.MANY).build();
        clean(check(onRun));

        Flow forever = Flow.on("race", SAVING, PRESSED)
                .then(Step.waiting(Wait.ALL, "both", PRESSED, SETTLED).forever())
                .retrigger(Retrigger.MANY).build();
        clean(check(forever));

        Flow zero = Flow.on("race", SAVING, PRESSED)
                .then(Step.waiting(Wait.NONE, "quiet", PRESSED, SETTLED).within(Duration.ZERO))
                .runWithin(Duration.ofMillis(-1))
                .retrigger(Retrigger.MANY).build();
        Model.Outcome out = check(zero);
        error(out, "step 'quiet' is bounded by PT0S");
        error(out, "bounds its run by PT-0.001S");
    }

    // --- onCancel --------------------------------------------------------------------------------------------------

    @Test
    void onCancelTakesACancelledAndIsOneStep() {
        clean(check(save().onCancel(Step.at("view", "reset", Flow.CANCELLED)).build()));
        Model.Outcome out = check(save().onCancel(Step.waiting(Wait.ANY, "linger", PRESSED).forever()).build());
        error(out, "onCancel step takes Pressed");
        error(out, "onCancel step is a wait");
        assertTrue(out.errors().size() == 2, out.errors().toString());
    }
}

# Flows: what happens, in order, written in one place

*The design record. F0–F4 are built (§7.1–§7.5), and flows-first P1, P2 and P3 (§7.6, §7.7, §7.9); F5 is built for the views' requests (§7.8), and F6 for the editor's decisions (§7.10).*

Status: **Proposed 2026-12-18; FQ1–FQ8 ruled the same day (§8); F0 and F1 built the same day (§7.1, §7.2); F2 built 2026-12-19 (§7.3); F3 and F4 built 2026-12-20 (§7.4, §7.5); waits and keyed runs built the same day for flows-first P1 (§7.6), and a run as a cause for P2 (§7.7); F5, the editor's views' requests, built the same day (§7.8); `during`/`until` for P3 the same day (§7.9); F6, a ledger's state as an owner place and the editor's chains and own trips as flows, the same day (§7.10).**

**The ask** (the author, 2026-12-18): a module outside `vexelray-gui`, used extensively by it but decoupled from it,
for defining flows. *"To design a vexelray app, you define all the internal components, you have to be aware of the
mailboxes and which widget is on which thread, etc. You need to know the internals of the system very well to do
practically anything."* Instead: the developer defines the components it cares about and sets up user-interaction
flows (*press button, then validate, then play an animation, then fork off some process*). Each callback with
mutations runs on the appropriate thread; syncing state between components, timeline integration and custom
animations are made easy. The runtime is the place for it.

**The short answer.** Yes, and most of the engine exists. atchung's `Chain` (vexelray-framework
`docs/plans/chains.md`, ruled 2026-10-28 and 2026-11-02) is already a flow: declared steps, typed branching
(`.then`/`.or`), bounded waits (ALL, ANY, NONE), sub-flows as branches, run ids. What it lacks is everything around it
that this ask names: a chain's links live only on ledgers on the logic side, the author still writes every topic,
sender and mailbox that joins them, and a GUI step or a timeline step cannot be a link at all. A flow is a chain
whose links can live **anywhere a part can run**, placed by **what each step touches** rather than by thread, with the
plumbing between them **generated**. Bindings ([bindings.md](bindings.md)) already did this for state; flows do it for
edges, without breaking the rule that an edge is a decision made on purpose: a flow *is* that decision, written down.

---

## 1. What an author writes today, and what they would write

Today, *press Save → check the document → shake the button if it is invalid, otherwise fade it → write the file off
the GUI thread → mark the document saved → flash a toast* is, in the shape the editor demo uses:

- a `@Subscribe` on `Button.Pressed` in the view, routing by address equality among every button in the window;
- a request record and its topic, a `Sender` for it in the view's constructor, a `@Subscribe` for it on the owner;
- the owner's check, and a reply record and topic for each outcome, each heard back in the view;
- a `Tween`, its address, a mailbox on `Tween.VALUE`, and a test of `settled` to know the fade finished;
- a job class, its request and reply records and topics, a sender and a reply mailbox;
- the owner's mutation, another reply, another view mailbox for the toast.

Six to eight records, as many topics, four or five mailboxes across three classes, and the order of events exists
only in the reader's head. The editor's view takes 31 senders and has about 50 mailboxes for this reason.

Proposed (every name a draft, FQ7):

```java
@Flows                                                   // a part of its own kind, listed in a starter like any other
final class Saving {

    static Flow<SaveFailed> save(FlowOf<Button.Pressed> on) {
        return on.press(Ids.SAVE)                              // trigger: an edge, filtered by address (generated)
            .check(Doc.class, Docs::validate)                  // runs where Doc is owned; returns Valid | Invalid
            .or(Invalid.class, ui -> ui.shake(Ids.SAVE))       // runs on the GUI thread; the flow ends there
            .play(Motions.fade(Ids.SAVE, 0.4f, millis(160)))   // runs on the timeline; goes on when it settles
            .work(WriteFile::run)                              // runs on the job lane; Written | WriteFailed
            .then(Written.class, Doc.class, Docs::markSaved)   // the mutation, where Doc is owned
            .tell(ui -> ui.toast("Saved"))                     // GUI thread; nothing waits for it
            .or(WriteFailed.class, SaveFailed::new)            // the flow's outcome
            .within(seconds(10))                               // a bound on the whole run
            .one(Retrigger.IGNORE);                            // a second press while running is dropped (§4)
    }
}
```

The author never says which thread anything runs on, never declares a topic, a sender or a mailbox, and never routes
by address. Each of those is derived from a step's **place** (§2) and written by the processor (§5).

---

## 2. Places, not threads

A step names what it touches. Its place follows from that, by rules the runtime already has:

| A step that | Is declared with | Runs | Because |
|---|---|---|---|
| Reads or mutates a state `S` | `S.class` and a static `(S, In) -> Out` or a ledger step | where `S` is owned: its `Owned<S>` part or its `Ledger` | One owner per state (bindings §4.1, chains rule 3). The step is sent to the state, not the state to the step |
| Does slow work | a `@Job`'s `run` (`work`) | the job lane, or its named pool | As any job |
| Touches the presentation | a step on the profile's view handle (`tell`, `.or(…, ui -> …)`) | wherever the profile drains views: the GUI thread in a window | T3.8, T7.1: only a view touches widgets |
| Varies with time | a motion (`play`) | the profile's timeline | Bindings §5: time belongs to kronometer |
| Only decides | a pure static `(In) -> Out` | the flow's own run (§3) | It touches nothing |

This is the whole of *"each callback with mutations runs on the appropriate thread"*: a mutation is always a step
on the state it mutates, so it can only run on that state's owner. Moving `Doc` to a daemon, or to another runtime
behind a link, moves every step on `Doc` with it and changes no flow.

**Steps are declared functions, never closures** (chains rule 1, unchanged). `ui -> ui.shake(Ids.SAVE)` is a
non-capturing lambda, so a constant; one that captured a field is refused by `BodyCheck`, as a ledger step's is. A
step's input is the previous step's output, a deeply immutable record, so nothing a step can see is shared.

**State sync is not a flow's job.** A flow mutates through owners; everything derived from what it mutated reaches
every reader by bindings (`Live`, `@Derive`, `@Changed`). A flow that wants to *read* a state it does not mutate takes
it as a `Live<S>` snapshot input of a `check` or a pure step, which is consistent within that step and no further
(bindings BQ3).

---

## 3. Where a run lives

A flow's run (which link it is at, the values it carries, its bounds) needs a home on one thread. Proposed: **every
run of a flow lives on one coordinator**, a generated part on the logic lane by default, or a daemon with
`@Flows(daemon = true)` for a flow whose steps are all off the GUI. Each step is a message from the coordinator to
the step's place and a reply back, both on generated `@Local` edge topics, carrying the run id in the envelope.

This keeps chains rule 2: **the GUI never waits on a flow.** A GUI step is *told* (`tell`), runs in one widget tick,
and replies at once. `play` is not a GUI wait either: the timeline runs the motion and the coordinator hears that it
settled. Nothing on the main thread blocks, and a frame never shows a half-applied step, because each step's
visible effects land in one tick (tree-thread.md rule 3).

The coordinator is atchung's chain engine, extended (FQ2). Its waits keep their meaning: `.any(...)`, `.all(...)`,
`.none(...).within(...)` and a flow used as a branch of another.

---

## 4. Concurrency of runs

The bug every UI flow framework has, and kronometer's `Animator` already names: what does a second trigger do to a
run in flight? A flow says, and it has no default (FQ4):

| `Retrigger` | Means | For |
|---|---|---|
| `IGNORE` | Drop the new trigger while a run is open | Save, submit |
| `RESTART` | Cancel the open run, start the new one | Search as you type |
| `QUEUE` | Start the new run when the open one ends (bounded) | A sequence of commands |
| `MANY` | Runs are independent: the policy compares none | Presses that each stand alone (a zoom button) |

Per-row actions in a list are a **keyed** `IGNORE`, `RESTART` or `QUEUE`: the policy applied to the runs of each
row's address apart (`keyedByAddress()`). *Corrected 2026-12-20 by flows-first P1 (§7.6):* this table said `MANY`
was "keyed by the trigger's key", for per-row actions; but a key only matters to a policy that compares runs, and
`MANY` compares none, so a keyed `MANY` is refused.

A cancelled run's motion stops where it is, never snapped, and a restarted run's own begins from there (§7.12). A
cancelled `work` step's reply is dropped by run id. Steps already committed stay committed, and a flow may add one `.onCancel(...)` link (FQ5).

---

## 5. What the processor builds and checks

On the wiring model (clean-slate §2.10), so every front end gets it, Pontif's included:

- **Flow** node: its trigger, its links in order, its coordinator, its retrigger policy.
- **Step** edges: from the coordinator to each place and back, each a synthesized topic.

Checks, each a compile error at the step it is about:

| Check | Fails on |
|---|---|
| A place exists | A step on `S` with no owner of `S` in the runtime |
| Outcomes covered | A step whose outcome type has no `.then`/`.or`, unless it ends the flow (today's chain check) |
| Steps are functions | A capturing step, or one known to be unsafe (`BodyCheck`, unchanged) |
| The wiring can reach it | A step, or a type a flow names, not visible from the package the wiring is written in, said where it is declared with the fix (built 2026-12-21, below) |
| The GUI is told | A view step that returns anything other than done, or is followed by a wait on the view |
| Bounded | A `none` without a bound; a flow whose waits have no bound and no `within` |
| Portable when it crosses | A step whose place is behind a link, with a payload that is not an intrabuf record |

Generated, per flow: the trigger's mailbox with its address filter; a request and reply topic per step (named after
the flow and the step, so the inspector and traces read in the author's words); the senders; and the coordinator's
links. The editor's 31 senders become zero written by hand.

**The wiring can reach it** (built 2026-12-21, from vexelray-framework's P5). The generated wiring is in the entry's
package, so a `@Flows` class elsewhere needs public steps and public records. Only javac said so, in the generated
file. Now the processor does: *"Flow 'lib.Steps.save' uses Steps.ask, and it is package-private: the generated wiring
names it from package app. Make Steps.ask public"*. Each thing out of reach is said once, all in one compile. A step
the wiring hands over as a method reference (`decide`, `step`, a record's constructor) is held to its whole
signature, because the JVM links the reference by it: a public step taking a package-private interface compiled, and
then failed when the wiring ran, with an `IllegalAccessError`. A library's flows are not held to this, since a library
has no wiring. `FlowReachTest` holds it.

---

## 6. Decoupled from the GUI

`vexelray-runtime-architecture` refuses any GUI, engine or framework name in the runtime, and flows keep that.
The runtime knows four place kinds: **owner**, **job**, **pure**, and **profile places**. A profile contributes its
places through the SPI ([profiles.md](../guide/profiles.md)):

| Profile | Places it adds | Step vocabulary it ships, in its own module |
|---|---|---|
| Headless | none | none |
| GUI (vexelray-framework) | `view` (the GUI thread's widget tick), `timeline` (kronometer) | `press(id)`, `submit(id)` triggers; `tell(ui -> …)`; `play(Motion)`; `Motions.fade/slide/pulse` built on `Tween` and `Animator` |

So `vexelray-gui` and the framework depend on the flow module, and the flow module depends on neither. A headless
runtime uses flows over owners, jobs and daemons with nothing GUI on its path.

**Custom animations** are a `Motion`: a value the timeline plays (a curve per property, or a procedural shred), whose
settling is the step's reply. `play` is the only way a flow touches the timeline, which is what bindings B3
(`Timed<T>`) is the other half of: B3 brings a state *onto* the timeline, `play` brings a flow *through* it. F4 needs
B3 first.

---

## 7. Milestones

| | What | Needs | Done when |
|---|---|---|---|
| **F0** | The coordinator over owner, job and pure steps, with a hand-written wiring; retrigger policies | atchung's chain engine | A headless test drives a run through a mutation, a job and a bound, on `HandClock`, no sleeps |
| **F1** | Flow nodes and checks on the wiring model | F0 | The §5 checks fail at the model with names |
| **F2** | The processor reads `@Flows` and generates topics, senders, mailboxes, coordinator | F1 | The greeter gains a flow, on the JVM and natively, empty reachability config |
| **F3** | The SPI's profile places; the GUI profile's `view` place and address triggers | F2 | The calculator's routing by address is gone, for its fixed addresses (§7.4) |
| **F4** | The `timeline` place, `play`, `Motion` | F3, bindings B3 | A flow waits on a fade under `Kron.virtual()`, no sleeps (built, §7.5) |
| **F5** | The editor demo ported, one area at a time | F4 | Senders, mailboxes and records counted before and after (built for the views' requests, §7.8) |
| **F6** | A ledger's state as an owner place: the editor's decisions, its close and quit chains included, as flows | F5 | `Editor`'s steps and chains counted before and after, as F5's were |

### 7.1 What F0 found (2026-12-18)

F0 is `vexelray-runtime-flow`: `Flow`, its builder and `FlowTest`, with `Retrigger` in `-api` (FQ8). It depends on
the JDK, `-api` and atchung only, and the architecture guards hold it to that (`GuardsTest.theFlowNamesNoHost`).
Eleven tests on a `HandClock`, with a job lane the test runs by hand, so nothing sleeps.

- **Everything is a chain, as FQ2 ruled.** A run is two chains on a ledger of the flow's own, the coordinator. The
  *outer* one starts the run, waits for the first of the *inner* one (the author's steps, as a child run) or a
  cancel, then ends it: it counts the run closed, starts a queued trigger and publishes `Ended`. The whole-run bound
  is the outer wait's `within`, and `onCancel` is a link after it. No engine was written beside the chain's.
- **A job needs no new plumbing in atchung.** A `work` step holds its run and sends the request with the run's id; the
  job lane answers on a topic the coordinator hears, and its step resumes the run. A hold is bounded as every hold
  is, so a slow job's link times out as an outcome, and a late reply is refused by the hold already being done.
- **A restart's cancel is sent from outside any run**, by the ledger step that hears the trigger, so every open run's
  wait hears it. The run started in the same delivery opens its wait two rounds later, and a wait hears only what
  arrives after it is entered, so the cancel never reaches it (`restartingTwiceInARowLeavesOnlyTheLast`).
- **atchung had a gap, now fixed there** (the author, 2026-12-18): a child run that ended at a step giving no outcome
  never reached the wait that started it, so an ANY over nothing but chains, which no default bounds, waited forever,
  and a flow could not count such a run closed. Such a run now arrives with `sibarum.atchung.Stopped(chain, at)`; an
  ANY goes on with it, an ALL counts it as `Missing` (`ChainTreeTest`, three tests). A flow's run that stops ends with
  `Ended(Stopped)`.
- **Two names to settle with FQ7.** The plan's `.within(...)` at the end of a flow bounds the last link in a chain, as
  it did before flows, so the whole-run bound is `runWithin(...)`; and `.one(Retrigger.IGNORE)` is
  `retrigger(Retrigger.IGNORE)`, with `queue(n)` for a bounded `QUEUE`.
- **Left for later.** `MANY` runs are independent but not keyed by their trigger; the builder offers no waits of its
  own yet (`any`, `all`, `none`), though the chain under it has them; and a job that throws goes to the bus's fault
  policy as any job's does, not to the run as an outcome.

### 7.2 What F1 found (2026-12-18)

F1 is the flow on the wiring model: `Flow` (its links, steps and places as data), `Environment.places()` for a
profile's places, and `Flows`, the checks, run by `Model.check()` after the network's. Fifteen tests in
`FlowModelTest`, each a refusal on a hand-built model naming the flow and the step, plus the plan's §1 save flow,
which passes.

- **What is checked.** A flow states its retrigger (FQ4), and a `QUEUE` holds one or more. Its trigger is an edge with
  one Topic. Flows have distinct names, and so do the steps of one flow, since `Flow.topic(step)` names a step's
  topics after both. A step on a state has an owner of it here, and not one behind a link (FQ6). A work step names a
  `@Job` that runs on what it is handed. A profile step names a place the profile has, gives nothing if that place is
  told, and is not in a daemon's flow (FQ3). Every wait is bounded: a `NONE` by its own bound, any other by its own,
  by the run's, or by `forever()`. The outcome check is the chain's: what a link gives is taken by the next link, or
  ends the run with an outcome the flow declares. An alternative nothing gives, or one an earlier alternative already
  takes, never runs.
- **Outcomes are matched by name.** The model has no subtyping, so a front end lists in a step's `gives` every type it
  may give, each of a sealed type's permitted subtypes included, or `Object` where it cannot say; `Object` turns the
  check off for that link. atchung's failures (`TimedOut`, `Missing`, `Broken`, `Stopped`) may always arrive and may
  always end a run, so a flow is never made to take them.
- **A job a flow runs has its reply heard**, by the flow's coordinator, so the network's "a reply nobody hears" no
  longer fires for it. Its request and reply still need Topics of their own (T4.1). Whether F2 generates those topics
  `@Local`, as §5 says, or the job keeps its own, is F2's call.
- **"A place exists" counts `Owned<S>` only.** F0's mutate step runs on a `Ledger<S>`, which the model does not see.
  F2's processor must report a ledger's state as owned by the part that holds the ledger, or the model must learn
  ledgers. Until then, a flow over a ledger checks only in a library model.
- **Steps are functions is not here.** It reads a step's body, so it is the processor's `BodyCheck` (F2), as for a
  ledger's steps; the model reads no body.
- **The SPI does not yet contribute places.** `Environment.places()` is set by hand; `Profile.environment()` gives
  none until F3.

### 7.3 What F2 found (2026-12-19)

F2 is the processor reading `@Flows` and the wiring building what it read. `-api` gains `@Flows` and `Flow`, a builder
whose methods do nothing (FQ1: the method is a declaration). The processor's `FlowReader` reads each static method that
returns `Flow` from its source tree, and `-model`'s `FlowWriter` writes it into the wiring. The greeter has a flow,
`Echo`: a line a client writes is shouted by the `Shouter` job and counted into `Echoes`, which the `Counter` owns.
It runs on the JVM, replay included, and natively with no reachability config. `FlowsTest` (processor, six tests)
covers the written wiring and the reader's refusals. The coordinator's `ask` place is tested in `FlowTest`.

- **Steps are read, never run.** A step is a static method named `Type::method`: `decide(Type::m)` is `In -> Out`,
  `mutate(S.class, Type::m)` is `(S, In) -> S` and gives `S`, `check(S.class, Type::m)` reads `S` and gives what it
  returns, and `work(J.class)` runs the job. The reader takes one `return` of a chain from `Flow.on(X.class)`, resolving
  names as javac would before attribution: the class and what it nests, single imports, the package, on-demand imports,
  `java.lang`. A lambda, an overload, a non-static method, a local variable or a computed `Duration` is refused at the
  flow, naming what was met. A sealed outcome gives each permitted subtype, so the outcome check sees them.
- **A step that runs away from the coordinator has a topic of its own**, `Flow.asked(flow, step)`, a static field of
  the wiring, and its answer goes back on `Flow.answered(flow)`. The job's own request and reply topics are untouched:
  the job's mailbox for the flow calls `run` directly, so neither the printer nor the counter hears a reply meant for
  the flow (the greeter test asserts it). A step on an owner runs in the owner's mailbox through its `Owned` handle, on
  its lane. On a component, `Inboxes.step` marks that topic as the wiring's, as a bound state's topic is, so a component
  that declares `@Hears` is not held to it.
- **The coordinator is its `@Flows` class's inbox on the logic lane** (`Inboxes.coordinator`, which declares nothing
  it hears). It is built at the end of the phase that builds the last of its places. A flow whose place some modes
  leave out is refused for now, since a run there would wait on a step nobody answers. So are profile and wait steps
  (F3, F4).
- **Replay found that chains were not replayable.** A replay compares each send by `hashCode`, and atchung's
  `Step.Transaction`, `Chain.Run` and `Waits.Enter` hashed object identities and the bus's run number. atchung now hashes
  them by the step's name, the arguments, the chain's name and the link, and `Asked` and `Answered` leave the run out.
  The coordinator finds the run an answer belongs to by the run the delivery carried (atchung's new `Out.delivered()`),
  which the replay maps, rather than by the number in the payload, which it cannot map.
- **Not here.** "Steps are functions" (`BodyCheck` over a step's body) is not run on flow steps yet, and a
  ledger's state still does not count as owned (F2 takes `Owned<S>` owners only, as ruled when it started). The
  processor refuses a `@Flows` class when `vexelray-runtime-flow` is not on the compile path, but no test covers
  that, because the processor's tests have it on theirs.

### 7.4 What F3 found (2026-12-20)

F3 gives a profile its places and its addresses through the SPI. The GUI profile supplies both, and the calculator's
explorer tools are flows. The author ruled four choices when F3 started, and a fifth during it:

- The done-when covers fixed addresses only. The explorer's five tool buttons are flows. Each tape line's explore
  button gets its address at run time, so it stays routed by hand (`Ui.pressed`), as do the chips, whose `Toggled` is
  a state, which a flow cannot be triggered by.
- A view step runs on a view-side object: `tell(PlotExplorer.class, ExplorerTools::zoomIn)`, a static
  `(T, In) -> void`.
- The coordinator stays on the logic lane (FQ3), so a press makes a round trip, about two frames.
- Names are fully qualified, so they never collide. A flow is named by its class's canonical name and its method
  (`dev.vexelray.demo.calculator.ExplorerTools.zoomingIn`), which changes F2's `Echo.echo`. An address trigger names
  the full address, `"<tree>.<widget>"` (`"plot.zoomIn"`), compared by `equals`, so two windows' buttons of one name
  never meet.

What was built:

- **The vocabulary is the runtime's, not the GUI's.** §6 had the GUI ship `press(id)` and `tell(ui -> ...)` in a
  module of its own. Instead `-api` has `Flow.on(Trigger.class, address)` and `Flow.tell(T.class, Type::m)`. A profile
  says only which payloads carry an address and by which accessor (`Profile.addressed()`; the GUI's is
  `Addressed::address`), and it gets a `view` place whenever it drives views (`Environment.VIEW`). The runtime still
  names nothing of the GUI, and the processor reads one vocabulary whatever the profile.
- **A told step ends its run.** `-flow`'s `tell` place publishes the step's `Asked` and gives no outcome, so the run
  stops there (`Ended(Stopped)`), and nothing waits on the GUI (§3). The wiring hands the step to the view through the
  profile's own drainer, `Views.mailbox`, so it runs in the widget tick like any view's mail. It runs on the view
  itself or on a value one takes that the wiring builds. A host's root (the GUI's `Gui`) is not one, because the
  wiring holds no field of it.
- **An address filters before the retrigger policy.** `-flow`'s `where(...)` drops a trigger for another address
  before it is admitted, so a press of another button is never a second trigger to `IGNORE` or `QUEUE`. The constant
  may be a string literal or a `static final String`, which the processor reads as javac folded it.
- **Tested** by `FlowTest` (a told step; a filtered trigger), `ViewFlowsTest` (processor, six tests, on the kiosk
  test profile, which gained an addressed `Tap`), the GUI profile's table test (the accessor exists), and the
  calculator run by `ottermate`. At a fixed pixel the pointer's reading went x = -5.2, -4.2, -3.3 over two presses of
  zoom-in, back to -5.2 on reset, and to -6.6 on zoom-out.
- **Not here.** A trigger by a predicate on run-time addresses (the explore buttons), state triggers (the chips),
  and the `timeline` place (F4).

### 7.5 What F4 found (2026-12-20)

F4 is the `timeline` place and `play`. Bindings B3 (`Timed<T>`, bindings plan §7.5) was built first, as the plan
asked. The author ruled four choices when F4 started:

- **A motion is kronometer's.** `sibarum.kronometer.anim.Motion` already was what §2 wanted. `play()` runs in a shred
  on the timeline and returns when it has settled, and motions compose (`sequence`, `parallel`, `stagger`, `delay`), so
  `Tween` and `Animator` motions work as they are. There is no `Motions` vocabulary of the runtime's own.
- **`play(T.class, Type::m)`, as `tell`.** A static `(T, In) -> Motion`, on a view or a value one takes. It is built
  and played on the timeline, which the GUI ticks on its main thread, so a motion may touch the view it was built
  from. The run waits for it to settle, and the next link takes the step's input unchanged: a motion takes time and
  gives nothing.
- **Kronometer hears every ask.** `KronBridge.hear(topic, handler, capacity, backpressure)` is new in
  kronometer-atchung. Each event goes to the handler at the drain, in order, and none is coalesced: a cell keeps only
  the newest value, and a request must each be answered.
- **Proved in tests and in the calculator**, below.

What was built:

- **A played step is an asked step.** The coordinator asks it (`Flow.ask`) as it would an owner. `-flow` gained nothing
  and still names no kronometer (FQ8). The answerer is `-kron`'s `Plays.play`. It hears the ask on the timeline, builds
  the motion there, plays it in a shred of its own, and answers with the ask's request once `play()` returns. A
  motion that throws never settles, so its run ends at its bound.
- **The place comes with the timeline.** The SPI gives a profile the `timeline` place whenever it hands out a
  `KronBridge` root (B3), next to the `view` place a profile that drives views has. The model checks a played step as a
  told one: it must be on a view or a value one takes. The processor requires the method to give a `Motion`.
- **The calculator's Reset glides.** `ExplorerTools.resetting` plays `reset`, a 240 ms `Tween`, eased out, from the
  view on show to the plot's home. Each frame draws without sampling (`PlotExplorer.glide`), and the landing samples
  (`land`). It is `IGNORE`: a press while it glides is the same request.
- **Tested** by `PlaysTest` (`-kron`, the done-when: a real coordinator on a tick, a 40 ms `Tween` under
  `Kron.virtual()`, no sleeps; the run is held at 45 ms and ended at 60 ms, with the fade at 0.25, 0.5, 0.75, 1.0; two
  `MANY` runs fade side by side, each in its own shred), `KronBridge`'s own test of `hear`, `PlayFlowsTest`
  (processor, on the kiosk profile) and the calculator run by `ottermate`. There, two presses of zoom-in moved the
  pointer's reading at a fixed pixel to x = -3.3, and Reset brought it back to -5.2, a landing reached only at the
  motion's end. Each `ottermate` command took about 0.6 s, longer than the glide, so no frame of it in between was
  read live; `PlaysTest` is what pins those down.
- **Not here.** Waits in the builder (`any`, `all`, `none`), and a motion keyed so that a second one on the same
  target stops the first (`Animator.play(key, motion)` does that; a step names no key yet).

### 7.6 What flows-first P1 found (2026-12-20)

vexelray-framework's `docs/plans/flows-first.md` makes flows the way an application does interaction (FFQ1), so a
common interaction a flow cannot hold is a gap, not a nicety. Its P1 is the two F0 left: **waits in the builder** and
**runs keyed by their trigger**. Done when a dialog's confirm-or-cancel and a per-row action are flows, tested
headless on a `HandClock`.

- **A wait is a link of its own**: `.any(...)`, `.all(x, y, Both::new)`, `.none(...)` with `.within(...)` or
  `.before(Message.class)`, and `.forever()`, in `-api`, `-flow` and the model. What a wait waits for is
  `Flow.heard(Message.class)`, at an address (`Flow.heard(Pressed.class, "dialog.ok")`) or a family of them, and it
  may arrive as a record (`Flow.heard(Pressed.class, "dialog.ok", Confirmed::new)`). A confirm and a cancel are both
  presses, and a chain picks its next step by type, so without `as` the link after the wait could not tell them apart
  and the flow would route by address in a step again.
- **atchung gained a filtered branch, additively**: `Branch.of(topic, (entered, m) -> ...)`, whose filter is given
  what the wait was entered with, `Branch.of(topic, takes, as)`, and `none(Branch...)`. A message the filter refuses
  is not the branch's: the wait goes on, and a NONE is not broken. Filtered branches on one topic are not held to
  "a wait's branches are distinct", since their filters tell them apart. Nothing existing changed meaning;
  `ChainTreeTest` gained five tests, and tactroller's suite passes against it.
- **A key is the trigger's address, never the application's** (chains ruling 9: a key written into an
  application's messages is invented per application and wrong with no error). `Flow.on(Pressed.class,
  "tape.explore.*")` starts on every address under `tape.explore.`, which closes F3's leftover of buttons named at run
  time, for a view that names them under a stem. `.keyedByAddress()` then applies the retrigger policy to each
  address apart: `IGNORE` drops a second press of one row while its run is open, `RESTART` cuts only that row's run,
  `queue(n)` holds `n` per row. In `-flow` it is `keyed(Function)`; the book counts open runs and queues per key.
- **`MANY` is not keyed.** §4's table said "MANY: runs are independent, keyed by the trigger's key". A key only
  matters to a policy that compares runs, and `MANY` compares none, so keying it is refused (in `-flow` and the
  model). What the table wanted, one run per row with the policy per row, is a keyed `IGNORE`, `RESTART` or `QUEUE`.
- **A restart's cancel reaches only its key's run** through the same filtered branch: the outer run's wait is entered
  with the trigger, so its cancel branch takes a `Cancel(key)` only when the key matches. No run-id bookkeeping, and
  `Cancel`'s key is a string for an unkeyed flow so a replay's hashes match.
- **A wait with no bound of its own is held to the run's.** F1's model check already accepted "bounded by the run's",
  but `-flow` left such a wait (and a held work step) to the tick's default, which fails under the `FAIL` policy.
  `-flow` now makes `runWithin` the run's chain's default (`boundedBy`), so the check's promise holds. A work step with
  no `within` in a flow with `runWithin` is now bounded by the run rather than by the tick: a change, and the one the
  check had promised.
- **A NONE closed by a message still needs a bound**: atchung caps it as any wait, so `before(...)` with neither
  `within` nor a run bound is refused, as the model already did for a bare `NONE`.
- **Tested** by `FlowTest` (seven new: the dialog, its bound, a wait held to the run's bound, keyed `IGNORE`,
  `RESTART` and `QUEUE`, and keyed `MANY` refused), `WaitFlowsTest` (processor, eight, on the kiosk profile: the
  written `any`, `all` and `none ... before`, a keyed family, and four refusals), and `ChainTreeTest` in atchung.
- **Not here.** A flow used as a branch of another's wait (atchung's chains can be; the builder takes message
  branches only); the calculator's explore buttons, which would need naming under a stem to be a family; P2's run as
  a cause; P3's `during`/`until`.

### 7.7 What flows-first P2 found (2026-12-20)

vexelray-framework's `docs/plans/flows-first.md` P2: **a run is a cause**, and the cause reaches through bindings, so
the Inspector can gather one run's rows into one interaction (P4). Done when every row a step causes carries its run,
asserted on a recorded run of the greeter. `RunCausesTest` records the greeter with the probe writing its correlation
CSV and reads it back.

- **The mechanism is atchung's, opt-in**: `Chain.Builder.runsAreCauses()`. Each run is a cause of a new kind, `r`,
  one source per chain, and the ledger enters it around each of the run's steps and their commit. A flow's outer chain
  turns it on. The inner chain is a child run, so it shares the outer run's cause. Steps, jobs, commits and what
  those commits reach all carry it. Before this, a step worked in whatever delivered it: the click for the first
  link, the job's reply for the next, a press for the link after a wait. One run was three causes, and a click that
  started two flows was one cause for both.
- **The links are rows**: `begins <run id> <cause>` in the trigger's cause, and `heard <run id> <cause>` in each
  outside message a wait takes. So the Inspector can still answer "which click started this?". A queued trigger
  keeps the cause it was heard in, and its run begins under that cause, not under the run whose end started it.
- **Two more facts are rows since 2026-12-22**, found missing when the Inspector was built on these (P4): a decision
  sends nothing, so its row names it (`decide#1.ask`), and a run says what it ended with, by type, just before it
  sends it (`flow <flow>`, `ended <type> <run id>`; a cut run's is `Flow.Cancelled.RESTARTED` or `BOUND`, in the cause
  of what cut it).
- **Bindings lost the cause**, as §3 of the flows-first plan suspected. A flush runs at the end of a batch, outside
  every delivery, so a derived or owned value was published in the flush's cause, usually none. Now each value
  remembers the cause of the write that changed it. A delivery, an owner's `set`, or for a derivation the input
  written last: it is published, and its `@Changed` hooks run, in that cause. A value two causes changed in one batch
  goes under the later one, because a row carries one number.
- **A daemon began a new cause for every send**, even one it made while handling a message. A run's cause would
  stop at the first daemon. atchung gained `Sender.daemon`, which begins a cause only when the thread is in none,
  and `Daemons.sender` uses it. A daemon's own reads still begin causes of their own, as input does.
- **A played step's motion ran in no cause**: a kronometer shred is a virtual thread of its own, and it starts in
  none. `Plays` now enters the ask's cause (the run's) around the motion and its answer.
- **Two existing atchung probe bugs**, found reading the recording, both fixed. They change only rows:
  - An ordered pump wrote its `deliver` row before entering the message's cause, so the row named the previous
    message's cause.
  - A tick counted a send nobody hears outside the cause it was sent in.
- **Tested**:
  - atchung: `RunCauseTest` (five: a run's steps on two ledgers, a commit's listener and a part's delivery all in
    the run; one source per chain; the step after a wait; a child run; and no change without the switch), and
    `OutsideSenderTest`'s daemon case.
  - Runtime: `FlowTest` (two: a run's job and commits; queued runs), `BindingsTest` (two: an owned value; a
    derivation and a hook), `PlaysTest` (each motion in its run), and `RunCausesTest` on the greeter.
  - tactroller's suite, and this framework's tests.
- **Not here.**
  - A value derived at start, before anything changed it, is published in no cause, because nothing begins one
    for the runtime's boot.
  - The GUI's own path (a `tell` to a view, a widget write, the draw's causes) is carried by the same mailboxes, but
    no recorded GUI run checks it yet. P4 will need one.

### 7.8 What F5 found (2026-12-20)

F5 was ruled to port the text editor's **views' requests to its jobs**, one area at a time (the author, 2026-12-20).
Its decisions (open, save, close, quit, run) are steps and chains on one `Ledger<Editor.State>`, and a flow's
`mutate` and `check` run only where an `Owned<S>` lives. Making a ledger's state an owner place is a milestone of its
own, F6. The flows-first plan orders the editor's port after its P5 (its P6). The author ruled to port the views'
requests now, keyed by address as P1 built it, and to leave `-flow` alone.

- **17 of the editor's 27 jobs were a view's own round trip.** One view sends the request, and only that view hears
  the reply. Each is now a flow in `-gui`'s `Requests`: the request, `work` on the job, then `tell` to the view. Those
  are the document's colours, format, problems and navigation; listing, picture, project check, git status, index,
  symbols, runs and hand-off; two scratch requests; Welcome's two tool requests; and the Run dialog's check. Not
  ported: the editor's own seven jobs (F6), and `MakeScratch`, `MoveScratch` and `WriteFile`, whose replies the
  editor hears as well as the view.
- **A job a flow takes hears no topic of its own.** The generator wired a job to its request topic whether or not a
  flow also worked it. A flow that starts on the job's own request would then have the job run each request twice,
  once answering on a reply topic nobody hears. Now, when a flow's trigger is a job's request and the flow works that
  job, the job is worked only through the flow (`Generator.flowTakes`). A flow whose trigger is something else, such
  as the greeter's, leaves the job wired as before.
- **A job still declares its reply's channel** (T4.1). `-core` compiles without seeing the flows, so the 17 reply
  topics stay declared and now have no listener.
- **Keyed by address, the buffers needed a stem.** A document's field was named `buffer-<n>`, so its address was no
  family. It is `buffer.<n>` now, and `Mark` and `Format` implement `Addressed` by their field. Their flows start on
  `"main.buffer.*"` and are keyed by the address: a newer request about one document cuts only that document's run.
- **The policy follows what the view waits for.** `RESTART` is for colours, format, navigation, git status and
  symbols, where only the newest answer is wanted and nothing waits on an older one. `MANY` is for the rest:
  - Some views pace themselves. A check, a picture, the project check and the index are each asked again only when
    the last is answered. A cut run is never told, so `RESTART` there would leave the view waiting for good.
  - Others want every answer: each folder's listing, each hand-off.
- **Every work step says `forever()`.** An asked step with no bound is held to the run's, else the tick's 5 s. A
  project's index or a git status can take longer, and the view would then wait for an answer the flow dropped.
  Before, a reply came whenever the job finished. Saying so is a visible choice.
- **The views' staleness checks stay.** A document's `version`, and the git and symbol `asked` numbers, still guard a
  real race. The coordinator tells the view an answer before the GUI thread drains it, and a newer request can go
  out in between. A told step whose run has since been cut still lands. `RESTART` only saves the stale job's work.
  Dropping a cut run's tell at the view's drain would retire those checks. That is a candidate for `-flow`, not
  built.
- **A test that heard a reply topic lost its tap.** Five `ViewTest`s heard `INDEXED_TOPIC` and the like, or published
  a fake reply there. They now hear the told step's topic, `Flow.asked(flow, step)`, named by string, or hand the
  fake answer to the view's own method. A named tap for "what a flow told" is a candidate for P4.
- **The bus graph misdescribes a taken job.** Written from the model, it still says the job hears its request and
  sends its reply, and it lists no flow. The Inspector (P4) reads it.
- **A told adapter per flow.** `tell` takes a static `(View, X)`, so each view's handler has a two-line adapter in
  `Requests` (17 of its 279 lines are those methods). Accepting an unbound reference to the view's own method,
  `View::marked`, would remove them. That is a candidate, not built.
- **The counts**, from the source and the generated `TextEditorAppWiring`, before and after:

  | | Before | After |
  |---|---|---|
  | `@Subscribe` in the source | 75 | 58 |
  | View mailboxes in the wiring | 71 | 71 (17 are now a flow's told step) |
  | Jobs answering on a topic of their own (`Jobs.reply`) | 25 | 8 |
  | `Sender`s handed out | 44 | 44 (every request is still sent) |
  | Records / topics declared | 129 / 93 | 129 / 93 (17 reply topics now unheard) |
  | Flows | 0 | 17 |

  The port moved routing more than it removed it. No sender, record or topic went. What changed is that each round
  trip reads in one place and its answer has one destination nothing else can hear.
- **Tested**:
  - `FlowsTest`: one new test, for a flow that starts on a job's request, plus an assertion that a flow starting
    elsewhere leaves the job's own wiring alone.
  - The runtime's full suite, run on HEAD with only this change. The working tree also held P2's unfinished work,
    which hangs the greeter.
  - The editor's 217 core and 87 GUI tests.
  - A live run under ottermate: the navigator lists a folder, and a Java file opened in `main.buffer.1` is coloured.
- **Not here.** F6, the editor's decisions; `MakeScratch`, `MoveScratch` and `WriteFile`; the candidates above; and
  the latency of the coordinator's two extra hops for each request, which was not measured.

---

### 7.9 What flows-first P3 found (2026-12-20)

vexelray-framework's `docs/plans/flows-first.md` P3, FFQ2: **a run hears a stream until an end**. Done when a drag the
application follows is one run, and its moves reach the view in the tick they arrive, measured under automation.
vexelray-framework's `DragWitnessTest` drags a slider one frame per move and reads the probe's CSV back.

```java
Flow.on(Slider.Changed.class, "main.level")
    .during(Flow.heardAtTrigger(Slider.Changed.class), Flow.tell(Shown.class, Drags::moved))
    .until(Flow.heardAtTrigger(Slider.Committed.class))
    .within(Duration.ofMinutes(1))
    .then(Slider.Committed.class, Flow.tell(Shown.class, Drags::dropped))
    .retrigger(Retrigger.IGNORE);
```

- **The mechanism is a new atchung link, `during(stream, ledger, each).until(ends...)`.** It is a wait whose first
  branch is the stream: each arrival on it posts `each` as a step of the run, and the wait stays open. The first end
  to arrive finishes it, and the run goes on with that end. It is bounded like every wait, the whole of it. The
  outcome it is entered with is the stream's first item when the stream takes it, so the press or move that started
  the run is told too. What `each` gives is dropped, and `each` may not hold the run, because the run is already
  waiting in the `during`. The ledger refuses a hold there by name.
- **A stream belongs to its run by where it comes from, not by a key the application writes** (chains ruling 9).
  atchung gained `Branch.ofRun`, a filter given what the root run started with: for a flow, its trigger. `-api`
  gained `Flow.heardAtTrigger(M.class)`, a message at the address the trigger carried, so two drags at once each hear
  only their own widget, and a family of rows needs no address written out. The model's `Address.ofTrigger` is
  written as `Branch.ofRun(TOPIC, (first, m) -> Objects.equals(m.address(), ((Trigger) first).address()))`.
- **A move that would start the flow while a run of its key follows that stream belongs to the run.** It is not a
  new trigger, so the retrigger policy never sees it. Without this, `IGNORE` counted every move as a dropped trigger,
  and `QUEUE` would have queued a drag's moves as drags.
- **The GUI publishes every continuous value as a state**, `Slider.CHANGED` among them, folded to the last per
  address per frame (T3.8), and nothing marks the start of a drag. So a flow **may start on a state, but only to
  follow it**: when its first link is a `during` over the trigger's own topic. The rule that a flow starts on an edge
  exists so that a single change of state is not taken for a thing that happened. A flow that only follows the stream
  never does that: every change, the first included, is an item, and nothing decides on one. Refusing it would refuse
  safe code. Any other flow on a state is still refused.
- **Measured, a coordinator on the logic lane told every move a frame late.** The slider publishes in pass *n*. The
  coordinator on `vexel-logic` takes the move and tells the view, which drains it in pass *n+1*. The witness first
  showed 12 of 13 moves one pass late, and the first one three passes late, including starting its run. So **a flow
  whose every place is a view is coordinated on the view's own queue.** Those places are told steps, waits, and a
  `during` whose step is told. The profile's drainer gives that queue as `coordinator(host)`. vexelray-gui's SPI
  gained `Seams.queue()` and `Seams.keepBoundsWith(alarm, overdue)`, so the run's bound is kept with the framework's
  timer. Measured again, all 13 moves are told in the pass that dispatched them, in one run's cause. Nothing of the
  application's runs on the GUI thread that did not before: a told step runs on the view anyway. A flow with a
  decision, a check, a mutation, work or a played step keeps its coordinator on the lane, since putting those on the
  view's thread is what T7.2 forbids. The calculator's four tell-only explorer flows are coordinated on the view now,
  so a press reaches the view a frame sooner.
- **A tick with no alarm refused the first bounded run there, by name**, as atchung's chains do. That is how the
  missing alarm was found: the witness failed at start, not at the first bound.
- **The model**: `Wait.DURING`, `Waiting.each`, and `Flow.steps()`. That last one is every step a flow runs, a
  `during`'s included, so every walk over a flow's steps finds the told step to place and name. The checks:
  - a `during` names an end;
  - its step is told on a view or a mutation, for the reasons each check's message gives;
  - its step takes what the stream arrives as;
  - a branch at the trigger's address needs a flow that starts on one.
- **Tested**:
  - atchung: `ChainTreeTest`, five cases. Items run and the end goes on, with no item after it. The entered outcome is
    the first item. The bound. A `during` with no `until`, and an `until` with no `during`. A stream filtered by its
    run's start.
  - `-flow`: `FlowTest`, three cases. A drag is one run with no move dropped. Two drags at once. The refusals.
  - The processor: `WaitFlowsTest`, five cases. The written `during` on the view's queue. A decision as its step. No
    `until`. The trigger's address with none. A state trigger only to follow it.
  - Under automation: vexelray-framework's `DragWitnessTest`.
  - tactroller's suite.
- **Not here.**
  - A `during`'s step on a mutation is allowed and tested in the model, but no witness runs one.
  - `SplitPane.RESIZED` and the other states are the same shape as the slider's, and none is a flow yet.
  - Starting a drag on its press rather than its first change needs an edge the GUI does not publish. The slider's
    first `Changed` is its press, since a press moves the thumb, so nothing here needed one.

---

### 7.10 What F6 found (2026-12-20)

F6 makes **a ledger's state an owner place**, so the text editor's decisions can be flows. The author ruled four
things:

- The wiring hands a component its ledger's builder.
- A flow runs a ledger's step as written, `Flow.step(S.class, X::m)`.
- The port covers the editor's chains, then its own round trips to its jobs, one area per commit.
- Holding a run for the person, and waiting on all of N, stay in the steps.

```java
Flow.on(Close.class)
    .then(Close.class, Flow.step(State.class, Editor::closeAsked))
    .then(Unsaved.class, Flow.step(State.class, Editor::ask))
    .then(Confirmed.class, Flow.step(State.class, Editor::saveThem))
    .or(Declined.class, Flow.step(State.class, Editor::discard))
    .or(Cancelled.class, Flow.step(State.class, Editor::stop))
    .then(Ready.class, Flow.step(State.class, Editor::finish))
    .or(Failed.class, Flow.step(State.class, Editor::stop))
    .or(TimedOut.class, Flow.step(State.class, Editor::late))
    .retrigger(Retrigger.MANY);
```

- **A component that takes a `Ledger.Builder<S>` owns the ledger of `S`.** The wiring:
  - makes the builder from `S.INITIAL`, which `S` must declare;
  - declares on it the steps of every flow on that ledger;
  - hands it to the component.

  The component declares its own steps and builds the ledger with its Inbox. The coordinator then runs each flow step
  on the built ledger: `Flow.mutate(builder.built(), step)`, atchung's chain step on another ledger. So a step may
  still `hold` its run for one of the owner's own steps to resume, as the editor's ask and save steps do.
  atchung gained `Ledger.Builder.built()` for this.

  The processor checks:
  - a ledger step has exactly one owner;
  - the owner is a logic component that takes its Inbox, never a view;
  - the step's third parameter is atchung's `Out`.
- **A ledger step gives anything.** What it gives is what it passes to `out.result(...)`, which no front end reads.
  So the next link may take any type, and a link that takes nothing it gives is not caught. This also means a flow
  with a ledger step cannot say `ends(...)`: the step's `Object` is not among what it ends with. The recall flow wanted
  `ends(WindowOpened.class)` and was refused, and it does without. Giving a ledger step a declared outcome type,
  as `decide` has from its return type, would close this. *Since built (2026-12-21): `@Gives`, §7.11.*
- **One step taken by two outcomes is declared twice.** In close tabs, `stop` takes both a `Cancelled` and a `Failed`.
  atchung types a step by what it takes, so each use is its own step on the ledger, named `stop` and `stop#2`.
- **Quitting stays the editor's chain.** The framework asks before a window closes, and it asks only the parts that
  hear `CloseRequested`, each by its name. A flow is not a part, so a quit flow would have let the window close
  without asking. Letting a flow answer the close gate is a candidate for vexelray-framework, not built.

  *Since built (2026-12-21).* vexelray-framework's flows-first §5.5 asks a flow on `CloseRequested` by the address it
  starts on, as it asks a part by its name (`6ff05eb`). The editor's quit is now `Closings.quitting`, started at
  `editor.quit` and made of the same steps as the chain was. `Editor` has no chain left and does not hear
  `CloseRequested`, and the generated `closeHearers()` is `["editor.quit"]`. Unlike the template's quit, this one
  still decides what is unsaved from the editor's own marks rather than reading the view. It is no later than the
  chain was, because the editor took `CloseRequested` straight from its inbox then and takes it a step later now.
  EditorTest mirrors the flow as it does the others. ViewTest's three quit tests ask the flow by its address.
  ottermate gained `close` for this (vexelray-gui), which asks a window to close by its close button's route. Under
  it, a file left unsaved and the main window closed asks "Quit with unsaved changes?". Cancel answers
  `proceed=false`, and the window and its unsaved tab stay. A second close and Discard answer `proceed=true`, the
  application stops, and the file is unchanged. The counts are in the table's last column.
- **Two shapes of round trip.**
  - **Asked for by one thing:** the flow starts on that and decides the request. This covers reveal, from the view's
    `RevealAsked`, and recall, from the main window's `WindowOpened`.
  - **Asked for by several of the editor's steps:** the flow starts on the request itself, works the job, and gives
    the answer to the editor's step. This covers open (`Read`), find (`Find`) and create (`Create`). A file is read
    for a click, a command-line argument and each file the session brings back, one at a time. Starting on the request
    keeps all of those in the steps that already decide them, and gives the answer one destination.
- **Retrigger.** Each read, find and create is its own run (`MANY`), as before. A second reveal while the first
  looks cuts it (`RESTART`), since only the newest is wanted. Recall is `MANY` so that the About window opening
  cannot cut the main window's run. That opening is a run of its own: its decision gives the `WindowOpened` back,
  and the run ends because no link takes it.
- **The editor's tests mirror the flows.** EditorTest is in `-core` and cannot reach the wiring `-gui` generates. So
  it builds the two chain flows link for link on its own tick, the same shape as `Closings`; a change to one must be
  made in the other. For reveal and recall it works its own job, run after the tick that asked it, as the job lane
  would.

  For open, find and create it hands each answer topic straight to the step. Its tests tell 31 answers, many with no
  request before them: a folder shown for the test, a file found by name. Making each of those asked first would
  rewrite the tests without testing more of the editor. The generated round trips are tested in ViewTest and in the
  live runs below.
- **Not ported.**
  - The editor's three remaining jobs answer the view as well as the editor: `MakeScratch`, `MoveScratch` and
    `WriteFile`.
  - `Scan` and `ReposFound` stream while Welcome is up.
  - `Remember`, `Dropping` and `StartRun` are sent with no answer.
  - The editor's 24 other steps are single reactions, each one message and one decision, and stay ledger steps, as
    ruled.
  - Waiting for an answer to a run's own question (`holdForPerson`, `answered`) and waiting on all of N saves
    (`written`) are gaps in the flow language.
- **The counts**, of `Editor` and the generated `TextEditorAppWiring`, before F6 and after:

  | | Before | After | After the quit (2026-12-21) |
  |---|---|---|---|
  | `Editor`'s own ledger steps | 36 | 24 | 17 |
  | `Editor`'s chains | 3 (close tabs, quit, run) | 1 (quit) | 0 |
  | `Editor`'s `@Hears` / `@Publishes` | 27 / 32 | 18 / 30 | 17 / 30 |
  | `Editor.java` lines | 1365 | 1327 | 1305 |
  | Flows in the editor | 17 | 24 (`Closings` 2, `EditorTrips` 5) | 25 (`Closings` 3) |
  | Flow steps on the editor's ledger | 0 | 17 | 25 |

  `Editor` no longer hears any of its jobs' answers it ported. Each is heard by one flow, which hands it to one step.
- **Tested**:
  - atchung: `LedgerTest`, a builder handed on gives its holder the built ledger.
  - The processor: `LedgerFlowsTest`, five cases. The written wiring, with the ledger, its steps and `stop#2`. No
    owner. No `INITIAL`. A third parameter that is not `Out`. A builder with no Inbox.
  - The runtime's full suite; the editor's 217 core and 87 GUI tests.
  - Live runs under ottermate:
    - a dirty tab closed with Ctrl+W asks, and "Don't save" closes it and leaves the file unchanged;
    - reveal from the tab's menu reveals its row;
    - a folder named on the command line comes back;
    - a file clicked opens in a tab;
    - a new name in the path bar makes the file, opens it and lists it.
- **Not here.** The candidates above.

### 7.11 What writing the template's editor asked for (2026-12-21)

Three rough edges vexelray-framework's P5 left (its TODO, *What writing the template's editor as flows left rough*).
Each adds, and no flow written before changes.

- **A method may run in two links of one flow.** A step's name is its method's, and its topic is named after it, so
  the second use was refused. It is now named `count#2`, the third `count#3`, as a ledger's step already was (§7.10);
  so are two methods of one name in two classes, and a job worked twice. The model still refuses two steps of one
  name, for a front end that names its own.
- **A step says what it gives: `@Gives`.** A ledger's step gives through its `Out`, which its signature does not show,
  so its next link could take anything, and a flow with one could not say `ends(...)`. `@Gives({Confirmed.class,
  Declined.class})` on the method says it, once for every flow that runs it, beside the code it is about, as
  `@Publishes` does for what a step sends. It lists what the run goes on with, so a step that holds its run lists what
  a later step resumes it with; `@Gives({})` is a step that ends the run. A step that returns `Object` may say it too;
  one whose return type already does may not. The body is held to it: an `out.result(...)` or a `return` of a type
  certainly not listed is an error. Helpers the step calls, and the step that resumes a held run, are not read. It is
  opt-in: without it a ledger's step gives anything, as before.
- **Several triggers start one flow: `orOn`.** `Flow.on(Chosen.class, "main.documents").orOn(Intent.class)`: the first
  link takes each trigger by its type, `.then(Chosen.class, ...)`, `.or(Intent.class, ...)`, and the rest is written
  once. It needed no new kind of link: a trigger is one more type the first link matches.
  - It is **one flow**, so the retrigger policy compares its runs whichever trigger started them. Triggers whose runs
    should not meet stay two flows.
  - `keyedByAddress()` and `heardAtTrigger(...)` read the address of whichever trigger started the run, so every
    trigger must have one.
  - Refused: a trigger the first link does not take, and two triggers one message would both match.
  - Whatever asks what starts a flow asks `Flow.starts()`, not `trigger()`, which is the first. The GUI profile's close
    gate does: one that missed a second trigger would let a window close without asking.
- **What it did to the template.** `tabMenu`, `commands` and `quitting`, which wrote the close's last seven steps three
  times, are one flow, `closing`. Its ledger steps say what they give, so the whole of it is checked.
- **Tested.** `FlowTest` (five cases, on the hand clock), `FlowWritingTest` (the processor, each compiled whole), the
  framework's `GuiProfileTest`, and the generated project's own tests over the merged flow.
- **Not here.** An `Intent` still starts two flows, `closing` and `viewCommands`: the second runs on the view's own
  queue, in the frame of the key, which a flow with a ledger step cannot.

### 7.12 A cut run stops its motion (2026-12-23)

Found by Distinction Graphs (its FN-1): a run cut by `RESTART` left its motion playing, moving what the new run's motion
moved. §4 had promised otherwise since the plan was written.

- **The coordinator says when a run stops waiting.** `Flow.cut(asked)` is a topic beside each asked step's, and a
  `Cut(run)` on it means that an answer would be dropped. It is sent when the run is cut, by a newer trigger or its
  bound, and when the step's own `within` ran out.
- **`Plays` cancels the motion's shred on it,** at the timeline's next drain. What it moved stays where it was. A run cut
  before the timeline heard its ask plays nothing.
- **The coordinator lets go of what a cut run held.** Only an answer did before, so a job that never answered, and now a
  motion that is stopped, would have left its entry in the book for good.
- **Any asked step may hear it,** an owner's or a job's too. Nothing but `Plays` does yet.
- **When a step's own bound runs out,** the coordinator learns of it at the run's next step on the coordinator, or its
  end. A mutation that takes the `TimedOut` runs first.
- **Nothing in a generated wiring changes.**
- **Tested** by `PlaysTest` (five more: a restart, a cut before the ask was heard, a cut heard first, the run's bound, the
  step's bound) and `FlowTest` (two more: a cut run holds nothing and names the run it cut; one answered in time is not
  cut).
- **Not here.** An `onCancel` step that is itself played and runs out of time: no step follows it to notice, so its motion
  plays to its end.

## 8. Open questions

All ruled by the author, 2026-12-18.

- **FQ1: How a flow is declared. Closed: the processor reads the builder.** A flow is a static method whose body the
  processor reads as a restricted language (only the builder's calls, method references, non-capturing lambdas,
  class literals), so every place and topic is known at compile time and a misplaced step is a compile error. The
  question was: that, or the builder runs when the wiring is built, as a chain does today, and the processor checks
  only the step references.
- **FQ2: Flows and chains. Closed: a flow extends atchung's `Chain`.** One engine: a chain is a flow whose links are
  all on ledgers, and chains.md's waits and outcomes are kept word for word. The question was: extend `Chain`, sit
  beside it, or replace it.
- **FQ3: The coordinator's lane. Closed: the logic lane by default, a daemon on request** (`@Flows(daemon = true)`,
  §3). The question was: that, always a daemon per `@Flows` class, or the logic lane only.
- **FQ4: Retrigger default. Closed: none.** Every flow states `IGNORE`, `RESTART`, `QUEUE` or `MANY`, and a flow that
  does not is a compile error. The question was: no default, or `IGNORE` or `RESTART` by default.
- **FQ5: Cancellation. Closed: committed steps stay committed, and a flow may add one `onCancel` link.** A saga with no
  automatic compensation; a cancelled run's motions are retargeted and its late job replies dropped by run id (§4).
  The question was: that, a compensating step per link, or no hook at all.
- **FQ6: Flows across a link. Closed: one runtime in v1.** Every generated step topic is `@Local`, and a step whose
  state is owned behind a link is refused; crossing links waits for [clusters.md](clusters.md). The question was:
  that, or a step's place may be behind a link with the portability rules applied to its payloads.
- **FQ7: Names. Closed: kept as drafts, with `fork` renamed `work`**, since a split is `.all(...)` and `fork` suggested
  one. The rest (`@Flows`, `Flow`, `check`, `play`, `tell`, `Retrigger`, `Motion`) are drafts until the v1 freeze.
- **FQ8: The module. Closed: split.** The vocabulary in `-api` beside the other annotations (the processor reads it),
  the coordinator in a new `vexelray-runtime-flow` on JDK and atchung only, nodes and checks in `-model`. The question
  was: that, or one `-flow` module holding both, which the processor would then read.

---

## 9. Non-goals

- Threads chosen by the author. A flow has no `on(thread)`; a step that needs a thread its place does not give it is
  a step on the wrong place.
- Closures. Every step is a declared function, as chains rule 1 says.
- Binding edges, or replacing bindings. State flows through owners and bindings; flows order edges.
- Flows created while the runtime runs. Like daemons and bindings, every flow is fixed at compile time; a run is
  data, a flow is not.
- A visual flow editor. The wiring model makes one possible later; this plan does not need it.

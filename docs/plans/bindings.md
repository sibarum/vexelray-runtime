# Bindings: state dependencies declared, wiring generated

*The design record. How to use bound state is in [concepts.md](../guide/concepts.md#bound-state).*

Status: **B0–B3 built; BQ1–BQ10 ruled (2026-11-29, §8). B3, `Timed<T>`, on 2026-12-20 (§7.5).** B0 and B1's model
half on 2026-11-21: `Owned`, `Live`, `@Bindable`, `@Derive` and `@Changed` in `-api` as drafts, `Bindings` and
`BindingGraph` in `-core`, flushed by daemons and the logic lane (§7.1 has what B0 found), and §4.1's checks on the
clean-slate plan's wiring model (§7.2). B2 on 2026-11-29: the processor reads bound state and surfaces those checks at
their Java elements (B1's other half), the generator writes the bindings, and the `@Derive` purity check, BQ6's
identity opt-in and BQ3's diamond note are built (§7.3, §7.4); the greeter binds across three parts, on the JVM and
as a native binary with empty reachability config. Since (2026-11-30, the clean-slate plan's R4): a state any part
publishes from two threads is held to the same "never a race" as two owners of a bound state.

**The ask** (the author, 2026-11-20): a data binding framework for the runtime, with primitives for proxying
objects, batching updates and lifecycle hooks, designed to work with kronometer (or another update scheduler) and
with atchung for message-driven state synchronisation. *"Instead of you manually setting up events to synchronize
and subscribe to state changes, you instead specify the state-dependencies between individual components, and the
event wiring is built at compile-time automatically. It's the logical model, over the physical. I think?"*

**The short answer to "I think?": yes, for state, and only for state.** The runtime already separates the two
things a message can be (T4.1): a **state** topic says *what is true now* (latest write per key wins), and an
**edge** topic says *what happened* (every one, in order). A binding is the logical model of the first kind. "The
title shown in the status bar is a function of the open document and the settings" is a fact about state, and
the topics, mailboxes, senders and recompute order that make it true are physical detail a processor can derive.
An edge is not like that: "save was pressed" is an event a part must react to on purpose, and hiding it behind a
binding would hide the part of the program that decides things. So edges stay `@Subscribe` and `Sender<T>`, as
today, and bindings cover state topics.

---

## 1. What exists already, and what is actually missing

Most of the machinery the ask names is already in the stack. The proposal is a layer over it, not beside it:

| The ask | What exists | Where |
|---|---|---|
| Message-driven state sync | `Topic.state(P.class, key)`: last write per key wins, cannot overflow, crosses a link as it is (state is idempotent by key, clean-slate §2.5) | atchung `Topic`, `Tick`; runtime `@Subscribe(key = ...)` |
| A single writer with coherent reads | `State<T>` (one producer, versioned immutable snapshots, lock-free reads, history) and `Ledger<T>` (a `State` changed only by declared steps, on its owner's lane) | atchung-core |
| Batching | A state mailbox coalesces per key; the tick delivers in rounds; a daemon takes one batch per frame (Q20) | atchung `Pump`/`Tick`, runtime `Daemons` |
| A reactive graph with derived values | `Cell`, `Signal` (`kron.computed`), `Effect`, with dependencies tracked by read-registration at run time, horizons and precomputation | kronometer-core |
| A bus value feeding that graph | `KronBridge.cell(topic, initial)`: a state topic drives a `Cell`, drained on the timeline | kronometer-atchung |
| Lifecycle hooks | `@Hook` stages: `started`, `stopping`, `stopped`, plus a profile's own | clean-slate §2.9, `Lifecycle` |
| Field-level dependency facts | Proposed as a future direction | clean-slate Q21 |

**What is missing is the declaration.** Today a part that shows a value derived from two other parts' state has
to: take a `Sender<T>` for its output, write a `@Subscribe` method per input, keep the latest of each input in a
field, recompute in each handler (so twice when both change in one batch, once with a half-updated pair), compare
with the last output, and send. All of that is boilerplate the processor could write, and two of the steps are
bugs waiting to happen (the double recompute, and the glitch where the output briefly reflects one new input and
one old one). The processor cannot check any of it either, because the dependency lives in handler bodies.

**And what this layer must not become.** Three things the stack has already ruled against shape it:

- **No runtime proxies.** No `java.lang.reflect.Proxy`, no bytecode generation, no reflection: native-image with
  empty reachability config is the bar (clean-slate §4.1). A "proxy" here is generated source, read at compile
  time like the rest of the wiring.
- **No shared mutable objects.** A part's state is confined to its lane (T2.7), and payloads are deeply immutable
  or intrabuf records (T2.4, clean-slate §2.5). So a binding never intercepts setters on a live object: the
  observed thing is an immutable value, and a change is a new value.
- **No second reactive graph inside a timeline.** Kronometer already owns fine-grained, same-thread, time-varying
  derivation, with horizons this layer knows nothing about. Bindings are the graph *between* parts (across
  threads, by messages, fixed at compile time); kronometer's is the graph *within* a timeline (one thread, dynamic,
  time-aware). §5 is where they meet. Pontif's GUI work reached the same boundary from the other side and rejected
  both a Java-side signal graph holding the model and a reconciler (`pontif-framework/docs/reactive-gui.md` §4).

---

## 2. The primitives

Four declarations and two handle types. Names are proposals (BQ8).

### 2.1 A bindable state

```java
@Bindable
public record Doc(String path, String text, Caret caret) {
    public static final Topic<Doc> TOPIC = Topic.state(Doc.class, Doc::path);
    public static final Doc INITIAL = new Doc("", "", Caret.START);
}
```

A bindable state is a payload with a **state** topic (as every payload declares its topic today) and an
**initial value**. The processor refuses `@Bindable` on an edge payload, and refuses one with no `INITIAL`.

The initial value is what removes a whole class of state from bindings: there is no "pending" binding, no
`null` before the first message, no `Optional` to unwrap in every derivation. Every bound value is defined from
construction, as a `Ledger.of(EMPTY)` is.

For a payload that crosses a link, `@Bindable` adds nothing to §2.5's rules: it is an intrabuf record like any
other payload, and a state topic already satisfies the idempotency rule.

### 2.2 The writer: `Owned<T>`

```java
@Component
final class Editor {
    private final Owned<Doc> doc;
    Editor(Owned<Doc> doc) { this.doc = doc; }

    @Subscribe void typed(Typed t) { doc.update(d -> d.withText(t.text())); }
    @Subscribe void moved(Moved m) { doc.update(d -> d.withCaret(m.caret())); }
}
```

- **One writer per state**, checked: exactly one part in a runtime takes `Owned<T>` (per key, for a keyed state,
  BQ1). Two writers is a compile error naming both. This is the rule that makes a binding safe to reason about,
  and it is atchung's `State<T>` rule ("one producer commits") lifted to a declaration.
- **Writes batch.** `set` and `update` change the owner's working value at once (the owner reads its own writes),
  but publish **once, at the end of the owner's batch**, and only if the value is not `equals` to what was last
  published (BQ6). Two handlers in one batch above publish one `Doc`, not two.
- **Backed by atchung.** `Owned<T>` is a `State<T>` with one implicit mutation (`set`), owned by the part's inbox,
  publishing on `T.TOPIC`. A part that wants named steps, undo, or chains keeps using a `Ledger` directly; whether
  `Owned<T>` should *be* a one-step `Ledger` so undo works on it for free is BQ7.

### 2.3 The reader: `Live<T>` (the "proxy")

```java
@Component
final class StatusBar {
    StatusBar(Live<Doc> doc, Live<Prefs> prefs) { ... }
}
```

`Live<T>` is the read-only proxy: a handle whose `get()` returns the latest value of `T` this part has been
delivered. It is not a proxy *of an object*; it is a proxy *of a topic's latest value*, which is the only shape
that keeps both the confinement rule and the portability rule.

- **Stable within a batch.** `get()` returns the value as of the start of the part's current batch. A state that
  changes while the part is running a handler is seen at the next batch, so one handler never reads two versions
  of one input.
- **Generated wiring, not a subscription in the body.** The processor sees `Live<Doc>` in the constructor, which is
  a declaration it reads, as it reads `Sender<T>` today. It generates the state mailbox (capacity 1 per key; a
  state mailbox cannot overflow) and the store behind `get()`.
- **Portable.** It is fed by the state topic, so it works the same whether the writer is on the same lane,
  another daemon, or another runtime behind a link. An in-VM fast path that reads the writer's `State<T>`
  snapshot directly instead of taking a message is an optimisation the generator may make later, never a
  semantic difference.

### 2.4 A derivation: `@Derive`

```java
@Component
final class StatusBar {
    @Derive
    static Status status(Doc doc, Prefs prefs) {          // pure: inputs in, a value out
        return new Status(prefs.showPath() ? doc.path() : name(doc.path()), doc.caret().line());
    }
}
```

A `@Derive` method is a pure function from bindable states to a bindable state. Its parameters *are* the
dependency declaration: this is the "specify the state-dependencies, not the events" of the ask.

- **What the processor generates:** a `Live` for each input, a store for the output, and a recompute that runs at
  the end of the declaring part's batch, **once**, and only if an input changed. Its result is published on the
  output's state topic as if the part held `Owned<Status>`, so a derivation is the owner of its output and the
  one-writer rule covers it.
- **Order and glitch-freedom within a part.** Derivations in one part run in the topological order of their
  inputs, after the batch's handlers, so a derivation over another derivation sees its new value in the same
  batch. Within one part there are no glitches.
- **The derivation graph is a DAG, checked.** A cycle of `@Derive` methods, through any number of parts, is a
  compile error naming the cycle. A feedback loop has to go through an edge or an `Owned` write in a handler, where
  it is visible, and paced by Q20's frame like any other message loop. This is the sharpest new rule, and it is
  only possible because the whole network is fixed at compile time.
- **Purity, checked on Java bodies.** No `Sender`, no `Owned`, no static field reads or writes, no I/O, no
  locks. Allocation is allowed (the result is one). It is the same body reader `StepCheck` uses for a ledger step,
  so it is a javac-front-end check (clean-slate §2.10). A derivation is a `static` method for that reason: the
  part's fields are not in scope, so its inputs are exactly its parameters.
- **Static, so placement is a choice the processor could make.** A derivation touches no part state, so in
  principle it could run with its inputs' writer, with its consumer, or anywhere between. v1 runs it with the part
  that declares it, which is the predictable answer. Letting the processor place it is BQ4, and is where "logical
  over physical" would go furthest.

### 2.5 An effect: `@Changed`

```java
@View
final class StatusView {
    @Changed void show(Status now) { label.text(now.text()); }               // the new value
    @Changed void diff(Status before, Status now) { ... }                    // or both
}
```

A `@Changed` method is the binding's hook: it runs on the part's own thread, after the batch's derivations, once
per batch in which the value changed, never for an unchanged one. It is where a binding ends in an effect. It is
what a hand-written `@Subscribe` on a state topic does today, minus the bookkeeping, and with one difference that
matters: it fires after the derivations have settled, never between them. Its parameter type is itself a read
declaration: `StatusView` above reads `Status` without taking a `Live<Status>`, and the processor wires it the same
way.

A `@Changed` method may write an `Owned` value or send on an edge. That is how a feedback loop is written, and it
goes through the part's next batch, so Q20 paces it.

### 2.6 Lifecycle

Bindings use §2.9's stages and add none:

| Stage | What the bindings do |
|---|---|
| construction | Every `Owned` and `Live` holds its type's `INITIAL`; every derivation has been computed once from initial values, so `get()` is defined before anything runs |
| `started` | Each `Owned` whose value differs from `INITIAL` publishes once; `@Changed` does not fire for initial values (BQ9) |
| a batch | handlers → derivations in topological order → one publish per changed output → `@Changed` effects |
| `stopping` | The part's last batch flushes its pending publishes before its own `@Stopping` hook runs, so state written in the last batch is not lost |
| `stopped` | Nothing: bindings have no resources |

So a binding needs no lifecycle code of its own, and an abstract daemon in a library can ship derivations and
`@Changed` hooks the way it ships `@Started` and `@Stopping` today (inheritance, §2.9).

---

## 3. Batching and scheduling: no new clock

**The binding layer has no scheduler of its own. A binding flushes at its part's batch end, and the part's batch
is already scheduled.** That is the integration point the ask means by "kronometer or some other update
scheduler":

| Part | Its batch | Who paces it |
|---|---|---|
| `@Component` on the logic lane | a tick (all rounds) | the tick: atchung's `Tick.run`, woken by arrivals |
| `@Daemon` | one drain of its mailbox | Q20: at most one batch per frame, 30 Hz headless by default |
| `@View`, GUI profile | one frame's widget tick | the GUI frame, which vexelray-gui drives from a `Kron.driven()` timeline |
| `@View`, headless | one request | the daemon that accepted it |

So in a GUI, kronometer already is the scheduler for views: the frame that drains a view's mailboxes is the
frame kronometer ticks. In a headless runtime the daemon's frame clock is (Q20, *"the frame clock is
configurable"*), and a runtime that wanted its daemons' frames to come from a kronometer `Rate` would supply that
clock without bindings knowing.

What this buys, besides one less clock: the coalescing the ask calls batching falls out at three levels with no
new mechanism. A writer publishes once per batch. A state mailbox keeps one value per key however many arrive. A
derivation recomputes once per batch however many inputs changed.

**Component bindings are tick-consistent.** For components on the logic lane, flush happens per tick, after the
last round, so every derivation in the tick sees a quiescent set of inputs. That is the strongest guarantee here,
and it exists because the tick has rounds.

**Daemon bindings are eventually consistent** (BQ3). Daemons have no rounds (clean-slate Q18). If `Doc` is owned
by daemon A, `Outline` is derived from `Doc` in daemon B, and daemon C derives from both `Doc` and `Outline`, then
C can see `Doc` v5 with `Outline` built from `Doc` v4, for a batch, until B's output arrives. The classic diamond
glitch. The proposal:

- The processor **finds every such diamond** across threads, since the derivation graph is static, and reports it
  as a warning naming the paths (this is the first instance of Q20 item 5's static analysis that bindings give
  for free).
- Each published bound value carries the versions of the inputs it was derived from (a small provenance vector in
  the generated envelope, not in the user's record).
- A derivation may opt into **consistent inputs**: it is not run until its inputs' provenance agrees, and runs at
  the batch where it does. That is a watermark protocol, and it is the same thing Q18 asks for. Whether it is
  built in v1 or waits for Q18 is BQ3.

---

## 4. What the processor builds and checks

### 4.1 On the wiring model (clean-slate §2.10)

New nodes and edges, so every front end (the annotation processor, Pontif's compiler, a hand-built model) gets
them:

- **State** node: a bindable type, its topic, its initial value, its one owner (a part's `Owned`, or a
  derivation).
- **Derivation** node: its inputs (states), its output (a state), the part it runs in.
- **Read** edge: a part's `Live<T>`, a derivation's input, a `@Changed` hook's value.

Checks on the model, for every front end:

| Check | Fails on |
|---|---|
| One owner | Two `Owned<T>`, or an `Owned<T>` and a derivation producing `T`, in one runtime (per key, BQ1) |
| Derivations are a DAG | A cycle of derivations through any parts |
| Bindable shape | `@Bindable` on an edge payload; no initial value; a bound type that is not portable when a link may carry it (§2.5's rules, unchanged) |
| No orphans | A derivation whose output nothing reads and that has no `@Changed`: a warning, as an unused `@Publishes` is |
| Read with no writer | A `Live<T>` or derivation input with no owner in the runtime: an error inside a runtime entry, allowed for a library compiled with no entry (clean-slate §2.1's rule for starters) |
| Diamonds across threads | §3, a warning |
| Main-thread values | A derivation may not take a main-thread value (T2.2), and its output is not one |

Checks on Java bodies (javac front end only): `@Derive` purity, and `Owned` not escaping its part (not stored in a
static, not handed to a job).

### 4.2 What it generates

For `StatusBar` above, roughly (the shape, not the final code):

```java
// in the generated wiring, where StatusBar is constructed
var docIn   = inbox.live(Doc.TOPIC, Doc.INITIAL);            // state mailbox + store, capacity 1 per key
var prefsIn = inbox.live(Prefs.TOPIC, Prefs.INITIAL);
var status  = bindings.derived(Status.TOPIC,
        () -> StatusBar.status(docIn.get(), prefsIn.get()),  // a direct call, no reflection
        docIn, prefsIn);                                     // dirty when either changes
bindings.order(status);                                      // topological, fixed at build
var statusBar = new StatusBar(docIn, prefsIn);
bindings.onChanged(status, statusBar::show);
```

`bindings` is a small runtime class in `-core` (per part: a dirty set, the fixed derivation order, the flush at
batch end), built and tested with hand-written wirings first, exactly as `Lifecycle` and `Daemons` were.

### 4.3 Field-level dependencies, later (Q21)

v1 tracks dependencies per value: `status` recomputes if `Doc` changed at all, including a change to `text` that
`status` never reads. That is correct and cheap for small records. Field level comes from the same place Q21 wants
it: the body reader sees that `status` calls `doc.path()` and `doc.caret()` and never `doc.text()`, so the model
carries `status ← Doc.{path, caret}`, and the generated change test compares those components only. No path
strings to write, no lenses to declare: the declaration stays the parameter list, and the precision is inferred.
This is the first, cheapest user of Q21's slicing, and it is a good place to build that reader before the
knowledge engine's transactions need it.

---

## 5. Kronometer: where the two graphs meet

Bindings stop at the part's thread. Anything that has to vary with *time* rather than with *messages*
(animation, smoothing, a value interpolated between frames) belongs on a kronometer timeline, and the hand-off is
one that already exists: `KronBridge.cell(topic, initial)` makes a state topic drive a `Cell`, drained on the
timeline.

Proposed, in an optional module so `-core` keeps depending on JDK and atchung only:

```java
@View
final class CardView {
    CardView(Timed<Elevation> lift, Kron kron, Card card) {        // Timed<T>: a Live<T> handed over as a Cell
        Signal<Double> sh = kron.computed(() -> 2 + 6 * lift.cell().get().value());
        kron.effect(frames, () -> card.elevation(dp(sh.get())));
    }
}
```

`Timed<T>` is a `Live<T>` whose wiring is `KronBridge.cell(T.TOPIC, T.INITIAL)` instead of a mailbox, so the
value enters the timeline at a definite moment, with the baton held, and kronometer's own graph (horizons,
precomputation, rate domains) takes it from there. Bindings say nothing about time; kronometer says nothing about
which part owns what. Only a profile whose host constructs a `Kron` (the GUI's) can hand one out, so `Timed<T>`
is a GUI-profile root until a headless runtime wants a timeline (BQ10).

The other direction, a kronometer value published as a bound state (a physics step's result read by the logic),
is a `kron.effect` on a rate that writes an `Owned<T>`. It needs nothing new, and it is paced by the rate, which
is the point.

---

## 6. Atchung across runtimes

Because every bound value is a state-topic payload, bindings cross a link (clean-slate §2.6) with no extra design:
the `ElektroBridge` carries the state topic, the reader's `Live<T>` is fed from the other runtime, and the one-owner
check becomes per-runtime plus whatever Q7 decides about which topics a link exports. Two runtimes that each
declare an owner of `Doc` and are linked are a conflict the link's surface should refuse at build time, which is
an argument for Q7's exported-topics answer.

---

## 7. Milestones

Each after the clean-slate milestone it needs. None changes `vexelray-framework`.

| | Deliverable | Needs | Acceptance |
|---|---|---|---|
| **B0** | `Owned`, `Live`, `Bindings` in `-core`; `-api` annotations as drafts for ruling | R4 (daemons batch) | Hand-written wirings: one publish per batch, once-per-batch derivation, topological order, `@Changed` after derivations, flush in `stopping`; a tick-consistent diamond on components; the daemon diamond glitch reproduced in a test (so BQ3 is decided against a real case) |
| **B1** | State/derivation nodes on `-model` and the checks of §4.1 | R3 (`-model`) | Each refusal shown on a hand-built model, then surfaced at the right Java element by the processor |
| **B2** | Generation and the `@Derive` purity check (both built 2026-11-29, §7.3); BQ6, BQ3's note and the native run (§7.4) | R3 (generator) | A headless sample with three parts and a derivation chain: golden wiring, JVM and native with empty reachability config |
| **B3** | `Timed<T>`, the kronometer adapter | the GUI profile (clean-slate §4.2) | A view animating a bound value on a timeline; `Kron.virtual()` test, no sleeps (built, §7.5) |
| **B4** | Field-level dependencies | Q21's body reader | A derivation untouched by a change to a field it does not read, asserted in a test |

### 7.1 What B0 found (2026-11-21)

Built ahead of Q20's frame gap, since a daemon's batch is already one `Pump.drain`: the frame gap will pace bindings
when it lands, with no change here. `BindingsTest` holds each of B0's acceptance points; the full build is 141 tests,
green.

- **The wiring is short.** A part's bindings are one call, `Bindings.daemon(host, d)` or
  `Bindings.component(host, name, lane)`, then `live`, `owned`, `derive` and `onChanged`. The bindings make their own
  mailboxes and senders, so the generated code for §4.2's example is one line per declaration.
- **Tick consistency needed a flush order, not only a flush point.** Flushing every component at the tick's end in
  construction order still glitched: a reader made before the part it reads from flushed first, saw the new input and
  the old derived value, and its `@Changed` fired on `Pair(1, 0)`. The logic lane now flushes components in the order
  of their reads, and hands each value a component publishes straight to the components flushed after it in the same
  pass; the bus still delivers it a tick later, equal, and changes nothing. The test was run with the order removed and
  fails on exactly that pair. This is the in-VM fast path §2.3 called an optimisation; on the tick it is what makes the
  guarantee hold. A cycle through owned writes (feedback, allowed) keeps construction order.
- **The daemon diamond glitches, as §3 said** (BQ3). The test pins it: the sink sees `Pair(1, 0)` and then
  `Pair(1, 10)`. B0 does not try to fix it.
- **Two owners and a derivation cycle are startup errors** (`BindingGraph`): two owners as the second is declared, a
  cycle when the host starts. Both move to the model in B1.
- **The last flush is a task, not a batch.** As the close begins, each daemon with bindings is handed one flush before
  its `stopping` hooks, so a value written by a delivery the close superseded is still published, before the hooks run.
- **Not built:** keyed states beyond "latest of any key" (BQ1), the read-with-no-writer check (needs the whole runtime,
  so B1), `Timed<T>` (B3), and anything the processor does.

### 7.2 B1 on the model (2026-11-21)

A part's bound state is `Bound` on the model (`OWNS`, `READS`, `DERIVES` with its inputs), on components and daemons.
`ModelTest` shows each of these refused on a hand-built model:

| §4.1 check | On the model |
|---|---|
| One owner | Built: two writers of a state, owned or derived, anywhere in the runtime |
| Derivations are a DAG | Built: a cycle through any parts, reported with its path |
| Bindable shape | Built: a bound edge, and a daemon's bound state that is not an intrabuf record. Not built: "no initial value", which is the shape of a Java declaration, so the processor's |
| No orphans | Built, as a note: a derived state nothing reads (and, since §7.4, that has no `@Changed`) |
| Read with no writer | Built: an error in a complete model, allowed in a library |
| Diamonds across threads | Built as a note (§7.4) |
| Main-thread values | Built for a derivation's inputs. Its output is a state on a channel, so it is never a main-thread value unless its type says so, which is not checked |

Also refused: a derivation whose input is not one of its own part's bound values (B0's `Bindings.derive` throws for
it at run time; the model says it at build time). `BindingGraph`'s startup checks stay until the generator replaces
hand-written wirings.

### 7.3 B2's generation (2026-11-29)

Built after BQ1–BQ10 were ruled. B2 was split in two (BQ scope, same day): **generation now, the `@Derive` purity
check next**, with R1's copy of `StepCheck`'s body reader, which it needs.

- **The processor reads bound state** (`Reader.bound`): an `Owned<T>` or `Live<T>` in a component's or daemon's
  constructor, each `static @Derive` method, and each `@Changed` hook (one parameter, or two of one type for before
  and after), attached to the state it watches. A derivation's input or a hook's state the part does not otherwise
  bind is read for it: the "a `Live` for each input" of §2.4, and the read §2.5 says a hook's parameter is. A
  `Live<T>` of a state the part derives is its own derived value, not a second read.
- **Refused at the Java element:** a bound type with no `public static final INITIAL` of its own type (the half of
  §4.1's *Bindable shape* that is a Java declaration's), a keyed state (BQ1; the processor reads the key from the
  topic's initializer, and `Channel` now carries `keyed`), a bound state with no topic, a non-static or empty
  derivation, a malformed `@Changed`, and bound state or `@Derive`/`@Changed` on a job, source, destination,
  recipe or view (a view's bindings are its driver's).
- **The generator writes it** before the part's constructor: `Bindings.component(...)` or `Bindings.daemon(...)`,
  then each `owned` and `live`, then each `derive` once its inputs exist, as locals the constructor takes
  (`Plan.Arg.Binds`); after the constructor, each `onChanged` as a lambda (one or two arguments, so the overloads
  never meet). The derivation is a direct static call, nothing reflected.
- **`@Hears` and bindings.** A component that takes an `Inbox` lists what it hears in `@Hears`, and `Logic`'s
  startup check now leaves out the topics its bindings hear, as it leaves out a ledger's and a stage's.
- **Shown by** `RuntimeProcessorTest` (the calls written; each refusal at its element), `GeneratorTest`, and `-host`'s
  sample, which grows the acceptance chain: the counter owns `Total`, the `Gauge` component derives `Level` from it,
  and the `Board` daemon derives `Mark` from `Level` and shows it in a `@Changed` hook. The hand-built model and the
  annotated sample generate the same golden wiring, which compiles under `-Xlint:all -Werror` and runs: one stored
  line reaches the board as `[1 line]`, on `vexel-daemon-board`.
- **Found in building it:** an `INITIAL` that disagrees with what its derivation computes from its inputs'
  `INITIAL`s is published at the first flush, and a `@Changed` downstream fires for it. That is correct (it is a real
  change from the readers' view) and the sample now keeps its initial values consistent.
- **Later the same day, `@Derive` purity and BQ5's note.** R1's copy of `StepCheck`'s body reader is in, as
  `-processor`'s `BodyCheck` (`docs/copied.md` says what it kept and left). It reads each `@Derive` method once javac
  has analyzed its class, and the helpers it certainly reaches, and refuses at the line: a listed effect (disk,
  network, a thread, a wait, the process's streams), a send (`Sender`, `Out`, `Atchung.publish`), a write to an
  `Owned`, a lock, and a static field written or read when not final, or any volatile one. Allocation is allowed. A
  `@Changed` hook whose own body writes an `Owned<T>`, where `T` is an input of a derivation in the same class, is a
  note (BQ5): a loop, allowed, paced by the next batch. As `StepCheck` is, this is a list of definite wrongs, never a
  proof: a library call, an interface's method and a class analyzed earlier are not read. `RuntimeProcessorTest`
  shows each refusal at its line, a helper's at the helper, and the note.
- **Not built then:** BQ6's identity opt-in, BQ3's diamond warning and the native run, all three built next (§7.4); a
  derivation or hook in another package than the wiring, which must be public and is not checked; BQ5's note through
  a helper the hook calls (only its own body is read for it).

### 7.4 B2's leftovers: identity, diamonds, native (2026-11-29)

- **BQ6, identity as an opt-in.** Spelt `@Bindable(identity = true)`. The processor reads it onto the model's `Value`
  (`identity`), and the generator passes `Bindings.Change.IDENTITY` to every `owned`, `live` and `derive` of that
  state, so its writer and every reader compare alike; a state without it generates as before, and the goldens are
  unchanged. In `Bindings` the change test is `Change.same`: a new instance is a change even when equal, and the same
  instance written again is not. `BindingsTest` shows both, with one reader comparing by identity and one by
  `equals` on the same state; `RuntimeProcessorTest` shows the generated calls.
- **BQ3, the diamond note.** On the model (`Network.diamonds`), so every front end has it. A derivation's inputs are
  followed back past whatever its own thread computes (its own derivations, and a lane's other components, flushed in
  the order of their reads) to what *arrives* from another thread. Two different arrivals with a common upstream
  state are a diamond, reported at the derivation with both paths, each state with its writer: `Doc (Editor) -> Sink,
  and Doc (Editor) -> Outline (Store) -> Sink`. Two values derived on one other daemon from one source are a diamond
  too, since they arrive as two deliveries. The same shape on one lane's components, or derived on the sink's own
  thread, is not. **It is a note, not a warning**: `Problem` has two levels, and the orphan check, which §4.1 also
  calls a warning, is a note; a javac warning would fail a `-Werror` build for a shape BQ3 ruled correct.
- **The orphan check honours `@Changed`.** §4.1 says an orphan is a derivation nothing reads *and that has no
  `@Changed`*; the model ignored the hook, so a derivation shown by its own part's hook (the host sample's board, the
  greeter's printer) was noted as unread. It no longer is.
- **The native run.** `-acceptance`'s greeter binds now, across three parts and two thread hops: the `Journal` daemon
  owns `Written` and counts each line it writes; the `Meter` component derives `Level` on the logic lane, compared by
  identity; the `Printer` daemon derives `Progress` from it and prints it in a `@Changed` hook. `GreeterTest`'s shared
  run, which the JVM and the native binary both pass, awaits `progress [2 lines] on vexel-daemon-printer` after two
  lines on the socket, and checks that no initial value was shown (BQ9). The native binary is built with empty
  reachability config, as before.

### 7.5 B3: `Timed<T>` (2026-12-20)

B3 is §5 as proposed, built first so that flows F4 can put a step on a timeline. Its decisions:

- **Its own module.** `vexelray-runtime-kron` holds `Timed<T>`, over `-api`, atchung and kronometer-atchung, so `-core`
  stays JDK and atchung. The processor and the model name it only as a string (`Environment.TIMED`).
- **The timeline is a root.** A profile with a timeline hands out a `KronBridge` (`Environment.TIMELINE`), and the
  wiring builds each `Timed` from it: `Timed.of(host.timeline(), Lift.TOPIC, Lift.INITIAL)`. No SPI method was added.
  The GUI profile's root is `Shell.timeline()`, a bridge over the runtime's bus that the framework drains once a frame
  on `KronoGui.frames()`. A profile without the root refuses a `Timed`, which is BQ10's "kronometer stays the GUI
  profile's".
- **It is not a `Live<T>`.** §5 called it one, but a cell belongs to the timeline, and a `get()` callable from any
  thread would be a race. `Timed<T>` has only `cell()`, read in a computed signal, an effect or a shred.
- **It is a view's, and a view's only bound state.** A `@View` may take a `Timed<T>`, and a component or a daemon may
  not (it takes a `Live`). A view still takes no `Owned`, `Live`, `@Derive` or `@Changed`, since those are a batch's,
  and the refusal now says a view reads bound state as a `Timed`. On the model a `Timed` is a fourth kind of bound
  state, `TIMED`, that reads (`Bound.reads()`), so the checks a `Live` meets meet it too. One owned by nothing is the
  same error, for instance.
- **Tested** by `TimedTest` (`-kron`, under `Kron.virtual()`, no sleeps): an owner's publish reaches the cell at the
  next frame's drain, and a view easing halfway each frame shows 4, 6, 7, then 3.5 once a later publish lands. Also by
  `TimedViewTest` (processor, on the kiosk profile, which gained a `timeline` root) and the framework's `GuiProfileTest`,
  which compiles a view taking `Timed<Lift>` under the real GUI profile.
- **Not here.** The bus keeps no last value, so a `Timed` built after its owner has published holds `INITIAL` until the
  next publish. A `Live` meets the same, but a view is built later than a component, at `tree`, which makes it likelier.
  The GUI profile's views are built before the first frame, and its owners publish in batches that run once the loop
  runs, so no view has met it yet.

---

## 8. Open questions

- **BQ1: Keyed states. Closed** (the author, 2026-11-29): **unkeyed only in v1**, one owner per type; a keyed state in `Owned`, `Live`, `@Derive` or `@Changed` is refused by name until a keyed design is ruled. The question was: `Doc` is keyed by path. Does `Live<Doc>` mean one key (chosen how: a filter on the
  declaration, as `@Subscribe(key = ...)` has), every key as a `Map`, or both as two types (`Live<T>`,
  `LiveMap<K, T>`)? And is "one owner" per type or per key?
- **BQ2: Is a derivation's output public? Closed** (the author, 2026-11-29): **public**, on its state topic, as §2.4 says. The question was: Published on its topic for any part to read (simple, and what §2.4
  says), or private to its part unless exported, so internal derivations don't widen the message graph?
- **BQ3: Consistency across daemons. Closed** (the author, 2026-11-29): **eventually consistent, each cross-thread diamond a warning naming its paths**; consistent inputs with provenance wait for Q18. The question was: Eventually consistent with the diamond warning only, or the
  consistent-inputs opt-in with provenance (§3) in v1? The second is Q18's watermark protocol in a small form.
- **BQ4: Placement. Closed** (the author, 2026-11-29): **a derivation runs in the part that declares it.** The question was: v1 runs a derivation in the part that declares it. Should the processor be allowed to move
  a pure derivation next to its inputs' writer, to save a hop and a glitch? That is the furthest "logical over
  physical" goes, and it costs predictability of which thread runs what.
- **BQ5: `@Changed` writing back. Closed** (the author, 2026-11-29): **allowed and paced, with a note** when it writes a state its own part derives from. The question was: Allowed and paced (as proposed), or refused when it writes a state the same
  part derives from, since that is a cycle in disguise?
- **BQ6: Change detection. Closed** (the author, 2026-11-29): **`equals` by default, identity as an opt-in** on the state. The question was: `equals` on records is right but can be costly for a large value. Identity
  (`==`) is cheap and correct for values that are rebuilt only on change. `equals` by default with an opt-in for
  identity, or the reverse?
- **BQ7: `Owned<T>` and `Ledger<T>`. Closed** (the author, 2026-11-29): **kept apart**; a part that wants undo uses a `Ledger`. The question was: Should `Owned<T>` be a one-step ledger, so undo (`Undo`, by snapshot) and
  chains work on bound state with no new code?
- **BQ8: Names. Closed** (the author, 2026-11-29): **the bindings keep their names, and the SPI's `ViewBinding` becomes `ViewDriver`.** The question was: `@Bindable`, `Owned`, `Live`, `@Derive`, `@Changed`, `Timed`. "Binding" itself is a word the
  plan already uses for the profile's `ViewBinding` (clean-slate §2.2), which is a reason to pick another name for
  either.
- **BQ9: `@Changed` on initial values. Closed** (the author, 2026-11-29): **not fired**; a part sets itself up from `get()`. The question was: Not fired (as proposed, so a view sets itself up from `get()` in its
  constructor), or fired once at `started`, so one method covers both?
- **BQ10: A timeline headless. Closed** (the author, 2026-11-29): **kronometer stays the GUI profile's** until a headless runtime asks. The question was: Does a headless runtime ever want a `Kron` root, for `Timed<T>` and rate-driven
  daemons, or does kronometer stay a GUI-profile concern?

---

## 9. Non-goals

- Runtime proxies, reflection or bytecode generation of any kind.
- Observing mutable objects. A bound value is immutable; a change is a new value.
- Binding edges. Events stay `@Subscribe` and `Sender<T>`.
- Two-way binding as a primitive. A text field and a model that "share" a value are a view reporting edits as
  edges and an owner writing state, which is Pontif's *uncontrolled input* ruling (`reactive-gui.md` §7) and the
  one-owner rule together.
- Replacing kronometer's `Signal` graph, or a reconciler/virtual tree for the GUI.
- Dynamic bindings created while the runtime runs. Like daemons, every binding is fixed at compile time.

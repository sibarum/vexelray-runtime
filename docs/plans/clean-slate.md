# `vexelray-runtime`: the runtime model, clean slate

Status: **R0 to R5 built** (R0 and R1 closed 2026-11-30, `Report` aside by design; R2 ruled 2026-11-28; R5
2026-11-30), **R6a built** as the knowledge engine's slice R (2026-12-06; R6b waits for the engine's M8); §4.0 has
the detail. The author chose the repository
name and ruled on `@Daemon` and the runtime model, and chose a clean-slate design over an in-place extraction, on
2026-11-17. §4.2, moving `vexelray-framework` onto the runtime, was done in that repository's own plan by 2026-12-08:
the framework is now the runtime's GUI profile.

*This is the design record. For how to use the runtime, read the guides in [../guide](../guide); for a summary of
where things stand, [../status.md](../status.md).*

The compile-time wiring in `vexelray-framework`, the `-api` vocabulary and the `-processor` that reads it, was written for a
desktop application with a window. Most of it isn't about windows. It describes how *any* VexelRay process is put
together and how it runs: parts built once in an inferred order, actors on lanes, jobs, sources and destinations,
a watchdog, an orderly close. The first program that wants it without a window is `vexelray-knowledge-engine`, a
pure-Java distributed database. Its `docs/architecture.md` §0 asks for no reflection, no runtime scanning and
native-image builds with no hand-written reachability config, which is exactly what this processor already
provides.

This document plans a repository of its own for that model, **`vexelray-runtime`**. Eventually
`vexelray-framework` becomes *the GUI profile of the runtime*: it supplies the window phases, the frame, the
shell's values and the GUI-only checks.

**Clean slate, then migrate, never both at once** (the author, 2026-11-17): *"we don't need to design the
-runtime API and do a migration simultaneously. Too much cognitive load, the API design might suffer."* So
`vexelray-runtime` is designed fresh. Code that translates verbatim is copied in, and `vexelray-framework` is left
alone while that happens. Moving the framework and its applications onto the runtime is a later plan of its own,
written once the runtime's API has settled (§4.2). This document is the first half. §1 is a map of what can be
copied, what needs redesign, and what the GUI keeps. §2–§3 describe the runtime. §4 builds it.

**Clean slate, but close to what exists, because it goes back** (the author, 2026-11-17): this is a clean-slate
implementation, *and* it will be refactored into `vexelray-framework` at some point, so it should stay very close to
the existing implementations. The two don't conflict once "clean slate" is read as *a clean desk*, not *a
different design*: the runtime is written without having to keep the framework building, but it is written in the
framework's shapes. In practice:

- **Same names, same shapes, by default.** A class copied in keeps its name, its public methods and its javadoc's
  reasoning. `Shell` and `Wiring` keep their roles (a `Host` is the generic half of `Shell`, with the same accessor
  names: `bus()`, `timer()`, `senders()`, `disposer()`, `setting(k, def)`, `inbox(...)`, `jobLane()`), and
  `Inboxes`, `Jobs`, `Sources` and `Destinations` keep their static-door signatures with `Shell` replaced by `Host`.
  When the framework migrates, `Shell` becomes a `Host` subclass and those call sites change by one type name.
- **A deviation is a decision, written down.** Where the runtime departs from the framework's name or shape (a GUI
  detail cut out, an enum opened into strings, a class split), `docs/copied.md` says so on that file's line, with
  the reason. A departure nobody wrote down is a bug in the copy.
- **The package mirrors the module.** `dev.vexelray.framework.api` → `dev.vexelray.runtime.api`,
  `…framework.core` → `…runtime.core`, and the generic half of `…framework.shell` → `…runtime.core` too (it has no
  GUI imports to keep it apart). The migration is then mostly an import rewrite.
- **R2 still designs fresh where the old shape is wrong** (`@View.window()`, `RunMode`, `@MainThread`'s refusal),
  but "it existed" is a good enough reason for a name, and "it would be nicer" is not a good enough reason to change
  one.

**The scope is the runtime model, not just a DI library** (the author, 2026-11-17): *"It's the implementation of
my runtime model that would apply to any jar or native-image binary."* So the concurrency model, `@MainThread` and
`@View` move along with the injection. `@View` moves as a generic MVC presentation and `@MainThread` as a fact
about every process. What stays in `vexelray-framework` is what only a GUI has: the frame and its stages, the window, and the
binding that drains views inside a frame.

**The model, as ruled on 2026-11-17** (§2.4 has the detail):

- **`@Daemon` is the runtime's basic unit**, not a framework component kind: *"if @Daemon was built as part of
  vexelray-runtime, it wouldn't need to be defined as a component kind."* A daemon is portable, has one thread and
  a mailbox, lives as long as its runtime, parks until it is told what to do, and talks by messages only.
- **A runtime is a compiled set of daemons plus the host process that owns the main thread.** Daemons are fixed
  at compile time: *"Yes, daemons are fixed at compile time. But a runtime can spawn another runtime and directly
  integrate with it via ElektroQ."*
- **`@VexelApp` is a runtime whose main thread drives the window.** A headless runtime gives the main thread to
  its host.
- *"The Knowledge Engine is a network of portable daemons."*

---

## 1. What is generic, what is the bus, what is the GUI

The classification below comes from the code as of `develop` on 2026-11-17, and each row gives its evidence.
There are three columns of destination:

- **R**: belongs in `vexelray-runtime`. For code, that means copied verbatim (repackaged) in R1. For an
  annotation, it means the concept carries over, but the API is designed fresh in R2, and the existing
  declaration is the starting point, not the answer.
- **R/split**: generic in concept, but today's declaration carries a GUI detail. The runtime's version is
  designed without it.
- **G**: stays in `vexelray-framework` and becomes the GUI profile in the later migration (§4.2).

"Moves" below means "belongs in the runtime". Nothing is removed from `vexelray-framework` by this plan.

### 1.1 `vexelray-framework-api` (21 annotations and types, 1.4k lines)

| Type | Dest. | Evidence |
|---|---|---|
| `@Configuration` | R | Holds `@Provides`. Its `components`/`jobs`/`sources`/`destinations` members list runtime parts, and none is GUI-specific. |
| `@Provides` | R | Factory method, called once, with null meaning absent. Its javadoc mentions `Tactroller`/`Clipboard`, but only as examples. A provided value becomes either portable or local to its runtime (§2.5). |
| `@Default` | R | Back-off rule, decided per mode (§3.3 for modes). |
| `@ConditionalOnType` | R | `Elements.getTypeElement` at compile time. Pure DI. |
| `All<T>` | R | Set-valued injection (regions.md). The processor names it by string in `Graph.ALL`. |
| `@Setting` | R/split | Concept is generic (key, default, typed accessor, one precedence order). But `Generator.setting` emits `shell.setting(k, def)`, so the settings source is the GUI `Shell` → it becomes a profile root (§2.2). |
| `@Withers` | R | Writes a record's withers. `RecordWithers` touches nothing else. |
| `@Stability` | R | A marker that nothing reads. Every moved type carries it. |
| `@Component` | R | An actor on the logic lane (T1.6). `lane = ...` names a `Crew` thread. No GUI type is involved. How it relates to the daemon as the basic unit is Q15. |
| `@Subscribe` | R | A mailbox on a component, a daemon *or a view*. The view half's drain is a binding (§2.3). |
| `@Hears`, `@Publishes` | R | Declared ends of atchung channels. They are needed for the message graph and `StepCheck`'s ledger rule. |
| `@Job` | R | Request → job lane → reply. Runtime half is `Jobs` (atchung + probe only). |
| `@Source`, `@Destination`, `Closer` | R | Producers and writers outside the process. Runtime halves are `Sources`/`Destinations`, which import no GUI type. Per components.md §14, question 5, they are optimised cases of a daemon. |
| `@MainThread` | R | The author: *"Everything that can run has a @MainThread."* Today it is refused in applications (T7.1), and the framework marks its own main-thread values in `Framework.Root.onMain` instead. The rule (a main-thread value may not reach a non-main part) is generic. Whether application code may own the main thread is the profile's decision: the GUI's refuses, the headless one allows (§2.3). |
| `@View` | R/split | The concept (presentation shows what the logic decided and reports what a person did, by messages, and decides nothing) works for an HTTP endpoint or a socket. Two details are GUI-specific: `window()`, and the javadoc's *"drained on the GUI thread in each frame's widget tick"*. Both move into the GUI profile's view driver. |
| `@OnMode` | R | A startup `if` on the mode. The mechanism is generic. |
| `RunMode` | R/split | Its values, `WINDOWED` and `FRAMES`, are GUI modes. The enum can't stay closed (§3.3). |
| `@VexelApp` | G (entry) | *"A runtime whose main thread drives the window"*: the GUI profile's entry, and it keeps `title`, `width`, `height` and `icon`. Its `name`, `formerNames` and `starters` are what every runtime needs, so the processor reads them through the profile's entry (§2.4). A headless runtime needs an entry that carries them too (Q10). |
| `@Draw` | G | A view's asked half, on every frame. Takes `Frame`/`Drawn`. |
| `@BeforeFrame`, `FrameStage` | G | Frame hooks. They have been refused since 0.2 and are kept only so the refusal can name what replaces them. |
| `@Daemon` | R (to build) | **The runtime's basic unit** (ruled 2026-11-17). [components.md](../../../vexelray-framework/docs/components.md) §14 (ruled 2026-11-12, commit `9401cb0`, not built) still holds for its threads, its mailbox (atchung's ordered `Pump`), ordering, capacity (64 per edge mailbox, overflow names the fix), ordered shutdown, `superseded.now()`, and `@Source`/`@Destination` as optimised cases. **§14's framing of it as a component kind is superseded**: it is not a kind of framework component but the unit a runtime is built from. It needs `Superseded`, `Daemons` in the host and named job lanes (`@Job(lane = ...)`), none of which is GUI. It is built new in the runtime (R4). |

### 1.2 `vexelray-framework-core` (26 types)

| Types | Dest. | Evidence |
|---|---|---|
| `Lanes`, `Watchdog`, `Timer`, `Disposer`, `Stalled`, `MainThreadBeat` | R | They import only `-api`'s `Stability`, `atchung` and `probe`. `MainThreadBeat` is the main thread's pulse for the watchdog. Its "parks when nothing is due" is GUI phrasing, but a headless host's main thread has the same three states. `Timer` is *"a daemon in all but name"* (components.md §14, question 5): whether it becomes one is decided after the first application daemon is built, as that ruling says. |
| `Launch` | R/split | Parses the generic `args`, but carries `RunMode` and `frames`. |
| `Phase` | → profile | `CONFIG, MODEL, GUI, TREE, WINDOW, ATTACH, RUN`. This is the GUI lifecycle. Each profile declares its own phases (§2.2). |
| `FrameHooks`, `Pacing`, `DeadlineSource`, `WakeSource` | G | The frame loop and its pacing. |
| `WindowCommand`, `WindowOpened`, `WindowClosed`, `WindowFullScreen`, `Modifiers`, `ThemeShifted`, `PickFile`/`Picked`, `Open`/`Opened` | G | Window and desktop messages. |
| `Ask`/`Answer` | R | A question from the logic to a person, answered by whichever view presents it: a dialog in a window, a prompt over HTTP or a socket. The records carry only an id, text, button labels and the asker's name, so they are MVC messages, not GUI ones. `Shell` answers them with native dialogs today, and that host side stays with the GUI profile. Under §2.5 an ask also carries a deadline. |
| `CloseRequested`/`CloseAnswer` | G for now | A window's close, asked of each hearer in turn. A runtime's equivalent is "shutdown requested; daemons may delay it", which is a generic cousin. That is open question Q5, not part of the first move. |

### 1.3 `vexelray-framework-shell` (53 types, the runtime half of the wiring)

GUI-free today: `Logic` (the tick), `Crew`, `Inboxes`, `Jobs`, `Sources`, `Destinations`, `Senders`, `Absences`,
`Faults`, `Heard`, `UncleanExits` and the `Wiring` base class (0 GUI imports each). They move with the runtime
model. `Inboxes` names `Answer` (which moves with it) and `CloseRequested` (which doesn't, until Q5) by type for
the hearers, and the second dependency is cut along with Q5. `Views` (imports `Gui`), `Shell` (8 GUI imports),
`VexelApplication` (12) and the rest are the GUI profile's host and stay. `Stalls` and `Closes` have one GUI
import each, so R1 copies their generic half by hand.

### 1.4 `vexelray-framework-processor` (15 classes, 7.2k lines)

The processor depends on `-api` and on `-core`, the latter for `Phase` alone. It names `-shell` and
`vexelray-gui` types only by string, so that the graphics stack stays off the processor path. That is why the
GUI coupling is spread through the processor as string constants, not imports.

| Class | Lines | Dest. | Evidence |
|---|---|---|---|
| `Graph` | 803 | R | Whole-program resolution, `@Default`/`@OnMode`/`@ConditionalOnType`/`All`/`Optional`, the colour rules (T2.2/T2.3/T3.7) and executors refused. It reads `View`, `MainThread`, `Hears` and `Subscribe` too, but each is runtime vocabulary once §1.1 holds. Main-thread-ness comes from `Framework.Root.onMain`, which becomes a profile root's flag. The portable/local rule (§2.5) lands here. |
| `Declarations` | 1066 | R | Shape checks (one constructor, `@Provides` in a configuration, `@Setting` types, …). It checks `@View` shapes, which are generic by §1.1. |
| `Generator` | 1331 | R/split | Phase inference (*"the latest phase of anything a part takes"*), mode narrowing, `if`s per mode and reverse close are generic. GUI parts: `Phase` constants, the floor at `Phase.TREE` for a `@View` (line 659), `Framework.method(phase)` naming `Wiring`'s six methods, `shell.setting(...)`, the frame-stage array, `@VexelApp`'s window facts and the hand-backs. All of those become profile data (§2.2). The runtime's generator is rewritten against the wiring model, not `Element`s (§2.10). |
| `Channels` | 775 | R | The message graph and T4.1/T2.4 on payloads. Atchung is part of the runtime model. `GUI_PACKAGE = "dev.vexelray.gui."` (widget messages heard by a view aren't crossings) becomes a profile hook. `TIMER` moves with `Timer`. The wire rules for daemon payloads (§2.5) land here. |
| `Topics` | 171 | R | `Topic.edge`/`Topic.state` by payload. Atchung only. |
| `StepCheck` | 1332 | R/split | Ledger steps (captures, statics, locks, effects, `@Publishes`) and deliveries that block (T5.8) are generic. `@Draw` bodies (no allocation, no log, no bus), display functions handed to a widget, `Gui.hear/mailbox/batch` and the widget-package constants are GUI. The reader and the effect table are shared, and the GUI rules plug in as a contributed check (§2.2). |
| `Shareable` | 297 | R/split | Deep immutability is generic. `Feed`, `ImageSdg`, `Node`, `TechniqueView`, `Paint`/`Role`/`Ink` are GUI value types accepted by contract. They become a profile's "trusted value types", and are local by nature (§2.5). |
| `Unresolved`, `Mirrors`, `Report` | 337 | R | Reading the vocabulary, counting errors, missing types (FN-30). |
| `RecordWithers` | 174 | R | |
| `BuildBill` | 82 | R | Reads `vexelray-build`'s bill. This is specific to the stack, not to the GUI. The bill is optional, and carried on the model (Q6, ruled B, §5.3). |
| `Framework` | 222 | G | The table: ~40 `Shell`/GUI type names as roots in `CONFIG`/`TREE`/`WINDOW`/`ATTACH`, hand-backs, `REFUSED` (raw bus, `Senders`, `Lanes`, `FrameHooks`, `Disposer`) and `SHELL_REFUSED`. *Its shape* (roots, hand-backs, refusals) is the SPI. *Its contents* are the GUI profile. `REFUSED` splits: the bus, `Senders`, `Lanes` and `Disposer` refusals are runtime rules, and `FrameHooks` is the GUI's. |
| `SpiBoundary` | 82 | G | A `@View` may not name `dev.vexelray.gui.core.spi`. |
| `TechniqueCalls` | 120 | G | `RenderTechnique.realize/record/close` are called only by the host. |
| `VexelProcessor` | 405 | R/split | The entry point and round logic. Its `VOCABULARY` list mixes all three columns. `@BeforeFrame`/`@Draw`/`@VexelApp` become the GUI profile's annotations. |

Rough proportions: about 5.5k of the 7.2k lines are generic once their GUI constants are lifted out. About 0.4k
are GUI outright (`Framework`, `SpiBoundary`, `TechniqueCalls`). The remaining ~1.3k are GUI rules inside shared
classes (`StepCheck`'s draw rules, `Generator`'s GUI emission and `Shareable`'s GUI types), and they move out
behind the SPI.

---

## 2. Profiles, daemons and runtimes

### 2.1 The idea

The processor today is one environment hard-coded: the roots, the phases, the wiring base class, the extra
annotations and the extra checks are all GUI. A **profile** is that environment written as data plus a few hooks,
loaded by the generic processor. `vexelray-framework` ships the GUI profile. The runtime has a headless profile
built in.

The profile lives **on the processor path**, not the runtime path. It is compile-time code like the processor, so
loading it with `ServiceLoader` from the processor path is fine. The application's binary never sees it, so
nothing about it reaches native-image. The ban on runtime discovery (`-api`'s package-info: *"Nothing here is
discovered"*) is about the application's classpath at run time. The processor path is javac's.

**Choosing the profile:** each profile declares its **entry annotation**, and the processor runs the profile
whose entry the compilation uses. `@VexelApp` selects the GUI profile, and the headless entry (Q10) selects the
headless one. A compilation with no entry (a library, a starter, or a set of daemons compiled alone) gets only
the generic checks, as `Graph` already allows today (*"A starter compiled on its own is allowed to need things"*).
Two entries in one compilation, or an entry whose profile is not on the processor path, is a compile error naming
the missing artifact. A profile-only annotation such as `@Draw`, met under a profile that doesn't know it, is a
compile error too.

### 2.2 What a profile contributes

A sketch, not a final signature. R3 builds it with the headless profile as its first implementation. The GUI
profile is its second, in the later migration, and the SPI should be written so that today's `Framework` table
fits it without contortion.

```java
package dev.vexelray.runtime.spi;

/** One environment a runtime can run in: its lifecycle, what the host hands out, and its own rules. */
public interface Profile {

    /** Canonical name of the entry annotation that selects this profile ("dev.vexelray.framework.api.VexelApp"). */
    String entry();

    /** The construction phases, in order. A part is built in the latest phase of anything it takes. */
    List<String> phases();                       // GUI: config, model, gui, tree, window, attach; headless: config, run

    /** The generated class's base, and the method each phase's construction goes in. */
    String wiringBase();                         // GUI: dev.vexelray.framework.shell.Wiring
    String phaseMethod(String phase);

    /** What the host owns and hands out: type, expression, first phase, main thread or not, portable or local. */
    List<Root> roots();                          // today's Framework.ROOTS
    List<HandBack> handBacks();                  // today's Framework.HAND_BACKS
    Map<String, String> refused();               // added to the runtime's own refusals, each with its reason

    /** Whether application code may own the main thread (§2.3). GUI: no. Headless: yes. */
    boolean mainThreadForApplication();

    /** Where @Setting values come from: an expression over the host, typed by the parameter. */
    SettingSource settings();                    // GUI: "shell.setting(k, def)"

    /** How a @View is driven: the earliest phase one is built in, what it may take, and what drains its mailboxes. */
    ViewDriver views();                         // GUI: floor "tree", drained in the frame by Views

    /** Value types accepted as shareable on their own contract, as Feed and Paint are today. */
    Set<String> trustedValues();

    /** Annotations only this profile understands (@Draw, @BeforeFrame), and the checks it adds. */
    Set<String> annotations();
    List<Check> checks();                        // run over the same model Graph and Channels see

    /** The run modes this profile knows, for @OnMode and @Default's per-mode question (§3.3). */
    List<String> modes();
}
```

Notes on the shape:

- **Phases become names, not an enum.** `Generator` compares phases with `compareTo`. It will compare indices in
  `phases()` instead. This is the single change that drops the processor's dependency on `-core`.
- **Roots stay strings.** That is the existing discipline (`Framework`'s javadoc: *"named by string, because the
  processor cannot depend on -shell"*), and `FrameworkTableTest` already checks the table against the real
  `Shell`. Each profile ships the same test, and the runtime provides it as a reusable base (`-testing`).
- **`Check` gets the model, not javac** (§2.10, ruled 2026-11-17). A model check sees the resolved graph
  (bindings, channels, roots) and runs for every front end. Rules that read Java bodies, such as `@Draw`'s rules
  over the `Trees` reader `StepCheck` already uses, are a separate javac-front-end check.
- **The runtime's own refusals are not the profile's to lift.** The raw bus, `Senders`, `Lanes`, executors and
  `Disposer` are refused by the runtime for every profile, and so are the portability rules (§2.5). A profile can
  only add refusals.

### 2.3 Views and the main thread, generically

- **`@MainThread`**: every runtime has a host that owns the main thread. A profile's roots carry `onMain`, as
  today, and the runtime keeps the one-direction rule: nothing that isn't main-thread may take a main-thread
  value, except a view whose binding drains on the main thread. In a `@VexelApp` the main thread drives the window,
  and the GUI profile keeps refusing `@MainThread` in application code (T7.1). **A headless runtime gives the main
  thread to its host, and application code may own it** (ruled 2026-11-17). The proposed shape is that at most one
  daemon declares `@MainThread`, and the host runs that daemon's mailbox on the main thread instead of starting a
  thread for it. That covers a library with main-thread affinity, or a process whose one job is a loop. A
  `@MainThread` daemon is never portable (§2.5).
- **`@View`**: the runtime owns the rules that make it presentation: decides nothing, takes no job, no inbox, no
  component on another lane, and nothing that isn't a view takes it. The profile's `ViewDriver` owns *when and
  where it runs*. For the GUI that means in each frame's widget tick, from `TREE`, may take the `Gui`, with
  `window()`. On the headless profile it could mean per request, on the thread of the daemon that accepted it, and
  may take the request's channel. `@View.window()` moves into a GUI-profile annotation, or into the binding (Q3).

### 2.4 Daemons, and what a runtime is

**A daemon is the basic unit.** It is one class with `@Daemon`, one thread for the life of its runtime, a
mailbox it drains in arrival order, and messages in and out, nothing else. components.md §14 rules its mechanics,
and they all stand: the ordered `Pump`, supersession by a newer state value or a declared stop, edge capacity 64
with a fault that names the fix, an ordered shutdown with a bounded wait, the watchdog not watching it, its sends
recorded for replay as arriving from outside, and `@Source`/`@Destination` as optimised cases (one class is one
kind). One addition (Q20, direction set by the author): a daemon that wakes takes whatever is in its mailbox at that
moment. A message that arrives while it works waits for the next frame (33 ms headless, the display's frame under
the GUI) instead of starting another batch at once. A lone message is still handled near-instantly, and a storm is
batched a frame at a time. A daemon that wants back-to-back batches says so on its `@Daemon`. What changes on 2026-11-17 is its standing. It isn't a fourth kind of framework component beside
`@Component`, `@Job` and `@Source`. It is what a runtime is built from, and it is defined in `vexelray-runtime`.

**Daemons are fixed at compile time.** The processor sees every daemon a runtime has. Nothing creates a daemon
while the runtime runs, and there are no keyed or dynamic instances. Work that varies (three documents to render,
three shards to serve) is either messages in one daemon's mailbox or more runtimes (§2.6).

**A runtime is a compiled set of daemons plus the host process that owns the main thread.** Its entry names it
and lists its starters, and the generated wiring builds its parts and starts its daemons in order.

- A `@VexelApp` is a runtime whose main thread drives the window.
- A headless runtime gives the main thread to its host (§2.3).
- What a runtime *does* is its daemons. Its lifecycle is theirs: they start in the order the wiring built them
  and stop in reverse, as `AutoCloseable` parts already do. The headless profile therefore needs only `config`
  and `run` phases. A "storage" or "listening" phase is a storage or listener daemon starting in order.

**Lifecycle hooks** (the author: *"If we give daemons lifecycle hooks, we can extend them if desired"*). The
proposal:

- *Started* is called once on the daemon's own thread, after the wiring has built every part and before the
  first delivery. A storage daemon opens its log here, and a listener binds its port.
- *Stopping* is called once on its own thread during §14's ordered shutdown, before the bounded wait ends in an
  interrupt. A storage daemon flushes here, and a listener stops accepting.
- The hooks are declarations the processor reads, for example `@Started` and `@Stopping` methods: no arguments,
  void, at most one of each per daemon, with a `@Subscribe` method's checks. A library may ship an abstract daemon
  whose hooks do the common part, and a project extends it. The names, the subclassing rule, and whether a daemon
  may wait for another's *started* message are Q11.

**The entry a headless runtime needs.** It needs one. Something has to carry the runtime's `name` (its app id,
log names and home directory come from it, as `Wiring.appId()` shows today) and its `starters`, which are named,
not found (`@VexelApp.starters`' javadoc). A spawned runtime also needs a compile-time handle, the generated
wiring class, for its parent to name (§2.6). `@VexelApp` can't be that entry, because it is the windowed runtime's,
and `@Daemon` can't, because it is the unit. The name and shape are open question Q10.

### 2.5 Portable daemons

A daemon has to be correct over the wire, not only in-VM, because the runtime it talks to may be in the same
process, another process or another machine (§2.6). The rules, as ruled on 2026-11-17, and how the processor
would hold them:

| Rule | What the processor checks |
|---|---|
| **Payloads are intrabuf records.** | Every payload a daemon hears or sends is a record annotated `sibarum.intrabuf.annotation.IntrabufMessage`, named by string as the processor names atchung types today. This replaces T2.4's in-VM deep-immutability check for daemon payloads. `Shareable` stays for what never leaves a runtime. |
| **Every ask has a deadline.** | A request that expects a reply (a job's request, an `Ask`, any request/reply pair the graph shows) carries a deadline component. A request without one is a compile error naming the record. |
| **Anything that changes state takes an idempotency key.** | A state topic is idempotent by its key already (latest wins, T4.1). An **edge** payload sent to a daemon is work of its own, so it must carry an idempotency key component, so that a retry over the wire is the same request and not a second one. |
| **Injection is portable or explicitly local.** | Everything a daemon takes in its constructor is either portable (a `@Setting`, an intrabuf value, a `Sender<T>` on a portable topic) or a value marked local to its runtime: a provided resource, a file handle, a GUI value, a `@MainThread` root. A local value is fine. The point is that the declaration says so, and the processor refuses a daemon that takes an unmarked value whose type isn't portable. Profile roots carry the flag, and `Shareable`'s GUI types are local by nature. |

How "deadline", "idempotency key" and "local" are spelled (a component type, an annotation on a record component,
an annotation on a provider) is Q16. The rules themselves are ruled.

### 2.6 Runtimes spawning runtimes

Daemons are fixed, so multiplicity and distribution come from runtimes. **A runtime can spawn another runtime and
integrate with it directly through elektro-Q**:

- **The handle is compile-time.** A parent names the child by its generated wiring class, so what can be spawned
  is known when the parent is built, like everything else here.
- **The link is elektro-Q.** The parent's and child's buses are bridged by an `ElektroBridge`
  (`vexelray-gui/docs/plans/architecture-proof.md` M3) over the in-VM transport when both share a JVM, and over
  `uds` or `tcp` when the child is another process or on another machine. Payloads are already intrabuf records
  (§2.5), so a topic crosses as it is, with no DTO layer.
- **The fast path stays fast.** As in architecture-proof §2 rule 3, the runtime's core never references
  elektro-Q. The link lives in its own module (`-link`, §3.1), and a runtime that spawns nothing never loads it.
- **Multiplicity:** three shards are three runtimes of one definition, each with its own daemons and its own
  watchdog, not one runtime with keyed daemons.

Whether a spawn is in-JVM, a child process, or both is Q12. Whether one binary can hold several runtime
definitions and choose one at launch is Q13. How a child's failure reaches its parent is Q14.

### 2.7 The knowledge engine as a network of portable daemons

For `vexelray-knowledge-engine` (`architecture.md` §11 distribution, §13 deployment modes, §14 modules), each
node role is a headless runtime, and the cluster is runtimes linked by elektro-Q:

| Runtime | Daemons (each with its hooks) | Linked to |
|---|---|---|
| **shard replica** (§11.1) | storage: log, version store, segments (*started* opens and replays the log, *stopping* flushes); txn: validation and ranking (§6–7); local indexes (§10); clock (HLC, §6.2) | the shard's other replicas (Raft), gateways, index nodes via the changefeed |
| **index node** (§11.3) | remote index maintenance, fed by changefeeds, serving reads at its watermark | shard replicas |
| **gateway** | planner (§3.1, §11.5), routing, scatter-gather (§11.2), auth (§12); its listener is a `@Source`/`@Destination` per client connection, and request handling is a `@View` on the headless per-request binding (§2.3) | clients, shard replicas |
| **embedded** (§13) | the same daemons, in a runtime spawned in the host application's JVM, linked over the in-VM transport | the host application's runtime (Q4) |

A single server is one process holding the gateway, one shard replica and its indexes: three runtimes spawned
in-JVM, or one runtime whose definition lists all three sets of daemons (Q13). §10's *"Plugins are registered by
explicit code at startup (a generated or hand-written registry)"* is `All<IndexPlugin>` provided by starters, so
the registry is generated, not hand-written. The engine needs no profile of its own unless it wants roots the
headless host doesn't have, and none is in sight.

*As built in R6a (2026-12-06):* the shard replica's daemons are the engine's steps, one daemon each (sequencer,
flusher, compactor, builder, vectors) sharing one `Shard`, plus one that reports its status. They are not a split of
storage and transactions by messages: that is the engine's M8. A provider opens and replays the shard, and the
runtime closes it after the daemons, so *started* and *stopping* hooks carry no storage work. A server runtime spawns
the replica, and no profile of the engine's own was needed (R6, *R6a as built*).

### 2.8 How runtime instances extend the model

A windowed application, a headless server, a CLI tool that runs once and exits, a test harness and an embedded
engine are all runtimes. They differ in what the host owns and in what happens around the daemons, not in how
parts are built or how they talk. So every extension point is one of four layers, each with one place it lives,
and none of them is a runtime lookup:

| Layer | Who writes it | Where it lives | What it can add | What it can't do |
|---|---|---|---|---|
| **Profile** (compile time) | A kind of executable: the GUI, headless, later perhaps CLI or test | Processor path, `ServiceLoader` (§2.1) | Phases, roots, hand-backs, refusals, settings source, view driver, run modes, its own annotations and checks, **its own lifecycle stages** (§2.9) | Lift a runtime refusal or a portability rule (§2.2) |
| **Host** (run time) | The same kind of executable | Runtime path: a subclass of `dev.vexelray.runtime.core.Host` | The values its roots name (`Shell` adds the `Gui`, the window, …), what the main thread does, **when each of its stages fires** | Build parts (the wiring does) or reorder daemons (construction order does) |
| **Starter** (compile time, shipped as code) | A library | A `@Configuration` listed in the entry's `starters` | Providers, components, jobs, sources, daemons, `All<T>` contributions | Be found without being listed |
| **Abstract daemon** (run time, shipped as code) | A library | A class a project's `@Daemon` extends | Hook methods (§2.9) and `@Subscribe` methods with the common behaviour: a log that opens and flushes, a listener that binds and stops accepting | Be a daemon by itself (only a concrete class with `@Daemon` is one) |

The rules that keep them composable:

- **A profile and its host are a pair.** The profile names the host's type as its roots' owner, and its
  `wiringBase()` is a `Wiring` subclass whose phase methods take that host. `FrameworkTableTest` already checks
  the GUI's table against the real `Shell`, and `-testing` makes that check a base class every profile reuses.
- **Hosts extend `Host`, not each other's internals.** The generic `Host` owns the bus, the lanes, the timer, the
  watchdog, the disposer, the settings, the logic lane, the daemons and the lifecycle. A profile's host adds its
  own values and the main thread's loop, and fires its own stages. Nothing generic is reimplemented, so a fix in the
  runtime reaches every kind of executable.
- **Several profiles never mix in one compilation** (§2.1): one entry, one profile. A library meant for several
  executables is compiled with no entry and shipped as starters (Q9).
- **An executable kind that only needs different stages, not different roots, needs no host of its own.** The
  headless host takes a list of extra stages to fire at named points (for example a CLI's `args-parsed`), so a
  small kind of executable is a profile plus a few lines, not a fork.

### 2.9 Lifecycle hooks, for any kind of executable

§2.4 gives a daemon *started* and *stopping*. The author's ask is wider: the same pattern for any kind of
executable, so a GUI can offer *window opened*, a server *listening*, a CLI *arguments parsed*, and a project can
hook any of them the same way it hooks *started*. The design:

- **A stage is a name the profile declares**, as phases already are (§2.2): `Profile.stages()` is a list of
  `Stage(name, order, thread)`. The runtime declares the stages every executable has, and a profile can only add
  to them:

  | Stage | Fired | Order across parts | Runs on |
  |---|---|---|---|
  | `started` | after every part is built and every daemon's thread is running, before its first delivery | construction order | the part's own thread (a daemon's thread; the host's for anything else until the processor can marshal onto the logic lane) |
  | `stopping` | when the orderly close begins, before the bounded wait | reverse construction order | the part's own thread |
  | `stopped` | after the last tick and every daemon has ended, before parts are closed | reverse construction order | the host's closing thread |

  `order` is forward or reverse, and `thread` is *own* (marshalled onto the part's daemon, so a hook keeps the
  part's confinement rule) or *host* (the thread that fired it).
- **A hook is an annotation meta-annotated `@Hook`.** `-api` declares `@Hook(String stage)` for annotation
  types, and `@Started`, `@Stopping` and `@Stopped` are its first three uses. A profile ships its own,
  `@WindowOpened` is `@Hook("window-opened")`, and the processor recognises any annotation carrying `@Hook`, so a
  new stage needs no change to the processor. A hook method has no parameters, returns `void`, declares no checked
  exception, and there is at most one per stage per class.
- **Who may have hooks.** Daemons, components, sources and destinations, and provided values that implement the
  runtime's `Lifecycle.Aware` (for code the project doesn't own). A view's hooks are its binding's call. A `@Job`
  has none: it holds no state to open or flush.
- **Inheritance is how libraries extend.** Hook methods are found on the class and its superclasses, so an
  abstract daemon in a library carries its hooks into every subclass. A subclass that declares a hook for the
  same stage *overrides* the inherited one, as a Java method would, and calls `super` if it wants both. The
  processor reports the override as a note, so a hook dropped by accident shows at the build.
- **Generated, not reflected.** The wiring registers each hook as a direct method reference with the host's
  `Lifecycle`, in construction order: `host.lifecycle().on("started", "app.Store", store::open)`, or
  `Daemons.hook(...)` for a daemon so it runs on the daemon's thread. The host fires a stage by name:
  `lifecycle().fire("window-opened")`. A stage the profile didn't declare is a compile error at the hook, and a
  stage the host never fires is caught by the profile's table test.
- **A failing hook is a fault**, as a throwing `@Subscribe` is: it halts, except during `stopping` and `stopped`,
  where the close continues, says what failed, and ends with a non-zero exit, so one daemon's bad flush doesn't
  keep the others' data from reaching disk.

`Lifecycle` (stages, registration, firing with order and thread) is plain runtime code, so it is built and tested
before the processor writes a line of it, with hand-written wirings, which `Wiring`'s javadoc already allows. The
headless host's extra-stages hook (§2.8) is tested with a made-up stage, so the pattern is shown to work for a kind
of executable that doesn't exist yet.

### 2.9.1 Q11's two additions, designed, ruled and built (2026-11-28)

Q11's ruling added two things to §2.9: **a profile's stage may carry a payload**, and **a daemon may wait for
another's *started***. This is their design. The author ruled the three open points the same day, each as
recommended: **A4 (a), B1 `@Daemon(after)`, B6 (i)**. The rest follows from what is built.

**Built the same day**, as designed except B5 (which says what changed and why): `Lifecycle.Stage`'s payload and
`Fires`, typed registration and `fire(stage, payload)`, an *each* stage published on its topic and heard as a
mailbox (`Daemons.hook`), a daemon's `started` bounded by its stall, `Lifecycle.after` and `Daemons.after`; the
SPI's `Stage` with `payload` and `each`; the model's `Environment.Stage`, `Hook.takes` and `Daemon.after`, with A2's,
A4's and B4's refusals; the generator's typed hooks and `after`; the processor reading a hook's parameter and
`@Daemon(after)`. Shown by `-core`'s `StagePayloadTest`, `ModelTest`, `GeneratorTest` and `RuntimeProcessorTest`.
**Later the same day, components too:** a component's hook for an *each* stage is a mailbox on its inbox
(`Inboxes.hook`), heard on its lane in arrival order with its mail; the stage's topic is the runtime's, so `Logic`'s
`@Hears` check leaves it out, as it leaves out a ledger's. **Not built:** an *each* stage hooked by a source, a
destination or a view (refused by name; a source or destination has no mailbox, and a view's hooks are its
binding's), and B4's note for a daemon listed in `after` that it already follows by construction, beyond the case where it
takes the other directly. No profile declares a stage with a payload yet, so none reaches a generated wiring outside
the tests.

#### What is true today, which shapes both

- **A stage fires once** (`Lifecycle`'s javadoc: *"a stage is a point in a runtime's life, not an event stream. What
  happens many times is a message"*). Its hooks are waited for one at a time, each at most `ownBound` (5 s), and
  `HALT` or `CONTINUE` is the stage's.
- **Inside one runtime, every `started` hook has returned before any daemon's first delivery.** `Host.start` runs
  `daemons.start()`, then fires `started` in full, then `daemons.open()`. A message sent to a daemon whose
  `started` has not run waits in its mailbox. So "wait for another's *started* before the first delivery" is already
  true for every pair of daemons in a runtime. What is not controlled is **the order of the `started` hooks
  themselves**: it is construction order, which follows constructor dependencies and breaks ties by name (§4.0).
- **Across runtimes, the gate is the link's.** clusters.md §6 parks every daemon until the required links are up
  and `@GoLive` has run. clusters.md §9 already says this replaces Q11's wait across the network.
- **The cluster hooks happen many times.** `@Disconnected(Peer)` and `@Reconnected(Peer)` (clusters.md §5) fire
  each time a link changes, each with a payload, and clusters.md §5.3 rules them messages in the mailbox, in arrival
  order with the deliveries. The GUI's `window-opened` happens once per window, not once per run.

#### A. A stage that carries a payload

**A1. The payload is the stage's, declared once.** `Lifecycle.Stage` gains a payload type, and the SPI's `Stage` its
canonical name; no payload is `Void` and the empty string. The built-in three keep none (ruled). The `@Hook`
annotation does not repeat it: the processor reads it from the profile's stage, and `ProfileTableTest` holds the
two records in agreement, as it holds the rest of `Stage` today.

```java
new Lifecycle.Stage("args-parsed", FORWARD, HALT, Args.class)       // the runtime's record
new spi.Stage("args-parsed", false, true, "app.cli.ArgsParsed", "app.cli.Args")
```

**A2. A hook method takes the payload, or nothing.** Zero parameters, or one whose type is exactly the stage's
payload type (types are names compared exactly, §4.0). A hook that ignores the payload need not declare it. The
processor refuses any other parameter at the hook, naming the stage's type. The payload must be shareable: a stage
never crosses a link, so an intrabuf record is not required.

```java
@ArgsParsed void parsed(Args args) { ... }     // or: @ArgsParsed void parsed() { ... }
```

**A3. Generated as a typed registration.** `Lifecycle.on(stage, part, Class<P>, Consumer<P>)`, checked against
the stage's type when registered. The host fires it with `fire(stage, payload)`. `fire(stage)` stays for a stage
with no payload, and firing with the wrong one fails with both types named.

**A4. A stage that happens many times is delivered as a message** (ruled 2026-11-28: (a)). `window-opened` once per
window, and the cluster's peer hooks, cannot be stages that fire once. Two shapes were put:

- **(a) Ruled: the stage says how often it fires.** `Stage.once(...)`, as every stage is today, or
  `Stage.each(name, payload)`. An *each* stage needs a payload and fires only after `started`, any number of times.
  It is backed by an edge topic of its payload type, so a hook for it is a `@Subscribe` in all but spelling. It is
  delivered on the part's own lane or mailbox, in arrival order with the rest of its mail (clusters.md §5.3's rule),
  and is not waited for. A hook that throws goes to the fault policy, as a delivery that throws does. Order and
  failure mean nothing for an *each* stage, so it declares neither.
- **(b)** Stages stay once only, and a profile that needs a repeated event publishes a topic, and its "hook" is a
  plain `@Subscribe`. That is less to build, but then `@WindowOpened` and `@Disconnected` are not hooks, which goes
  against §2.9's ask (*"hook any of them the same way it hooks started"*) and against clusters.md §5.

#### B. A daemon waiting for another's *started*

**B1. Spelled on the daemon, by class** (ruled 2026-11-28): `@Daemon(after = Journal.class)`. Classes, not names, so a
rename is a compile error, not a silent loss of order. On the daemon and not on `@Started`, because the order holds
for every stage a daemon hooks, not only `started` (B3). The alternative put was `@Started(after = ...)` on the hook.

```java
@Daemon(after = Journal.class)          // binds its port only once the journal has opened and replayed
final class Listener { @Started void bind() { ... } }
```

**B2. What it promises.** This daemon's hooks for every *forward* stage (`started`, a profile's `args-parsed`) run
after each listed daemon's have returned. Its first delivery already comes after every `started` (above), so `after`
adds nothing there. It orders the hooks, and that is the part construction order leaves to a tiebreak.

**B3. Reverse stages run in the reverse order.** `stopping` and `stopped` run this daemon's hooks *before* the
listed ones', so the listener stops accepting before the journal flushes. That is the reason to order every stage
and not only `started`: the order a runtime comes up in is the order it goes down in, reversed, as construction and
the `Disposer` already are.

**B4. Checked.** Each listed class is a `@Daemon` of the same runtime (anything else is refused at the annotation,
naming it). A loop of `after`s is refused, naming the loop. Listing a daemon this one already follows by
construction is a note, since it changes nothing and may hide a dependency someone later removes. `after` never
reaches across a link: that is clusters.md §6's gate, and the refusal says so.

**B5. Built in `Lifecycle`, from edges the wiring declares** (as built, 2026-11-28; the design said the plan). The
design had the plan compute a hook order and the generator register hooks in it after the last step. Building it
showed why not: the generated wiring holds each daemon's handle in a local of the phase method that builds it, and
daemons are built in different phases, so there is no one place after the last step that sees them all. Instead the
wiring says each `after` as an edge, by the daemons' names (`host.daemons().after(host.lifecycle(), listenerDaemon,
"journal")`), and `Lifecycle.fire` orders a stage's hooks by them: at each step, the first hook in registration order
whose part waits for no part with a hook still to run, reversed for a reverse stage. Registration order stays
construction order, construction and the close are unchanged, and a hand-written wiring gets `after` too.
`Lifecycle.after` refuses a loop, as the model does at compile time.

**B6. Starts stay one at a time; a daemon's `started` is bounded by its `stall`** (ruled 2026-11-28: (i)). The question
was: Today `started` hooks run one at a
time and each is bounded by 5 s, so a daemon replaying a large log fails the start, and two slow replays add up.
With `after`, the order is a graph, and hooks with no path between them could run at once, each on its own thread.
That changes the ruled *"forward, in construction order"* to *"in an order consistent with construction and
`after`"*, and needs a per-daemon start bound in place of the one `ownBound` (perhaps `@Daemon(stall)`). It is not
needed for `after` to work. Two options: (i) keep starts one at a time for now and only lift the 5 s bound for a
daemon's `started` to its `stall`, or (ii) build the parallel start with `after`. **(i) is ruled**: the order stays
the ruled one, and a daemon's `started` hook is waited for as long as its `stall` (the shared one unless
`@Daemon(stall)` says otherwise). Other hooks keep `ownBound`. A parallel start can come later, on its own ruling.

### 2.10 One wiring model, several front ends

**Ruled 2026-11-17**, when the author decided Pontif runs on the runtime (*"I think Pontif would be refactored (or
gain an additional build target) to use vexelray-runtime"*). Given the choice between Pontif emitting annotated
Java for this processor, and the generator taking a model that javac annotations are only one way of building, the
author ruled for the second: *"I agree, b"*.

**The generator takes a model, not javac `Element`s.** The model is plain Java data: the runtime's parts
(providers, components, jobs, sources, destinations, daemons, views), the values each takes, the topics each
hears and sends with their kinds, `All<T>` sets, modes, construction order, and the lifecycle hooks of §2.9.
Every decision that is about the program, and not about how it was written, is made on the model:

- phase inference and construction order;
- one provider per type per mode, `@Default` back-off, `All<T>`;
- the colour rules (T2.2, T2.3, T3.7), and main-thread values (§2.3);
- the channel rules (T4.1), and the portability rules of §2.5;
- the profile's model-level checks;
- the generated wiring.

**Front ends build the model.**

| Front end | Builds the model from | Status |
|---|---|---|
| The annotation processor (`-processor`) | Java declarations with the R2 annotations, read through `javax.lang.model` | R3 |
| Pontif's compiler (`pontif-compiler`) | A Pontif program's static conductor topology. Seating comes from the entry-point manifest (Pontif's `docs/orchestration.md`, *Seating*), so it is fixed at compile time | Pontif's work, after R3 |
| A hand-written wiring | The same model, written as Java by a person or a test. `Wiring`'s javadoc already allows hand-written wirings, and §2.9's `Lifecycle` is first tested that way | Exists today as hand-written `Wiring` subclasses. Building them through the model is R3's test front end |

Pontif's compiler is a Java/Maven project, so it builds the model in-process by calling `-model`'s API. There is
no serialized model format to design or version.

**What stays in a front end** is what is about how the program was written:

- reading Java bodies, which is `StepCheck`'s ledger, delivery and draw rules, and `TechniqueCalls`;
- the shape of an annotation's use;
- how a source location is reported.

The model carries an opaque location per element, so a refusal names the Java element or the Pontif source line it
came from. Pontif has body rules of its own (its conservation and receipt checks), which are its front end's
business. **So a Pontif program gets the same refusals as a Java one** for everything on the model: the portability
rules, the colour rules, a profile's model checks. It does not get the Java-body checks, which have no meaning for
it.

**What this changes in what exists** (as of `6cfa75e`):

- `dev.vexelray.runtime.spi.Check` takes javac's `ProcessingEnvironment`, `RoundEnvironment` and `Element`. It
  splits in two: a check over the model, which every front end runs, and a javac-front-end check for Java bodies.
  `-spi` then needs the model module, not `java.compiler`, for everything but the second.
- `Generator`, rewritten in R3 anyway, is written against the model first. The annotation processor is then its
  first front end, not its only caller.

### 2.11 How Pontif maps onto the runtime

As the author ruled it (2026-11-17): *"Conductors should be more like daemons, widgets are more like
components."*

| Pontif | Runtime | Notes |
|---|---|---|
| A **conductor** (single-owner state, an inbox, `emit`/`apply` actions; `docs/orchestration.md`, *The conductor graph*) | a `@Daemon` | One thread per conductor, at any count: parked until a message arrives (Q17, closed). Pontif's "graph is fixed at compile time" and "no runtime conductor spawns" are the runtime's "daemons are fixed at compile time" (§2.4). An `emit` is a send on the payload's topic, and arrival order (the ordered pump) replaces the tick's rounds. |
| `main`, *"the one conductor pinned to the main thread"* (orchestration.md, *Seating*) | a `@MainThread` daemon on the headless host (§2.3) | Under the GUI profile, the main thread is the window's, as Pontif's *Hosted on VexelRay 0.2* ruling 1 already says. |
| Tick-shaped GUI pieces: widgets, and the per-frame `.current`/`.next` cell fold (`docs/reactive-gui.md`; `Cell[T]`, orchestration.md) | components in the tick | They want the round boundary: a frame reads one consistent `.current`. |
| `expr on Thread` / `… on Gpu` (placed one-shot work, orchestration.md, *Seating*) | a job on a named lane (`@Job(lane = ...)`, R4) | `on Gpu` is a lane whose job dispatches to the device. |
| `spawn Conductor over process` / `over host` | runtimes spawning runtimes (§2.6) | Each seat across a process or machine boundary is a runtime of its own, linked by elektro-Q. |
| `[Result \| Unreachable]` on a remote or process seat (orchestration.md, *The tier matrix*) | the deadline rule of §2.5 | Every ask across a link has a deadline, and `Unreachable` is what a missed deadline or a dead link becomes. |
| The journal as the wire format (orchestration.md, *The journal is the wire format*) | intrabuf payloads (§2.5) | To be reconciled by Pontif's front end. Pontif's journal entries become intrabuf records, or are carried inside one. |

This supersedes Pontif's *Hosted on VexelRay 0.2* rulings 2 and 3 (orchestration.md), which put every conductor on
the framework's logic tick. Under the runtime, a conductor is a daemon off the tick, and only the tick-shaped GUI
pieces stay in it. Those rulings are Pontif's to update, in Pontif's docs.

---

## 3. The new repository

### 3.1 Name, coordinates, packages

**`vexelray-runtime`**, groupId `dev.vexelray.runtime`, packages under `dev.vexelray.runtime`.

| Module | Package | Contents | Depends on |
|---|---|---|---|
| `vexelray-runtime-api` | `dev.vexelray.runtime.api` | The vocabulary in §1.1's R rows: `@Daemon`, `Superseded`, the lifecycle hooks, the headless entry (Q10), and the portability markers (Q16) | JDK only |
| `vexelray-runtime-core` | `dev.vexelray.runtime.core` | `Daemons`, `Lanes` (with named job lanes), the tick (`Logic`, `Crew`, `Inboxes`), `Jobs`, `Sources`, `Destinations`, `Senders`, `Watchdog`, `MainThreadBeat`, `Timer`, `Disposer`, `Launch`, `Absences`, `Faults`, the `Wiring` base | `-api`, `atchung-core`, `atchung-probe` |
| `vexelray-runtime-model` | `dev.vexelray.runtime.model` | The wiring model (§2.10), the checks that run on it (resolution, colour, channel and portability rules), and the generator. Front ends build the model and call it | JDK only |
| `vexelray-runtime-spi` | `dev.vexelray.runtime.spi` | `Profile`, `Root`, `HandBack`, `Check` (over the model), `ViewDriver`, `Stage`, … The javac-only body check lives in `-processor` | `-model` |
| `vexelray-runtime-processor` | `dev.vexelray.runtime.processor` | The annotation-processor front end: Java declarations → model, the Java-body checks (§1.4 R rows that read bodies), and the built-in headless profile. Loads other profiles with `ServiceLoader` | `-api`, `-spi`, `-model` |
| `vexelray-runtime-host` | `dev.vexelray.runtime.host` | The headless host: runs a wiring, owns the main thread and hands it to a `@MainThread` daemon if there is one, signals → orderly close | `-core` |
| `vexelray-runtime-link` | `dev.vexelray.runtime.link` | Spawning a runtime and linking its bus to the parent's over elektro-Q (in-VM, `uds`, `tcp`); a child's failure reported to its parent (Q14) | `-core`, `elektroq-*`, `atchung-elektroq`, `intrabuf-runtime` |
| `vexelray-runtime-testing` | `dev.vexelray.runtime.testing` | Compile-a-source-and-read-the-diagnostics harness (today in `VexelProcessorTest`), a golden-wiring assertion and the root-table test base, for profile authors; a two-runtime harness over the in-VM transport for daemon authors | `-processor`, `-link`, JUnit |
| `vexelray-runtime-architecture` | (test only) | Guards, by constant pool (as `vexelray-gui-architecture` does): no `dev.vexelray.gui`, `dev.vexelray.engine`, `dev.vexelray.framework` or `tactroller` name in any main class, and no elektro-Q name outside `-link` | test scope only |
| `vexelray-runtime-acceptance` | (profile) | Sample headless runtimes built and run, JVM and `-Pnative` (R3–R5) | everything above |

The `-api`/`-core` split keeps the rule `vexelray-framework` already holds: `-api` stays JDK-only, and `-core` takes the JDK
and atchung. The headless profile lives in `-processor`, on the processor path, and its host in `-host`, on the
runtime path, so no processor-path code reaches the binary. The wire is confined to `-link`.

### 3.2 What `vexelray-framework` becomes, later

The target for the later migration (§4.2), not work in this plan:

| Module | After |
|---|---|
| `vexelray-framework-api` | `@VexelApp` (the windowed runtime's entry, §2.4), `@Draw`, `@BeforeFrame`, `FrameStage`, and the GUI's view annotation if Q3 lands that way |
| `vexelray-framework-core` | The frame loop and window messages (§1.2 G rows) |
| `vexelray-framework-shell` | `Shell`, `VexelApplication`, `Views`, the GUI host: the host that gives the main thread to the window |
| `vexelray-framework-profile` (new) | The GUI `Profile`: today's `Framework` table, `SpiBoundary`, `TechniqueCalls`, the `@Draw` checks, GUI shareable types |
| `vexelray-framework-processor` | **Kept as an artifact**, emptied to a dependency on `vexelray-runtime-processor` + `-profile`, so every application's `<annotationProcessorPaths>` keeps working unchanged |

### 3.3 Run modes

`@OnMode(RunMode[])` takes enum constants, and an annotation can't take a value from an enum a profile defines.
There are three ways out:

- (a) `@OnMode(String[])`, checked against `Profile.modes()` at compile time. A misspelt mode is still a compile
  error, but now through the processor, not javac.
- (b) Each profile ships its own mode enum and its own `@OnMode`-shaped annotation.
- (c) The runtime fixes a small universal set (`NORMAL`, `HEADLESS`, `FIXED`) that profiles map.

(a) is ruled (the author, 2026-11-28). It keeps one annotation and one rule, and the house rule (*a compile error beats a startup
error*) still holds. ~~The GUI profile's `modes()` is `WINDOWED, FRAMES`.~~ **Corrected** (the author, 2026-12-05,
the framework's runtime-migration.md MQ2): the GUI profile's `modes()` is the runtime's `session, fixed`, as the
headless one's is. A `-core` shared by a windowed and a headless runtime (Q9) needs its `@OnMode` to mean the same
under both, and two names for one mode is the alias the framework's v1 forbids.

---

## 4. Milestones

### 4.0 Where it stands (2026-11-17)

`mvn install` is green: 131 tests across six modules at the time (176 across seven on 2026-11-21, with `-model`). What
exists, against the milestones below:

| Milestone | Done | Not done |
|---|---|---|
| **R0** | Parent POM and modules `-api`, `-core`, `-spi`, `-processor`, `-host`, `-architecture`; the no-LWJGL enforcer rule; the guards, each shown red on a planted violation (`GuardsTest`). `-testing` and `-acceptance` (R3), `-link` (R5), the native build (R3 on). **2026-11-30:** the `vexelray-bom` entry: eight artifacts at one `vexelray-runtime.version`, the acceptance samples and the guard left out as everywhere in it, and the runtime moved from intrabuf `0.1.3` to the stack's `0.1.4-SNAPSHOT` so the BOM's versions are the ones it was built and tested with (JVM and native). An additive entry in `vexelray-framework`'s tree, which the bar's item 4 does not mean to forbid: no consumer's build changes. **Later on 2026-11-30:** the runtime on GitHub (`sibarum/vexelray-runtime`, public, `develop` and `main`), and `bootstrap.sh` cloning and installing it after `atchung`, its last dependency in the stack; `--check` finds it from an empty folder, a fresh clone builds as the script builds it, and the framework's repositories page and getting-started say a template project does not use it yet. **Later still:** `vexelray-build` stamping, `identify` and `isolate` in every module, as every sibling; `isolate` found no platform-specific line | Nothing |
| **R1** | `-core`'s copies with their tests (81 copied tests pass on `Host`); `docs/copied.md`. **2026-11-29:** the processor's generic classes with their tests: `StepCheck`'s generic half (as `BodyCheck`), `Shareable`'s, `RecordWithers`, `Unresolved`, `Declarations`' generic checks; `StepCheckTest` and `WithersTest` as they were, T4.5 and T5.8 ported, `DeclarationsTest` | `Report` (by design). **2026-11-30:** `BuildBill`, `BuildInfo` and `StackCheck`, built as Q6 ruled (§5.3): the bill on the model as `Build`, baked in as `Wiring.build()`, `Headless --version` and its start line, the stack check at start, the source on `ChildReady`, the installer check on any entry; the greeter's `--version` answers its stamp, JVM and native. `Declarations.returnsAnInterface` is ruled out (the author, 2026-11-29): T2.6's advice to provide a record stands |
| **R2** | `@Daemon`, `Superseded`, `@Hook` with `@Started`/`@Stopping`/`@Stopped`, `@VexelRuntime` (Q10), `@OnMode(String[])`, `@View` without `window()`, `@Job(lane)`, `@Local`/`@Deadline`/`@IdempotencyKey` (Q16). **2026-11-28:** ruled by the author, each as drafted (*R2's rulings*, below); `@MainThread`'s text rewritten as the profile's flag; Q3, Q10, Q11, Q15, Q16 closed | Of Q11's additions (built 2026-11-28, §2.9.1): an *each* stage hooked by a source, destination or view. The framework annotations R2 keeps as they were are not re-read one by one |
| **R3** | The profile SPI (§2.2, plus `stages()` and `hostType()`), the built-in headless profile, the loader's selection rule (§2.1), the headless profile's table test, the `-host` module. **2026-11-21:** `-model` (§2.10): the model as data, `Graph`'s and `Channels`' rules ported onto it, the portability rules (§2.5), hooks (§2.9), the binding rules (bindings plan §4.1), and the construction plan (`Generator`'s decision half), each refusal shown on a hand-built model (`ModelTest`, 32); `Check` split, with `Profile.rules()` over the model; a table test holding the model's type names against the runtime. **Later on 2026-11-21:** the generator (`Generator`, `GeneratorTest`), and a sample built through a hand-written model whose wiring is held to a golden file, compiled with `-Xlint:all -Werror`, and run on a real `Host` (`-host`'s `GeneratedWiringTest`: a daemon with hooks, a component, a job, `All<T>`, a setting, a session-only recipe, a closeable) . **2026-11-23:** the annotation processor (`RuntimeProcessor`, `Reader`): the sample, annotated, is compiled by `-host`'s build with the processor and generates the same golden wiring as the hand-built model, which then runs; each refusal is shown at its Java element (`RuntimeProcessorTest`, 14); static `@Provides`, named job lanes, `@Daemon(name)`; Q16's spellings drafted as `@Local`, `@Deadline`, `@IdempotencyKey` . **Later on 2026-11-23:** destinations (at start, or a connection per key, reading too when also a `@Source`), a source's `run(request, closer)` and `stop`, `Absences` for a recipe answering null; `-testing` (`Compilation`, `Golden`, `ProfileTableTest`, `Models`), which the processor's, the sample's and the headless table tests now use; `-acceptance`'s greeter, compiled by the processor, run as a JVM program and, with `-Pnative`, as a 15 MB native binary built in 21 s with no reachability config, both by test. **2026-11-29:** bindings B2 built and closed (bindings plan §7.3, §7.4): generation, `@Derive` purity, BQ6's identity opt-in, BQ3's diamond note, and the greeter binding across three parts, JVM and native | Nothing: stamping is R0's, done 2026-11-30 |
| **R4** | `Daemons` (threads, mailboxes in arrival order on atchung's ordered pump, senders, hooks on the daemon's thread, supersession by a newer state message for the key, by a declared stop or by the close, a main-thread daemon, ordered bounded close), named job lanes (`Lanes.jobs(lane)`, `Jobs` overloads), `Lifecycle` (§2.9). **2026-11-23:** Q20's pacing (`Pacing`: the frame gap with its two parks, a batch limit on atchung's new `Pump.drain(max)`, back to back as the opt-out), shown by `DaemonPacingTest` (a lone message at once, a storm a batch a frame, a batch limit in order, a ping-pong paced to the frame and spinning without it); the watchdog's per-daemon timeouts (`stall`, `busy`) and its heartbeat; `@Daemon(frame, batch, stall, busy)`, read by the processor and written into the daemon's declaration; the model refuses a misspelt pace and an unbounded mailbox on a daemon, and reports each loop of topics between daemons, refusing one that nothing paces; `-acceptance`'s greeter grows a journal daemon (a file opened while starting, flushed while stopping) and a listener on a loopback socket built from the journal's own file, and its tests check, on the JVM and as a native binary with empty reachability config, that it starts its daemons, answers on its socket, logs the watchdog's heartbeat, and on Ctrl+C (SIGTERM elsewhere) runs the stopping hooks in reverse order and exits 130 **2026-11-30:** the static analysis past loops (Q20's item 5): a loop's note names what each turn writes, the states its daemons own, derive or send, and by whom; a state written from two threads is found, refused when unkeyed (it holds whichever thread got there last, the binding rules' "never a race" for every state) and a note when keyed (each writer may keep to its own keys). Components on one lane, and parts in modes that never meet, do not race; two bound owners stay the binding rules' to refuse. `ModelTest` (4 more), `RuntimeProcessorTest` (at the second writer) | The SIGTERM run on Linux, which the tests do but this machine cannot. *Deferred* (the author, 2026-11-30): the shared frame clock and staggered frames (Q20's item 1), until a runtime needs one; each daemon has its own clock |
| **R5** | **2026-11-29:** Q12–Q14 ruled (§5.1). R5a by hand: `-link` (`Link`, `Child`, `LinkState`, `ChildExited`), an in-JVM child over the in-VM, `uds` or `tcp` transport, its start in the parent's `started`, its close first in the parent's, `required`; `Host.stop(status)`, `Host.closing`, `Daemons.settle`, `Headless.spawned()`; `LinkTest` (8), the guard seeing the wire in `-link` only (R5a, under R5 below) Q7 ruled D (§5.2). The processor's half: `@Spawn`, `@Local` on a topic, `@Surface` on every generated wiring, `Model.spawns`, `Network.links`, the generated `Link.child` call; `LinkModelTest` (9), `SpawnTest` (4, compiled and run) R5b: `--runtime` dispatch (`Wiring.runtime`, `Headless`), the child process (`in = CHILD_PROCESS`, `ChildReady`, `CloseChild`, closing by itself on a lost link), `restarts`; `ProcessTest` (6), `SpawnTest` run as processes; a native parent and child (`-acceptance-spawn`, `SpawnerNativeTest`) and a child's settings from its parent's command line (`Wiring.settingKeys`) and the placement as a setting (`spawn.<name>.in`) and the outbox (`Outbox`) and the link under loss (`LossTest`, after a fix in elektro-Q's `ReliableTransport`) and the two-runtime harness (`Runtimes`, in `-link`); the child's half of Q7 (`@VexelRuntime(spawned = true)`, `fromParent`, `toParent`). **2026-12-05:** Q22, a counted spawn (`@Spawn(count)`, `spawn.<name>.count`, instances `<name>-<i>` with their own settings by placeholder, a state carried up keyed; §5.4, *Built*) | Ends outside parts stay the hand-written `Link` API's |
| **R6** | **2026-11-30:** split in two and R6a planned as the engine's slice R, its decisions ruled (R6, below). **2026-12-06:** R6a built: the shard's steps on daemons, a server runtime spawning the shard-replica runtime in-JVM or as a child process, one native binary through a kill and three restarts, the engine's suites on daemons (R6, *R6a as built*) | R6b, with the engine's M8 |


#### What building the model decided (2026-11-21), for ruling

The model is built and green, and these choices were made in building it. Each is easy to reverse while no front end
depends on it.

- **Types are names, compared exactly.** The model has no subtyping, since it has no javac: a parameter of
  `ExecutorService` is refused because `ExecutorService` is listed, not because it is an `Executor`. The front end
  says what it means. A Pontif front end has no Java types to resolve anyway.
- **What the model knows of a value type is a `Value` row** (main-thread, shareable, intrabuf, deadline, idempotency
  key). A type with no row is shareable, not main-thread and not portable. Q16's spelling stays the front end's.
- **"Every ask has a deadline" is checked where a daemon makes the ask**: a daemon's `Sender` on a request that a job
  answers. §2.5's table can be read as every request/reply pair in the runtime, which would reach components' asks
  to jobs inside one runtime too. The narrower reading is the one built.
- **A recipe may take a main-thread value when it is `@MainThread` itself.** `Graph` refused it outright (T7.1, no
  application code on the main thread). §2.3's one-direction rule allows it, and the headless profile lets
  application code own the main thread.
- **A read has a writer when a part's bindings own or derive it.** A plain `Sender<Doc>` elsewhere does not count as
  the writer of a bound `Doc`. Whether one may coexist with an `Owned<Doc>` is left open: neither is refused.
- **The model names the runtime's types by string** (`Inbox`, `Sender`, `All`, the refused ones, the default lane),
  as a profile names its host, and `ModelTableTest` holds each string against the class. The default lane was first
  written as `"logic"` rather than `Component.DEFAULT_LANE`, which places a second logic lane and fails at start; the
  generated sample's run found it, and the table test now holds it.
- **The generator returns the source; it does not write it.** Each front end writes it where it writes things (a
  `Filer`, Pontif's output directory). A golden file is then a string comparison.
- **What the generator does not write yet, it refuses by name**: a destination (how it opens, writes and closes is
  not on the model), bound state (bindings plan B2), a view, a source with no reply. A refusal is better than a wiring
  that compiles and silently leaves a part unconnected.
- **Everything a sample part takes can come from `config`**, so the sample's daemon, component and job are built in
  `config`, not `run`. That is §2.4's phase inference working as written: only what takes the host, or something
  built from it, is built in `run`.
- **The processor reads parts and configurations in name order**, not the round's, which is javac's to choose. The
  sample's parts are then built counter, shouter, store: the plan's ties follow that order. `topics()` is sorted too,
  so two front ends meeting the channels in different orders write the same wiring, which the golden test showed.
- **Q16 is spelled, provisionally, as three annotations**: `@Local` on a daemon's parameter, `@Deadline` and
  `@IdempotencyKey` on a record component. An intrabuf record is one annotated `@IntrabufMessage`, read by name.
- **A channel's kind is read from its constant's initializer** (`Topic.state(...)` or `Topic.edge(...)`), as the
  framework's processor read it. A topic from a jar has no initializer to read, so it is taken as an edge: a key
  filter on a state from a library would then be refused wrongly. Reading the kind from the class file needs the
  constant's value, which a processor cannot run. *Since 2026-12-05* (the knowledge engine's slice R, W2, whose step
  daemons hear a keyed state declared in their library): a topic says its kind with `@TopicKind` (`EDGE`, `STATE`,
  `KEYED_STATE`), which a class file keeps; where the initializer is seen too, the two must agree (`TopicKindTest`).
  The same work found a daemon's `@Subscribe(key = ...)` generated to a mailbox of every key, since atchung's `Pump`
  had no key filter. It has one now (`Pump.subscribe(..., keys)`, which never queues another key), and
  `Daemons.mailbox(..., stop, keys)` and the generator pass a daemon's keys (`DaemonsTest`).
- **An entry whose profile is not on the processor path goes unnoticed.** §2.1 wants it named with the missing
  artifact, but naming the GUI's `@VexelApp` in the runtime is what the architecture guards forbid, and they caught
  it. The selection rule (`Profiles.select`) still refuses it when the entry is known; nothing knows it yet.
- **`-testing` depends on `-spi`, not `-processor`** (§3.1 said `-processor`): its harness compiles with whatever
  processors are on the class path, or those a test names. So `-processor`'s own tests use it without a cycle, and a
  profile's tests get its processor with no change here.
- **The acceptance runtime is stopped as an operator stops it** (R4): SIGTERM, or Ctrl+C on Windows, sent by the test.
  On Windows a test helper (`CtrlC`, through the foreign function API) launches the runtime with Ctrl+C enabled, since
  a process started by a build tool or an agent may pass on Ctrl+C disabled, and a terminal does not; it then joins
  the runtime's console and presses Ctrl+C there. The native binary needs `--install-exit-handlers` for its shutdown
  hooks to run on a signal. Its missing `greeter started` line was probe's logging, not native-image: a native
  binary is a release run to probe, whose console shows WARN and above, so the tests pass `-Dlog.console=info`.
- **`@Daemon` names its daemon**: the thread is `vexel-daemon-<name>`, the class's simple name in lower case by
  default, as `@Daemon`'s javadoc says. The first golden wiring used the qualified class name.

#### What building R4 decided (2026-11-23), for ruling

- **The pacing is a record, `Pacing(frame, batch, stall, busy)`**, one shared default per runtime
  (`Daemons.pacing()`, set from `vexelray.daemons.frame`, `.batch`, `.stall`, `.busy`) that each `@Daemon` changes
  per attribute. On `@Daemon` a duration is a string, a whole number and a unit (`"5ms"`, `"2s"`), since an
  annotation cannot hold a `Duration`; `Daemon.BACK_TO_BACK` is `"0"`, `Daemon.MAILBOXES` is `-1`, `Daemon.SHARED`
  (`0`) keeps the shared batch. The processor checks the spelling. Q20 asked for an API that "looks very pro": this
  is the first draft of it.
- **The headless defaults**: a 30 Hz frame (ruled), no batch limit beyond the mailboxes (ruled), a stall of 10 s (the
  lanes' threshold) and busy of 30 s (new). A heartbeat every 60 s (`vexelray.watchdog.heartbeat`), at INFO.
- **Each daemon has its own clock**: its next frame is one frame after its last batch began. Q20 also allows a
  shared clock, staggered or sequential; none is built, since no runtime needs one yet. **Deferred** (the author,
  2026-11-30) until a runtime does.
- **A daemon's busy run is "found work at every frame"**. In a ping-pong one side may find its answer only after its
  own frame and so park on its mailbox each time; the other side is the one reported. One report finds the loop.
- **A stall is a batch that runs too long**, measured from its first delivery, not from the drain, so a daemon parked
  on an empty mailbox is never a stall. Both are reported as `Stalled` lanes named `daemon <name>` and
  `daemon <name> (busy every frame)`, and the headless host logs each at WARN.
- **"Unbounded" is a capacity below zero or `Integer.MAX_VALUE`**, since `@Subscribe` has no unbounded spelling;
  zero is still the default (64).
- **Loops between daemons are said as notes**, once per loop (the shortest through its first daemon), and refused only
  when every daemon on the loop runs back to back. Only a daemon's `Sender` and another daemon's mailbox make an edge:
  components, jobs and sources are not in the loop yet.
- **`Pump.drain(max)` is an ordered pump's only**: a plain pump drains mailbox by mailbox, and a limit there would
  starve the later mailboxes. What a limited drain leaves is the next drain's, first, and still counts for
  `hasQueued`. tactroller's suite passes on it.

#### R2's rulings (the author, 2026-11-28)

Each draft was put to the author beside its alternatives. Each was ruled as drafted, and two of Q11's open points
were ruled in besides.

- **`@Daemon`'s pacing is spelled as drafted**: a duration is a string, a whole number and a unit (`"5ms"`, `"2s"`),
  checked by the processor; `BACK_TO_BACK`, `SHARED` and `MAILBOXES` stay. The alternatives were two members per
  duration (a number and a `TimeUnit`) and the frame as a rate in hertz.
- **`Superseded`** and **`@Job(lane)`**: as drafted.
- **Q10, the headless entry: `@VexelRuntime`**, an annotation of its own carrying `@VexelApp`'s `name`,
  `formerNames` and `starters`, not identity members on a `@Configuration`.
- **Q11, lifecycle hooks**: the three stages and their names (`started`, `stopping`, `stopped`; `@Started`,
  `@Stopping`, `@Stopped`) as drafted, and two additions ruled in:
  - **a profile's stage may carry a payload**, such as a `window-opened` hook taking the window's key. The built-in
    three stay without one.
  - **a daemon may wait for another's *started*** before its first delivery, so construction order is not the only
    start order.

  Neither addition is built. Their spelling is the next API work.
- **Q16, the portability rules: annotations**, as drafted: `@Local` on a daemon's parameter, `@Deadline` and
  `@IdempotencyKey` on a record component, not record types the runtime defines.
- **Q3, `@View.window()`: a GUI annotation** beside `@View` (such as `@InWindow("tools")`), the GUI profile's. The
  runtime's `@View` names no place.
- **Q15: separate kinds.** Component, job, source, destination, view and daemon stay kinds of their own, one class
  one kind. Reading the others as daemons can come later without touching application code.
- **§3.3, run modes: option (a)**, `@OnMode(String[])` checked against `Profile.modes()`.
- **`@MainThread`: the shape §2.3 proposed.** Where the profile lets application code own the main thread, at most
  one daemon is `@MainThread`, the host runs its mailbox on the main thread, and it is never portable. The
  one-direction rule stays, and the GUI profile keeps refusing it in application code (T7.1).

### 4.1 Building `vexelray-runtime`

The order is **copy, design, build**. What already works is copied in first, so the new repository starts with
tested code. The API is then designed on a clean desk, with nothing to stay compatible with. Then the new parts
(profiles, daemons, links) are built against that API. `vexelray-framework` and its applications are untouched
throughout, so they keep building at every step by construction.

**The runtime's bar**, kept green from R0 on:

1. `mvn verify` in `vexelray-runtime`, on `develop`.
2. **Native from day one:** `-Pnative verify` builds the acceptance binary with **empty** reachability config,
   from R0's trivial runtime to R5's linked ones.
3. The architecture guards (§3.1) are green, and each was *demonstrated red* when it was written.
4. Nothing in `vexelray-framework` or its consumers changed. A diff of their trees across the milestone is empty,
   but for additive entries that change no consumer's build, as R0's own: the runtime in `vexelray-bom` and in
   `bootstrap.sh` (§4.0, R0).

#### R0: Skeleton

- **Deliverable:** the repository, on `develop`, with the modules of §3.1 (empty where empty), the parent POM,
  `vexelray-build` stamping, a `vexelray-bom` entry, `bootstrap.sh`/`tools` aware of the new sibling, and the
  architecture guards. A trivial native build: a main that starts and exits.
- **Acceptance:** the bar. Each guard reports a planted violation.

#### R1: Copy what translates verbatim

- **Deliverable:** the R rows of §1.2–§1.4, copied and repackaged under `dev.vexelray.runtime`, with their tests.
  - In `-core`: `Lanes`, `Watchdog`, `MainThreadBeat`, `Timer`, `Disposer`, `Stalled`, `Logic`, `Crew`,
    `Inboxes` (without the close hearers), `Jobs`, `Sources`, `Destinations`, `Senders`, `Absences`, `Faults`,
    `Heard`, `UncleanExits`, `Ask`/`Answer`.
  - In `-processor`, as internal code with no public API yet: `Graph`, `Declarations`, `Channels`, `Topics`,
    `Mirrors`, `Report`, `Unresolved`, `RecordWithers`, `BuildBill`, and `StepCheck`'s and `Shareable`'s generic
    halves.
  - What carries a GUI constant (§1.4's R/split rows) has it cut out on the way in, not abstracted.
  - Each copied file's header names the `vexelray-framework` commit it came from, and `docs/copied.md` lists
    them. The later migration (§4.2) then has a diff to start from, and a fix made in the framework meanwhile is
    found, not lost.
- **Acceptance:** the bar, and the copied tests pass. Their processor tests read their vocabulary from a
  throwaway test-only copy of today's annotations until R2 replaces it.

#### R2: Design the API, clean slate

- **Deliverable:** `dev.vexelray.runtime.api`, designed fresh, with today's `-api` as a reference and not a
  constraint. It is written as a design document plus javadoc'd declarations, and ruled by the author before any
  processor code is written against it. In scope:
  - `@Daemon` as the unit (§2.4).
  - The headless entry (Q10).
  - The lifecycle hooks (Q11).
  - The portability markers (§2.5, Q16).
  - Run modes (§3.3).
  - A daemon's pacing (Q20): its frame clock (own or shared, staggered or sequential), batch limit, and watchdog
    timeouts, set per daemon or from one shared default.
  - `@View` without the window (§2.3, Q3).
  - `@MainThread` with the profile flag.
  - Where `@Component` and `@Job` stand beside the daemon (Q15).
  - What every surviving annotation from `vexelray-framework-api` becomes, if anything: `@Configuration`,
    `@Provides`, `@Default`, `@ConditionalOnType`, `All`, `@Setting`, `@Withers`, `@Subscribe`, `@Hears`,
    `@Publishes`, `@Job`, `@Source`, `@Destination`, `Closer`, `@OnMode`, `@Stability`.

  Each annotation's page states what it promises and whether the processor checks it, as `-api`'s package-info
  does today.
- **Acceptance:** the author's ruling, recorded in the design document. The declarations compile, and the
  `@Stability` level of each is stated. Source compatibility with `dev.vexelray.framework.api` is not required,
  but closeness is the default (see the top of this document): a name or shape that carries over needs no
  reason, and one that changes has its reason in the design document and in `docs/copied.md`.

#### R3: The processor, the profile SPI, the headless runtime

- **Deliverable, model first** (§2.10):
  - `-model`: the wiring model, its checks (the copied `Graph` and `Channels` logic, moved off `Element`s), the
    portability rules (§2.5), and the generator. `Generator` is rewritten here (it is where the old shape is most
    baked in) against the model, before any front end exists.
  - `Check` split into a model check and a javac body check.
  - Then the annotation processor as the first front end, against R2's API: declarations → model, plus the
    Java-body checks.
  - The built-in headless profile and `-host`.
  - `-testing`'s compile harness, golden-wiring assertion and a model builder for tests.
- **Acceptance:**
  - **The sample runs.** A headless sample with providers, `@Setting`, `All<T>`, `@OnMode`, a component and a job
    runs as a JVM program and as a native binary. Its generated wiring is checked in as a golden file.
  - **The model is the contract.** The same sample built through a hand-written model, with no annotations and no
    javac, generates the identical golden wiring.
  - **Refusals live on the model.** Each portability violation of §2.5 is refused on a hand-built model, so the
    refusal is the model's and not the annotation reader's. The annotation processor's tests show it surfaces
    each one at the right Java element.

#### R4: Daemons

- **Deliverable:**
  - `@Daemon` as the runtime's unit, with components.md §14's mechanics: atchung's ordered `Pump` and the per-key
    question (in atchung, additively, checked against tactroller's suite), `Superseded`, `Daemons` in `-core`,
    named job lanes, the processor's checks and graph node, and `DaemonsTest`.
  - The lifecycle hooks, and a `@MainThread` daemon on the host's main thread.
  - The frame gap (Q20): a message arriving while a batch runs waits for the next frame, a limit on deliveries
    per batch (with atchung's `Pump.drain` taking a maximum), and the `@Daemon` opt-out. `DaemonsTest` shows a lone message handled at once, a storm batched a frame at a time, and two
    daemons answering each other forever paced to the frame. The watchdog's per-daemon timeouts. The processor
    refuses an unbounded mailbox on a daemon, and reports the cycles of topics between daemons as the first
    static check over the message network.
  - The acceptance sample grows to two daemons, one opening a file in its started hook and flushing it while
    stopping, and one bound to a loopback socket that takes what the first is built from.
- **Acceptance:** `mvn -Pnative verify` produces a binary with empty reachability config. It starts its daemons in
  order, answers on its socket, logs the watchdog's heartbeat, and runs the stopping hooks in reverse order on
  SIGTERM (and Ctrl+C on Windows), all checked by the test, not by eye.

#### R5: Runtimes spawning runtimes

- **Deliverable:** `-link`. A parent spawns a child by its wiring class, and their buses are bridged by
  `ElektroBridge` over the in-VM transport, and over `uds`/`tcp` for a child process (per Q12). The child's
  failure reaches its parent (per Q14). `-testing` gains the two-runtime harness (built in `-link` instead, as
  `Runtimes`: see *The two-runtime harness* below).
- **Acceptance:**
  - **One conversation, every transport.** The same conversation test between R4's daemons passes in one
    runtime, in two runtimes in one JVM over the in-VM transport, and in two processes over `uds` and `tcp`
    loopback.
  - **Robust under loss.** It passes again under `SimTransport` loss and reordering, where idempotency keys and
    deadlines (§2.5) keep it correct.
  - **Native.** A native parent spawns a native child (per Q13 if they are one binary), with empty reachability
    config.
  - **Failure is not silent.** Killing the child is reported to the parent as Q14 settles, never as silence.
  - **The fast path stays clean.** The architecture guard shows no elektro-Q name outside `-link`.

##### R5a: the in-JVM spawn, built by hand (2026-11-29)

Built after Q12–Q14 were ruled (§5.1), as B0 was: the runtime half first, driven by hand-written wirings, with the
model and the processor next.

- **`-link`**, the only module naming the wire: `Link.child(host, name, wiring)` declares a child, with its command
  line, its transport (`LOCAL`, `UDS` or `TCP` on loopback), whether it is `required` (true unless set), and what the
  link carries, by hand and per direction (`down`: published in the parent, heard in the child; `up`: the reverse),
  each topic with its intrabuf codec. A topic crosses one way; listing it both ways is refused. Deriving the list
  from what each runtime publishes and hears is Q7, ruled D (§5.2) and not built yet.
- **The child's life** (`Child`). It starts in the parent's `started` stage as a hook of its own (`link:<name>`): the
  parent's end of the link opens, the child is built on `vexel-runtime-<name>` by `Headless.host().spawned()`, its
  bus bridged once built (so what it sends while starting crosses), started, and waited for until it runs and the
  link is connected, at most 30 s. A required child that does not start fails the parent's `started`, so the parent
  exits with `START_FAILED`. The link's state is `LinkState` (keyed by child: `connected`, `disconnected`, `lost`,
  `lost` final) on the parent's bus, and the end of each run is `ChildExited` (status, and whether the parent's close
  ended it). A required child that ends by itself closes its parent in order, with the child's status or `Link.LOST`
  (69) for a clean end; one not required is only reported.
- **The parent's close reaches the child first.** `Host.closing(hook)` runs before the daemons are superseded: the
  link stops each child and waits for it, then `Daemons.settle` has each open daemon deliver what is queued for it,
  so the parent's daemons hear the child's last messages before their own `stopping`. `LinkTest` holds the order:
  the child's `stopping`, the parent's daemon hearing the exit, then the parent's `stopping`.
- **What the host gained.** `Host.stop()` and `stop(status, why)` (the first non-zero status asked for is the exit
  status; `Headless` returns it), `Host.closing`, `Daemons.settle`, and `Headless.spawned()` (no `Faults` install, no
  signal hook, no exit) with `Headless.at(point, call)`.
- **Shown by** `LinkTest` (8): one conversation over each transport, answered on the child's daemon, in order; the
  parent's close; a required child ending itself (the parent exits 69); one not required (reported, the parent goes
  on); a required child failing to start (the parent's start fails); one not required failing to start; a topic
  carried both ways refused. Run twelve times in a row green, after one race was found and fixed: the transport's
  own report of the closed socket could arrive after `lost`. `GuardsTest` now sees the wire in `-link` and only there.
- **Not built by R5a:** `@Spawn` and the processor's half (built since, below); `--runtime` (Q13) and the child process with its restart policy (R5b); `SimTransport`
  under loss; an outbox (nothing is held while a link is down); the native parent and child; `-testing`'s two-runtime
  harness, which `LinkTest`'s `ParentWiring` is the first draft of.

**R5's processor half: `@Spawn`, with Q7's rule** (2026-11-29). What R5a wrote by hand, the processor now writes:

- **The annotation** (`-api`). `@Spawn(runtime = Worker.class)` on a runtime's entry, repeatable, with `name`
  (default: the child's runtime name), `required` (default true) and `over` (`LOCAL`, `UDS`, `TCP`). `in` and a
  restart policy wait for R5b. `@Local` now also goes on a `Topic` constant, which keeps it off every link.
- **The surface.** Every generated wiring is now `public` and carries `@Surface(sends, hears, spawns)`: what its
  parts send (a `Sender<T>`, a job's reply, a bound state it writes) and hear (a mailbox, `@Hears`, a job's request
  or stop, a bound state it reads), less `@Local` topics. A parent's processor reads the child's from the class
  file, so the child is compiled first, in its own compilation, as Q9 and Q13 have it. The golden wiring changed by
  exactly this.
- **The model.** `Model.spawns()`, each a `Model.Spawn` with the child's `Surface` and the intrabuf codec of each
  payload on it (`<Outer>_<Record>Intrabuf.CODEC`, the intrabuf processor's naming). `Surface.of(model)` is one
  runtime's own, `carried(to)` what crosses to another.
- **The checks** (`Network.links`), at the `@Spawn`: a state written on both sides of a link that carries it; an edge
  that would cross both ways (with the fix: split it, or `@Local`); a crossing payload that is not an intrabuf record;
  two spawns of one name. Notes: what each link carries, down and up; a required link that carries nothing; a topic
  a link does not relay (between this runtime and a grandchild, the middle neither hearing nor sending it). A job's
  reply a child hears, a read a child writes and a derivation a child reads now count here.
- **The Reader** reads `@Spawn` and its container, refuses a spawn of a class that is not a `@VexelRuntime`, a child
  with no generated wiring (or one without `@Surface`) on the class path, and a spawn with `-link` missing.
- **The Generator** writes each spawn as `Link.child(...).over(...).required(...).down(...).up(...).spawn()` at the
  **start** of the first phase. Found by the run test: written last, the link's started hook ran after the parent's
  daemons' own, and an `@Started` that sends to the child sent before the link existed, into nothing.
- **Shown by** `LinkModelTest` (9, on hand-built models) and `SpawnTest` (4, in `-link`): a child compiled with the
  processors, its parent compiled against its classes, the parent's generated wiring loaded and run. The parent's
  daemon asks in its `@Started`, the child's daemon answers on its own thread, three times in order; a `@Local` topic
  both use stays in each. `Compilation.classpath(...)` (in `-testing`) is what lets one compilation see another's
  classes. The native greeter still builds and passes.
- **Still open, from Q7** (since closed, *The child's half of Q7* below): the child's half of "counts across the
  link". A child is compiled before it knows its parent, so a child whose job answers only its parent, or that reads a
  state only its parent owns, was refused in its own compilation. Ends outside parts (a profile publishing on the bus)
  stay the hand-written `Link` API's.
  A spawned child's settings: built since (R5b, *A child's settings*): a parent passes each child the keys it
  declares from the parent's own command line.

**R5b: the child process, and `--runtime`** (2026-11-29). Q12's second half and Q13, as ruled:

- **One binary, several runtimes** (Q13). `Wiring.runtime(name)` answers for the runtime of that name, itself by
  default; `runtimes()` lists them. `Headless.launch` takes `--runtime=<name>` off the command line and runs what the
  wiring answers, or prints the binary's runtimes and exits `USAGE` (2). A generated wiring that spawns describes each
  link once, as a factory (`link0()`), and answers for each child with `Link.runtime(name, link0(), ...)`, following
  each child's own wiring for its spawns, so the dispatch is plain calls and native reachability stays empty.
- **The child process** (`@Spawn(in = CHILD_PROCESS, over = UDS | TCP)`, `Link.Spawn.in(...)`). It is the parent's
  own executable: in a native image, the image (`ProcessHandle`); on a JVM, this JVM's `java` with its class path and
  the binary's entry class, which the generated factory names and a child passes on (`VEXEL_MAIN`), so a tree of
  runtimes is one binary. It is run with `--runtime=<name>` and the link's address in `VEXEL_LINK`
  (`uds:<path>` or `tcp:<host>:<port>`). There, the dispatch returns `Spawn.attached()`: the child's wiring, linked
  back in `config`, before anything is built. With no address it runs unlinked, as a runtime run by hand.
- **Its life on the link.** Two messages of the link's own: `ChildReady` up, last in the child's `started`, which is
  what the parent's `started` waits for (with the connection, at most `START_BOUND`); and `CloseChild` down when the
  parent closes, so the child closes in order with status 0. The parent waits `CLOSE_BOUND` (15 s), then ends it. A
  child whose link drops without being asked (its parent killed) closes in order by itself with `LOST` (69): it does
  not wait to be orphaned.
- **Restarts** (Q14's policy). `@Spawn(restarts = n)`, `restartOnFailure(n)`: a child process that ends non-zero
  while running is started again, after 250 ms doubling to 5 s, while it has restarts left; each end is a
  `ChildExited` and `LinkState` goes back to `connected` on the new process. A start that fails is not restarted. Lost
  for good, a required child closes its parent with its status, as in R5a. An in-JVM child is not restarted.
- **Refused**: a child process over the in-VM transport, and restarts on an in-JVM child, by the model at the
  `@Spawn` and by `Link.Spawn.spawn` for a hand-written one.
- **Its output** comes through the parent's own `System.out` and `System.err`, each line marked `[<name>]`, not by
  inheriting the parent's file handles. Found by the tests: an inherited handle is what a test runner (surefire's
  forked JVM) uses for its own channel.
- **Shown by** `ProcessTest` (6, hand-written, from `ProcessMain`): a conversation over `uds` and `tcp` answered in
  the child's process, its close asked and orderly (status 0); a failed child restarted (a new pid, answering) and,
  out of restarts, closing its required parent with its status; a dropped link ending the child by itself (69); a
  failed start failing the parent's and not restarted; the two refusals. `SpawnTest` gains a generated parent run as
  an application from its own `main`: `--runtime=shard` refused naming `[parent, worker]`; the worker started from
  the parent's binary, answering from its own pid; the parent killed outright, and the worker closing by itself.
  `HeadlessTest` shows the dispatch. The `-link` suite ran five times in a row green; the native greeter still
  passes.
- **Found on the way:** while the child side registered no control messages, a child's unknown message took the test
  JVM down, from somewhere below the link. Parent and child are one build by construction, so their registries agree,
  and both now register the link's own messages whatever placement each was described with. Whether an unknown wire
  type should be fatal is elektro-Q's question, and worth asking.
- **Not built yet:** nothing of R5's deliverable. (A child's settings, the placement as a setting, the outbox, the
  link under loss and the two-runtime harness: built since, below.)

**A native parent and child** (2026-11-29). `vexelray-runtime-acceptance-spawn`: `Spawner`, an application that spawns
the greeter (`@Spawn(runtime = Greeter.class, in = CHILD_PROCESS, over = UDS)`), compiled in its own module against the
acceptance jar, so the two runtimes are two compilations and one binary. Its `Feeder` daemon sends the greeter's
journal two `Line`s once started and prints the `Progress` that comes back; the processor says the link carries "down
Line, and up Progress", with nothing listed by hand.

- **Shown by** `SpawnerTest` (a JVM program) and `SpawnerNativeTest` (`-Pnative`, empty reachability config, built
  in 22 s): the greeter started as a child process of the spawner, `spawner heard [2 lines]`, the greeter's own output
  marked `[greeter]`, and on Ctrl+C both closed in order, the journal flushed with what crossed. Run by hand, the native
  child is `spawner.exe --runtime=greeter`, and killed outright, the parent leaves no child behind. The greeter's
  native test still passes.
- **Found on the way:**
  - A state topic read from a jar was taken for an edge (R1's note: a class file has no initializer to read), so a
    parent hearing the greeter's `Progress` was refused for an edge with no key. A `@Bindable` payload is always a
    state, so the Reader now takes its topic as one when there is no source.
  - The acceptance module never ran the intrabuf processor, so its records had no codecs, and the parent's generated
    wiring named classes that did not exist. It runs it now, and the model refuses at the `@Spawn` a crossing record
    whose codec is not on the class path, saying where to add the processor (`SpawnTest`, 6).
  - The acceptance module publishes its test jar, so the spawner's tests use its `Running` and `CtrlC`; `Running` takes
    a working directory, which a child process inherits, and lists what runs under it.

**A child's settings** (2026-11-29). A spawned runtime's settings come from its parent's command line, by the key the
child declares. Setting keys are named for their runtime (`greeter.journal`), so no prefix or mapping is needed:

- **The parent accepts them.** `Wiring.settingKeys()` is a runtime's own keys by default; a generated wiring that
  spawns adds each child's (`Link.settingKeys(super.settingKeys(), link0(), ...)`, its own spawns' included), and
  `Headless` parses the command line and prints the usage against it. A key no runtime of the binary declares is
  still refused by name.
- **Each child is passed its own.** The parent's overrides whose key the child's wiring declares, sorted, become the
  child's command line (in the JVM, or after `--runtime` for a process), then the spawn's own `args`, which win. A
  child process's dispatched wiring (`Attached`) declares what its wiring does, so a child passes its children theirs.
- **Not passed:** `-D` properties and the stored settings in the parent's home. A child reads its own home's, by its
  own name; a child process on a JVM is started without the parent's `-D`s.
- **Shown by** `ProcessTest` (8): `--worker.factor=7` on the parent reaching the worker in the JVM and as a process, a
  spawn's own `args` winning, and a misspelt key refused; `SpawnerTest` and `SpawnerNativeTest`: the spawner's
  `--greeter.journal=<file>` is the journal the greeter child writes and flushes.

**The placement as a setting** (2026-11-29, Q12's proposal). Where a spawn compiles a child to run is a default:
`spawn.<name>.in`, `same` or `child` (`same_process` and `child_process` also read), on the parent's command line or as
`-D`, moves it when the parent spawns it (`Link.Spawn.spawn`). `Link.settingKeys` declares the key for each child, so
the parent's command line takes it, and a child passes on its own children's.

- **Moved out** over the in-VM transport, a child runs over `uds`; its entry class is known, since the generated
  factory now names it whatever the placement. **Moved in**, it runs over the in-VM transport, and its restarts do not
  apply (said as a warning). Any other value fails the parent's build, naming the setting and the two values.
- **Shown by** `ProcessTest` (9): an in-JVM worker moved out (a process of its own, over `uds`), a child process moved
  in (no process, over the in-VM transport, restarts dropped), and a wrong value refused; `SpawnerTest` and
  `SpawnerNativeTest` (2 each): `--spawn.greeter.in=same` runs the greeter in the spawner's own process, its output
  unmarked, no process under the spawner, and both closed in order on Ctrl+C with the journal flushed.
- **Not here:** the transport as a setting (`spawn.<name>.over`). Moving a runtime to another machine is the clusters
  plan's, by manifest.

**The outbox, and the link under loss** (2026-11-30). The clusters plan's §4.2, for a spawned child process:

- **The outbox** (`Outbox`, `Link.Spawn.outbox(n)`, 256 unless set). What the parent publishes on a topic carried down
  to a child process goes through it: sent while the child is ready, held while it is not (between a failure and its
  restart, or before its first `ChildReady`), and sent in publish order once the restarted child says it is ready. A
  state is held latest per key, at the place of its latest publish, so it never overflows; an edge queues to the
  capacity, past which the newest is refused, counted and warned of once. A link lost for good drops what it holds,
  with a warning naming the count. An in-JVM link is never down, and does not use one; a child process's own sends
  need none, since a child whose link drops closes.
- **Not covered:** a message on the wire when the child dies is lost with the child, which held its state anyway; an
  ack across the link, and a resend of what was in flight, would need the link's own acknowledgements. The capacity
  is not yet on `@Spawn` (the clusters plan's `@Link(outbox = 256)` is the spelling to settle).
- **Under loss** (R5's "robust under loss"). A link can be run over elektro-Q's reliable layer (`ReliableTransport`) on
  its network simulator (`SimTransport`) through a package-private hook (`Link.Spawn.wrapped`), and `LossTest` does:
  50 pings at 25% loss, 5% doubled, 15 ± 10 ms each way, all answered once and in order, the simulator's own counts
  showing frames really dropped and doubled. It first stalled for good after some answers, or before any. Narrowed:
  latency alone passed; jitter alone, no frame lost, stalled; elektro-Q alone (no runtime code) stalled in 11 seeds of
  12. The cause was in elektro-Q, and is **fixed there** (atchung `eab9c31`, 2026-11-30): `DefaultConduit` sends its
  hello the moment a peer connects, which over `ReliableTransport` is when the server takes the client's `CONNECT`, so
  the hello leaves with the `ACCEPT` and can reach the client first. The client dropped it as data to a session not
  established, but had already acknowledged the packet, so the server retired it and the ordered channel waited for it
  for ever. Now data from the server stands for a late `ACCEPT`, and a dropped packet is not acknowledged
  (`ReliableEndpoint.process(datagram, received)`); elektro-Q's own tests cover both. After it, the same experiment
  stalled in 0 seeds of 12, and the `-link` suite ran five times in a row green with `LossTest` enabled.
- **Shown by** `OutboxTest` (2: coalescing, order, capacity, discard) and `LossTest`'s outbox case: a child process
  failed and restarted while the parent sends three pings into an outbox of 2, two held and one refused, then both
  answered, in order, by the restarted process. The spawner's `Line`s, native and on a JVM, now go through the outbox.

**The two-runtime harness** (2026-11-30). `Runtimes`: a runtime and its children run in a test as an application runs
them, and what reaches the parent waited for by what it says, not by sleeping.

```java
try (Runtimes.Running app = Runtimes.of(new ParentWiring()).hearing(Pong.TOPIC).launch("--worker.factor=7")) {
    app.publish(Ping.TOPIC, new Ping("p1", 1));
    Pong pong = app.await(Pong.TOPIC, p -> p.n() == 7, Duration.ofSeconds(10));
    assertEquals(List.of(LinkState.CONNECTED), app.states("worker"));
    assertEquals(0, app.stop());
}
```

- **What it does.** It launches the runtime as `Headless.host().spawned()` does, on a thread of its own, and returns
  once it runs, its children started, or once it has ended trying (`started()` false, with its status). It records the
  parent's bus from before the start, on each topic named, and always `LinkState` and `ChildExited`: `heard(topic)`,
  `await(topic, wanted, within)`, `await(topic, count, within)`, `states(link)`, `exits()`, `awaitExit(link, within)`.
  `stop()` closes it in order and returns its status, `status(within)` waits for it to end by itself, and `close()`
  stops whatever a test left running, child processes included.
- **Where it lives: `-link`, not `-testing`** (as §4.1's R5 said). `-link`'s tests use `-testing`'s `Compilation`, so
  `-testing` cannot depend on `-link`: Maven refuses the cycle. It is plain Java, no test framework, so a wait that
  runs out throws an `AssertionError` saying what was heard; a runtime that spawns nothing never loads it.
- **Shown by** `RuntimesTest` (2: a failed wait's message, an unheard topic refused, a close stopping a child process
  first), and by `ProcessTest` and `LossTest`, rewritten on it: their parent is now only its spawn, with no daemon to
  record answers, no launch thread and no polling loop. The `-link` suite (29) ran three times in a row green.

**The child's half of Q7** (2026-11-30). A child is compiled before any parent, so it cannot see what a parent
provides. Rather than relax the checks for every child (a runtime that also runs alone would lose its errors) or have
it list its parent's topics by hand (what Q7 ruled against), a runtime that runs only as a spawned one says so, and the
check moves to where it can be decided:

- **`@VexelRuntime(spawned = true)`** (draft spelling). In its own compilation, a `Live<T>` nothing in it (or below it)
  owns, and a job's reply nothing in it hears, are notes, not errors, and its wiring's `@Surface` carries them as
  `fromParent` and `toParent`. Another runtime is still refused, and the error now names the way out.
- **At every `@Spawn` of it**, the parent's compilation holds it to them: a state in `fromParent` that nothing in the
  parent writes, or a reply in `toParent` that nothing in it hears, is an error at the `@Spawn` saying which and where
  to put it. With them met, they cross the link as anything else does (Q7's rule).
- **Shown by** `LinkModelTest` (12: the notes and surface of a spawned-only model, the error with its hint, a parent
  refused and then accepted) and `SpawnTest` (7): a `watcher` whose daemon reads `Mode`, refused alone, noted when
  spawned only, its parent refused with no owner and, with a daemon owning `Mode`, run through the harness, the
  parent's write reaching the child's `@Changed` on its own daemon.

#### R6: The knowledge engine adopts it

- **Deliverable:** in `vexelray-knowledge-engine`, the node roles of §2.7 as headless runtimes of portable
  daemons, wired by the processor. `knowledge-server` spawns its runtimes and `knowledge-embedded` is a runtime
  spawned in its host's JVM. The index registry is `All<IndexPlugin>`. The engine has no profile of its own.
- **Acceptance:**
  - The knowledge engine's own M0 native check (its architecture.md §0) is green with the runtime in it.
  - A three-node cluster on loopback, three replica runtimes and a gateway, passes the engine's first replication
    test.
  - An architecture test there shows that only the deployables and the daemon modules depend on
    `vexelray-runtime-core`, not `knowledge-api`.

**R6 in two halves, ruled** (the author, 2026-11-30, the engine's slice R decision R-1):

- **R6a, the engine's slice R**
  ([slice-R-runtime.md](../../../vexelray-knowledge-engine/docs/plans/slice-R-runtime.md)): the shard's four steps
  on daemons, woken and never polling; a shard-replica runtime spawned by a server runtime in-JVM or as a child
  process, chosen by `spawn.shard.in`; one native binary for both, through a kill and a restart; the engine's suites
  passing on daemons through `Runtimes`. Its acceptance replaces the first and third bullets above, and is the slice's
  own §1.
- **R6b, with the engine's M8** (replication): the three-node cluster on loopback and its first replication test, the
  second bullet above. `knowledge-embedded` as an application's client over the in-VM transport comes with the
  engine's M7 wire protocol, between the two.

What slice R found the runtime lacks is in its §5: a long step needs `busy` set (nothing to build), a spawn count
chosen at launch (Q22, below), and Q9's shape, which slice R is the first real use of.

**R6a as built** (the engine's slice R, W0 to W5, 2026-12-04 to 2026-12-05; its plan's §10 has each step):

- **The shard's steps on daemons.** Five, since the engine's slice 4 added a vector step: a daemon each, in the
  engine's `knowledge-shard-runtime`, parked until a keyed `Wake` state for its step arrives, and woken again by itself
  for the next frame while its step reports more work. Two also take a `Timer` tick. An idle shard calls no step,
  counted by test. The shard is opened in a provider, so a failed recovery fails the start (status 70), and closed
  after the daemons stop.
- **Q20's pacing, measured.** The sequencer's frame is 100 µs. A lone commit's median is within 0.08 ms of the
  engine's polling test driver, and a 16-thread storm runs at 92–120% of its throughput. At 1 ms, a commit cost
  0.13–0.32 ms more and a storm lost up to a quarter. The engine's plan has the table. The opt-out to back to back was
  not needed. **Corrected 2026-12-24** (the engine's slice 7, W10): a frame below a millisecond was never kept, as
  `Object.wait` rounds it up to one and Windows may add another. Such a frame is now waited for awake. A lone commit
  went from 1.7 to 1.0 ms, and one at three replicas, which passes three such daemons, from 4.9 to 1.7 ms.
- **Spawning, as R5 built it.** The server runtime spawns the shard-replica runtime with
  `@Spawn(in = CHILD_PROCESS, over = UDS, restarts = 3)`, overridden by `spawn.shard.in=same`. Its `ShardStatus`
  state crosses the link up, and its settings come down from the server's command line. The engine's acceptance
  binary builds natively with empty reachability config. Its kill test kills the child three times mid-workload. Each
  time the parent reports the link lost, restarts the child, and hears its status again. The child's output is
  relayed `[shard]`-prefixed, and every acknowledged row survives.
- **`Runtimes` as a test host.** The engine's slice 1–4 suites (104 tests) run a second time with each engine they
  open hosted by a runtime launched through `Runtimes`. The suite's in-memory `FileIO` and settings are handed over
  in the JVM.
- **Found and fixed in the runtime and atchung on the way,** as the author ruled (fix it there, not around it):
  - A state topic from a library was read as an edge, because a class file does not keep a topic's initializer.
    Fixed with `@TopicKind` on the constant, which the runtime's own `LinkState` now carries too.
  - A daemon's `@Subscribe(key = ...)` was generated to nothing. Fixed by `Pump.subscribe(..., keys)` in atchung, and
    by `Daemons.mailbox` with keys.
  - Q22's counted spawn was built (§5.4).
- **Found in the engine, worth knowing here:** an annotation processor that claims `*` and returns `true` hides every
  annotation from the runtime's and intrabuf's processors in the same compilation, with no error until a parent
  misses its child's wiring. The engine's own processor did this. It now claims nothing.
- **Not in R6a:** the three-node cluster (R6b); `knowledge-embedded` as an application's client (the engine's M7);
  the diagnostics link (waits on the `vexelray-gui-automation` split).

The knowledge engine is the runtime's first real user. It can start as early as R3 (headless, no daemons yet) if
its own milestones want it, since nothing in the runtime depends on it.

### 4.2 Later, and separately: `vexelray-framework` onto the runtime

**Done, 2026-12-08:** [`vexelray-framework/docs/plans/runtime-migration.md`](../../../vexelray-framework/docs/plans/runtime-migration.md),
planned 2026-12-05 and carried out in M0–M6. The framework is the runtime's GUI profile: its generic half, the
annotations, the operational half and automation's windowless half are this repository's, and its processor is this
one's with `GuiProfile`. Every consumer moved by its imports with its tests passing; the bar below held, golden wirings
(M3, only named differences) and native (M5: MainFrame, the generated project and the component witness, none with
hand-written config). [copied.md](../copied.md) is closed. What follows is what that plan inherited.

Not planned here, on purpose. It gets its own plan once R2's API is ruled and R4 has shown daemons work, so that
the migration is designed against a finished API and not alongside one. What that plan inherits from this one:

- **The target**, §3.2. The GUI profile implements §2.2's SPI: today's `Framework` table becomes its roots,
  hand-backs and refusals, and `SpiBoundary`, `TechniqueCalls` and `StepCheck`'s draw rules become its checks.
  `vexelray-framework-processor` stays as an artifact that pulls in the runtime's processor and the GUI profile,
  so applications' processor paths don't change.
- **The bar it should hold itself to**, found while writing this plan:
  - **Golden wirings.** Capture every consumer's generated `*Wiring.java` and bus graph before starting, and
    allow only diffs the plan names.
  - **Every consumer compiles.** That is every POM naming `vexelray-framework-processor`, which on 2026-11-17 was
    `mainframe`, `calculator-vexel-demo`, `text-editor-vexel-demo`, `vexelray-scheduler`, `vexelray-inspector`,
    `vexelray-mini`, `vexplore`, `Pix`, `phasearray`, `vexelray-game-engine`, `vexelray-codec`/`-feeds`,
    `vexelray-maistro`, `vex-4mat` and `vexelray-sim-*-demo`.
  - **Native unchanged.** The acceptance application and one consumer still build native with no hand-written
    config.
- **The copies to reconcile.** `docs/copied.md` (R1) says which framework commit each runtime file came from, so
  the migration starts by diffing forward and porting anything fixed in the framework since.
- **Imports, not semantics, where possible.** Where R2 kept an annotation's meaning, the consumer change is an
  import rewrite. Where it didn't, the migration plan has to say what each application writes instead.

---

## 5. Open questions

- **Q1: What is `@Daemon`? Closed.** [components.md](../../../vexelray-framework/docs/components.md) §14 (ruled 2026-11-12) for its mechanics,
  and the author's ruling of 2026-11-17 for its standing: the runtime's basic unit, fixed at compile time, not a
  framework component kind (§2.4). §14's text should say its framing as a component kind is superseded, which is
  an edit to components.md and not part of this plan.
- **Q2: May application code own the main thread outside the GUI? Closed** (2026-11-17): a headless runtime gives
  the main thread to its host, and headless code may own it (§2.3). The shape, at most one `@MainThread` daemon run
  by the host, is this plan's proposal.
- **Q3: Where does `@View.window()` go? Closed** (the author, 2026-11-28): into a GUI annotation beside `@View`
  (§4.0, *R2's rulings*). The question was: It could go into a GUI annotation beside `@View` (for example
  `@InWindow("tools")`), into `@View` as a generic `String place()` that each binding interprets, or away into
  the view driver entirely.
- **Q4: Embedded mode.** §2.7 has `knowledge-embedded` as a runtime spawned in the host application's JVM and
  linked over the in-VM transport. Does the spawned runtime keep its own watchdog and its own `Lanes`, or share the
  host's?
- **Q5: A generic shutdown question.** `CloseRequested`/`CloseAnswer` asks each hearer before a window closes. A
  runtime wants the same for "shutdown requested; finish or refuse", and a spawned runtime for "your parent is
  stopping". Generalise it in the runtime, or leave it to each profile? **For the framework's migration, left to the
  GUI profile** (the author, 2026-12-05, runtime-migration.md MQ3): the parent-stopping half is the links' (§5.1), no
  headless runtime asks to veto its shutdown yet, and a later runtime stage the GUI's round fires is additive. Q5
  itself stays open.
- **Q6: `vexelray-build` and `BuildBill`. Closed** (the author, 2026-11-30): **B, as recommended in §5.3.** The bill
  is optional, as the framework has it, and carried on the model; the runtime's own build is stamped. The question
  was: The generator reads the build bill. Does the knowledge engine build with `vexelray-build-maven-plugin`, or does
  the bill become optional for the runtime?
- **Q7: What a link carries. Closed** (the author, 2026-11-29): **D, as recommended in §5.2.** The question was: When two runtimes are linked, does the bridge carry every topic both have, or only
  topics a runtime declares as exported? The second keeps a runtime's internal traffic internal and makes the
  link's surface something the processor can show. Drafted in §5.2: derived from the ends, a topic kept home by
  `@Local`, and each link's surface shown.
- **Q8: `vexelray-framework-native`. Closed** (the author, 2026-11-30): it does not bear on the copies. Its branch,
  `native-metadata`, holds one commit not in the framework's `develop` (`99e6406`, 2026-11-16), and that commit changes
  only `vexelray-bom`, the project template and the docs, none of which R1 copied; the BOM has since reached `develop`
  on its own. The question was: A second checkout of `vexelray-framework`, on branch `native-metadata`. Does its work
  land before R1 copies from it, so the copies start from the newer code?
- **Q9: One logic, two hosts.** This plan says one entry per compilation. A multi-module application whose `-core`
  is shared by a windowed runtime and a headless one would compile `-core` with no entry, and each host module with
  its own. Confirm that is the intended shape.
  *Evidence from the engine's slice R (2026-12-06), for ruling:* the shape held, used three times over. One library of
  parts with no entry (`knowledge-shard-runtime`, its `ShardStarter`) is listed by three runtimes: the shard replica,
  a test runtime and the acceptance workload's. Each entry had to be a module of its own: four in all, with the
  server's and the acceptance server's. Server and shard replica began in one module and could not stay there, since
  a child is compiled before its parent. A `@Default` recipe in the library, replaced by a runtime's own `@Provides`,
  was what let one library serve production, tests and acceptance. Nothing found argues for more than one entry per
  compilation.
- **Q10: The headless runtime's entry. Closed** (the author, 2026-11-28): `@VexelRuntime` (§4.0, *R2's rulings*).
  The question was: It needs one (§2.4): something carries `name`, `formerNames` and
  `starters`, and is the handle a parent spawns. It can't be `@VexelApp` (the windowed runtime's) or `@Daemon`
  (the unit). Its name and shape are open. One option is an annotation of its own in `-runtime-api`. Another is
  for the entry to be the `@Configuration` that lists the runtime's daemons, with the identity members added there.
  The author's call.
- **Q11: Lifecycle hooks. Closed** (the author, 2026-11-28): the three stages as drafted, a profile's stage may carry
  a payload, and a daemon may wait for another's *started* (§4.0, *R2's rulings*). The question was: §2.9 proposes stages declared by the profile, hooks as annotations meta-annotated
  `@Hook`, inheritance from abstract daemons with override-by-stage, and three built-in stages (`started`,
  `stopping`, `stopped`). Still open: the names, whether a stage may carry a payload (a `window-opened` hook taking
  the window's key), and whether start order by construction is enough, or a daemon may wait for another's
  *started* message before its first delivery.
- **Q12: How a runtime is spawned.** In the same JVM (in-VM transport, shared heap, cheap, fails together), as a
  child process (`uds`/`tcp`, isolated, can be restarted), or both, chosen at the spawn? Both is the natural
  reading of *"directly integrate with it via ElektroQ"*, but it doubles R5.
- **Q13: Several runtime definitions in one binary.** Can one jar or native binary contain several runtimes and
  pick one at launch (`--runtime=shard`)? That would let a parent spawn a child process from its own executable,
  and let one native-image build serve every node role, at the cost of a binary holding code each role doesn't use.
- **Q14: How a spawned runtime's failure reaches its parent.** Options: the link reports the child's exit or
  halt as a message on a topic the parent hears; the parent's watchdog treats a dead child as a stall; or a halt
  in the child halts the parent, as a halt in a lane does today. It depends on Q12, since a child process can be
  restarted and an in-JVM runtime that halts has probably taken the JVM with it.

  **Q12, Q13 and Q14: Closed** (the author, 2026-11-29): **each as recommended in §5.1.** Spawned both ways, in-JVM
  first (R5a) and child process next (R5b); several runtimes per binary, chosen by `--runtime`, with Q9's one entry per
  compilation kept; a child process's failure reported as link states with a `restart`/`required` policy,
  `required` true by default, and an in-JVM child's halt shared with its parent. The spellings stay drafts. This
  also settles Q4 (an in-JVM child keeps its own `Lanes`, daemons and watchdog, on a host that neither installs
  `Faults` nor exits the process) and Q5's "your parent is stopping" half (§5.1). Q7 is not ruled by it.
- **Q15: Components and jobs under the daemon as the unit. Closed** (the author, 2026-11-28): separate kinds (§4.0,
  *R2's rulings*). The question was: If the daemon is the runtime's basic unit, is a
  `@Component` a daemon that shares the logic lane's tick, and a `@Job` a daemon-owned pool? Or do they stay
  separate kinds beside it? R2 rules it.
- **Q16: Spelling the portability rules. Closed** (the author, 2026-11-28): `@Local`, `@Deadline` and
  `@IdempotencyKey` (§4.0, *R2's rulings*). The question was: How a payload carries its deadline and its idempotency key (a typed
  record component the runtime defines, or an annotation on a component), and how a provided value is marked
  local to its runtime (an annotation on the provider, on the type, or a root's flag only).
- **Q17: Programs with many daemons. Closed** (the author, 2026-11-17): *"Correct, and we don't gatekeep this
  either: you can have hundreds of threads in a runtime, that's not a problem. They don't need to be polling on a
  tick - we have widgets in vexelray that park then react immediately on receiving a message. We did this to avoid
  the accumulating "visible next frame" latencies in the GUI."*
  - **The ruling.** One thread per daemon stands at any count. A runtime may hold hundreds of daemon threads, and
    a Pontif program with hundreds of conductors is fine. There is no cap, no warning and no pooled fallback.
  - **The reason.** An idle daemon is parked on its mailbox and costs nothing but its stack. It wakes as soon as a
    message arrives, and nothing polls.
  - **The precedent.** The stack already works this way. VexelRay's widgets are always parked: an idle window
    draws nothing, which is its 0 FPS idle (the author, 2026-11-17). The records behind it:
    [threading.md](../../../vexelray-framework/docs/threading.md) T5.3: the logic lane *"parks until atchung
    stages an arrival"*, and *"a tick with nothing queued is skipped, never polled"*. vexelray-gui's
    [frame-loop.md](../../../vexelray-gui/docs/plans/frame-loop.md) parks the frame loop until an event that
    earns a wake, and its [todo.md](../../../vexelray-gui/docs/plans/todo.md) measured a wake from a parked loop
    reaching the next frame's start in a median of 1.03 ms. Parking instead of polling is how that latency stays
    out of the GUI, and daemons inherit it.
- **Q18: Quiescence and well-clocked cycles over daemons.** Pontif's drive-to-quiescence and its *well-clocked*
  cycles across conductors (`docs/mvcc-state.md` §5–§6, `docs/orchestration.md`) were defined over a tick: a round
  boundary says when everything has settled. Daemons with arrival-ordered mailboxes have no round. These need
  re-expressing as a protocol over messages, likely watermark-style: each daemon reports the highest input it has
  fully applied, and quiescence is every watermark caught up. Is that a runtime service, or Pontif's to build on
  plain daemons?
- **Q19: Cross-conductor MVCC snapshot reads.** Pontif's reads across conductors as a query over a snapshot
  (`docs/mvcc-state.md` §3) have no counterpart in the runtime, which is messages only. They belong either in a
  library above the runtime or backed by the knowledge engine, which is an MVCC store. Which one, and does either
  need anything from the runtime beyond daemons and links?
- **Q20: How often a daemon drains. Closed** (the author, 2026-11-17); the API's spelling is R2's. The author's
  words:
  *"I think we should consider capping the daemon's frequency of message processing. This is an enhancement we
  should make to the daemon API. Because threads share a process, so a sneaky daemon could slow everything else
  down in bursts. [...] if a daemon is waking 20 times per frame, I would want the developer to be intentional
  about it, and not hide behind gratuitous defaults. That's why we keep the max depth of mailboxes low - maybe by
  default daemons should only empty their mailbox once per frame. In other words, if a message is added
  mid-iteration, then instead of immediately going to the next iteration, the thread sleeps until the next
  frame."* And on the GUI's update timer, which this mirrors: *"The update timer guarantees that the thread
  doesn't wake multiple times per frame. This prevents infinite loops, or at least it won't freeze a thread
  forever."*
  - **What the daemon does today.** `Daemons.loop()` calls `pump.drain(PARK_NANOS)` again as soon as a drain
    delivered anything. Each `drain()` is one batch: atchung's ordered pump reads its arrival counter first and
    delivers only what arrived before it, so a message queued mid-batch waits for the next batch, but that next
    batch starts at once. A daemon parks only when its mailbox is empty, and nothing paces one batch after
    another. Two daemons that answer each other forever spin both threads flat out, and the watchdog sees busy
    threads, not a stall.
  - **The direction.** It is not a rate. In the author's words (2026-11-17): *"once the daemon wakes, it
    processes whatever messages are in its mailbox at that moment. If a new one gets added to the mailbox, the
    daemon sleeps until the next frame before emptying the mailbox again. So for events with few triggers, they
    always happen near-instantly. But for a sudden storm, you still get batched processing."*
    - A daemon parked on an empty mailbox wakes at once when a message arrives (Q17's latency holds).
    - A message that arrives while a batch runs does not start another batch at once: the thread sleeps until the
      next frame, then takes everything queued by then.
    - **After a batch, ruled** (the author, 2026-11-17): *"when a daemon empties its initial mailbox, or when it
      reaches max iterations for the frame, it always parks the thread on a timer until the next frame. When it
      wakes the next frame and has no messages, it parks until it receives a message. So it's only instant if the
      last time the daemon woke up was from a timed sleep."* The daemon has two parks:
      1. **After every batch, a timed park** until the next frame, whether the batch emptied the mailbox or hit
         the batch limit. A message arriving during it waits for the frame.
      2. **On waking from the timed park:** if anything is queued, take the next batch (and park on the timer
         again). If nothing is, **park on the mailbox** until a message arrives, which wakes it at once.

      So a message is handled near-instantly only when the daemon has had a quiet frame. A ping-pong between two
      daemons is paced: every answer arrives while its receiver is in its timed park, so each side takes one
      batch a frame and the loop cannot run flat out. A feedback loop between
    daemons is slowed to the frame rate, as it is in the GUI, and shows up in the Inspector instead of stealing the
    process in bursts.
  - **A limit on each batch, too** (the author, 2026-11-17: *"you can also limit the number of iterations that
    can be processed in a single drain cycle"*). The frame gap bounds how often a daemon takes a batch; this
    bounds how long one batch holds its core.
    - Today a batch is everything queued before the cut-off, across all the daemon's mailboxes, so a daemon with
      ten edge mailboxes can take 640 deliveries in one go. With a limit, the batch stops after that many
      deliveries, and the rest waits for the next frame, still in arrival order (the ordered pump already keeps
      what it took but didn't deliver and delivers it first next time).
    - What is left over still counts against its mailbox's 64, so a producer that outruns the limit meets the
      overflow fault sooner. That is backpressure the developer sees, not a queue that grows.
    - It needs an additive change in atchung: `Pump.drain` taking a maximum number of deliveries.
    - **The default, ruled** (the author, 2026-11-17): *"a default of "-1", or mailbox depth (where mailbox depth
      must be a finite value)"*. By default there is no limit beyond what the mailboxes hold: a batch takes at most
      what was queued, and that is finite because **every mailbox's depth is finite**, which becomes a rule the
      processor checks (no unbounded mailbox on a daemon). A daemon with several mailboxes can therefore take up to
      the sum of their depths in one batch; a daemon that wants less sets a limit.
    - The spelling and where it is set follow the rulings on the pacing settings below.
  - **Going faster is written down.** A daemon that wants back-to-back batches says so on its `@Daemon`, as a
    lossy mailbox has to name its policy. The frame gap and the low mailbox depth (64 per edge) work together: in
    a storm an edge takes at most 64 messages a frame, and a producer faster than that meets the overflow fault,
    which names the fix. Either way the developer chooses on purpose.
  - **The headless frame, ruled.** A headless runtime has no display to take a frame from, and a `@MainThread`
    daemon under the GUI profile uses the real frame (60 Hz by default). The author, 2026-11-17: *"It's hard to
    justify 60Hz for headless. Headless, I think, would be more like 30 or even 15."* **Ruled: a 30 Hz frame**
    (33.3 ms) by default. What it sets: a lone message is unaffected, but in a sustained storm the daemon takes one
    batch a frame, and a batch is at most what its mailbox holds. With 64 per edge mailbox, an edge in a storm
    carries at most 64 × 30 = 1,920 messages a second before it overflows. A knowledge-engine replica under write
    load is such a daemon, so it would declare a shorter frame (or a deeper mailbox) on its `@Daemon`, which is the
    intent of Q20: the fast daemons are the ones that say so.
  - **The pacing settings, ruled** (the author, 2026-11-17). The rest of Q20 was settled in one pass:
    1. **The frame clock is configurable.** Daemons may share a clock or each have their own, and their timings
       may be staggered or sequential. *"It's a very flexible technique for how simple, memory-safe, and scalable
       it is."* Each daemon's own clock is built (R4); the shared clock is **deferred** (the author, 2026-11-30)
       until a runtime needs one, as item 3 says of what is built without a reason.
    2. **Spelling is R2's, held to a high bar.** "No limit beyond the mailboxes" may be `-1`, unset, or a named
       constant: *"Just make the API look very pro."* R2 picks the shape that reads best, not the one closest to
       the implementation.
    3. **Configuration per daemon, shared, or a shared base with customizations,** *"but let's not build it too
       sophisticated without a reason."* R2 starts with per-daemon settings and one shared default, and adds
       bases only when a real runtime needs them.
    4. **The watchdog is configurable per daemon,** in its timeouts: how long a daemon may have a batch waiting
       every frame, or hold one batch, before it is reported. A paced loop is found, not silently tolerated.
    5. **Static analysis over the message network, yes,** and more than cycles: *"what kinds of updates happen
       during the loop too, and how they might conflict with others, etc. There's a ton of static analysis you can
       do with simple induction over the message network."* The bus graph is fixed at compile time, so the
       processor can find every cycle of topics between daemons, what each cycle writes, and which writes from
       different daemons can conflict. Q18 meets this: a cycle that never quiesces is the same thing. What the
       first checks are is planned in R3/R4 with the daemon graph node; the analysis grows by induction over
       that graph. **Built (2026-11-30, R4):** every loop of topics between daemons, refused when nothing paces
       it; what each turn of a loop writes; and every state written from two threads, a race when unkeyed. Which
       fields a write depends on is Q21's, past this.
- **Q21: Which fields decide a write. A future direction, not scheduled.** The author, 2026-11-17: *"What I'm
  going to find interesting is: Detecting which fields contribute to the logic that determines an update within
  the same transaction, for compile-time hints for conflict resolution."* It goes further than Q20's static
  analysis (item 5): for each handler, slice out which fields actually feed the decision behind each write, not
  only which fields it reads and writes. With the message network fixed at compile time, the processor knows every
  handler that can ever touch the same data. What that buys:
  - **Field-level conflicts instead of row-level ones.** Two transactions that write the same row conflict only if
    one writes a field the other's write depended on. Otherwise they merge with no retry.
  - **Mergeable writes found, not declared.** A write that depends only on the old value of the field it writes
    (`count = count + delta`, `set = set ∪ {x}`) commutes with its kind, and the processor can mark it a merge.
  - **Write skew found at compile time.** Under snapshot isolation the dangerous shape is T1 reading X to decide a
    write to Y while T2 reads Y to decide a write to X. Dependency sets over the network list every pair of
    handlers that can do this, so only those pairs pay for serializable treatment.
  - **Blind writes** (a value that depends on nothing read) need no conflict check at all.

  **What it needs.** The annotation processor sees declarations, not method bodies, so slicing a handler reads its
  body through javac's tree API (`com.sun.source`). That is compile time and allowed, but it ties that front end
  to javac. Since the generator takes a model (§2.10), the dependency facts are carried on the model, and Pontif's
  compiler, which has the whole program, can supply them more easily. The first user is the knowledge engine's
  MVCC transactions, which meets Q19.
- **Q22: A spawn count chosen at launch. Closed** (the author, 2026-11-30): **A, as recommended in §5.4**; built
  2026-12-05 (§5.4, *Built*). The question was: `@Spawn` is fixed at compile time: one spawn, one child. The knowledge
  engine runs a shard replica per shard, and a machine holding eight runs eight runtimes (its architecture.md §11.0),
  a number its placement sets, not its source. Options: a count on `@Spawn` read from a setting
  (`spawn.<name>.count`), each instance named `<name>-<i>` with its own settings; or the hand-written `Link` API, called
  from a daemon of the parent. The first keeps the link's surface checked at compile time; the second already works.
  Found by the engine's slice R (2026-11-30), which runs one shard per server; needed by its M9. **Ruled in §5.4
  (2026-11-30):** a count on `@Spawn`, overridable by `spawn.<name>.count`, instances named
  `<name>-<i>` and given their own settings by placeholder, and a state carried up from them keyed.
- **Q23: Accepted links. Closed** (the author, 2026-12-06): **A, as recommended in §5.5**, built the same day (§5.5,
  "Built"). The question was: A link exists only between a parent and
  the child it spawned. A runtime cannot accept a link from a peer it did not start, so a server cannot take clients,
  and R6b's cluster cannot join peers. A listening runtime sees each connected peer as a link of its own: messages
  heard keyed by peer, replies sent to one peer, a `LinkState` per peer. Found by the knowledge engine's slice 5 (its
  G1), which also asks three smaller things of the same links (G2 to G4).
- **Q24: Connecting to several peers of one kind. Closed** (the author, 2026-12-23): **A, as recommended in §5.6**, built
  the same day (§5.6, *Built*). The question was: A connect end is one link to one address, fixed in the source, and what a runtime sends goes up every end that carries it. A
  replica connects to each lower-numbered one, sends each its own messages, and each may send the other the same
  kinds. Found by the knowledge engine's slice 7 (its G1), needed by its W5. Options: a connect end declared many, its
  links heard and answered as an accept end's peers are; the engine's proposal, a count with an address each and a
  sender that names the end; or no change, each message broadcast and filtered.
- **Q25: An accept end a daemon opens and closes. Closed** (the author, 2026-12-23): **A, as recommended in §5.7**, built
  the same day (§5.7, *Built*). The question was: An accept end listens from its runtime's start to its close. The engine's
  slice 7 (its G5) needs one open only while its replica
  leads, by its W7. Options: a message that says whether it should listen; an end handed to the daemon, with `open()` and
  `close()`; or no change, each peer refused after it connects.

### 5.1 Q12, Q13 and Q14, drafted for ruling (2026-11-29)

R5 (`-link`) waits on these three. Each draft gives what the code already decides, the options, and a recommendation.
The clusters plan (§9 there) already leans on all three; where it does, that is said, so a ruling here rules both.

#### What exists, which narrows the choices

- **The transports are one interface.** elektro-Q's `Transport` has an in-VM implementation (`LocalTransport`, named
  endpoints on a process-wide `LocalSwitch`, its own virtual thread per side), `uds` and `tcp`, all three
  reflection-free and native-clean, and `SimTransport` for loss and reordering. The layer above cannot tell them
  apart: which one a link uses is a constructor argument.
- **Payloads cross as they are.** elektro-Q's `IntrabufCodec` carries an `@IntrabufMessage` record, which §2.5
  already requires of every daemon payload, so no DTO layer and no new codegen.
- **The bridge exists.** `ElektroBridge` (in atchung's `atchung-elektroq`) bridges a bus to a conduit topic by
  topic, with echo suppression, and does not relay. What it lacks for R5 is the choice of topics (Q7) and the link's
  states (the clusters plan §4).
- **A peer's connection is already an event.** `Transport.onPeer` reports `onConnected` and `onDisconnected`.
- **Failure is process-wide today.** The watchdog ends a stall with `Runtime.halt`, `Faults` installs the process's
  default uncaught-exception handler (it halts, the last install wins), and `Headless.run` ends with `System.exit`.
  An in-JVM runtime built as today's are cannot fail alone: whatever its halt is, it is its parent's too.

So "both" (Q12) costs less than double. The transport is a parameter. What a child **process** adds is a launch,
an address handshake, watching the process, and a restart policy. What an in-JVM child adds is a host that does not
own the process: no `System.exit`, no second `Faults` install, and a watchdog that knows it is not alone (Q4).

#### Q12: how a runtime is spawned

| Option | For | Against |
|---|---|---|
| **A. In-JVM only** | Smallest R5; the embedded knowledge engine needs exactly this | No isolation, no restart; the single-server layout of §2.7 is still possible, the clustered one is not |
| **B. Child process only** | Isolation and restart from the first day | Embedded mode (§2.7, Q4) is impossible; every spawn pays a process and a socket |
| **C. Both, chosen at the spawn** | One API for embedded, single-server and per-role processes; a layout change is configuration | The two hosts above; R5's acceptance already asks for every transport |

**Recommended: C, built in two steps.** The clusters plan proposes it (`@Spawn(runtime = Shard.class, in =
SAME_PROCESS | CHILD_PROCESS)`, the compiled placement a default that a setting overrides). Build **R5a** first: the
in-JVM spawn, its host and the bridge, with the one-conversation test over `LocalTransport` and then over `uds` and
`tcp` *between two runtimes in one JVM*, which tests every transport before any process exists. Then **R5b**: the
child process, which needs Q13. Because the portability rules already hold at every daemon (§2.5), moving a runtime
out of process cannot turn a program that compiles into one that breaks. The proposed setting spelling is
`--spawn.<runtime>.in=child`.

#### Q13: several runtime definitions in one binary

| Option | For | Against |
|---|---|---|
| **A. One runtime per binary** | Each binary holds only its code; Q9's one entry per compilation is untouched | A child process needs its own executable, found and versioned beside the parent; one native build per role |
| **B. Several, one chosen at launch** | A parent spawns a child from its own executable, so parent and child are the same build by construction; one native build serves every role | The binary holds every role's code (the greeter is 15 MB native today) |

**Recommended: B, chosen by `--runtime=<name>`, with Q9's rule kept.** The clusters plan's ruling 1 (one binary,
deployed everywhere) already needs B for clusters. To keep one entry per compilation:

- each runtime stays its own `@VexelRuntime`, compiled where it is, generating its own wiring as today;
- the binary's entry runtime names the others it can be: those its `@Spawn`s name, followed transitively, or the
  roles of a `@VexelCluster`. The processor generates the dispatch, a `switch` over generated wiring classes, so
  native reachability stays empty;
- no `--runtime` runs the entry runtime; an unknown name is a usage error listing the names.

A child process is launched as the parent's own command (`ProcessHandle.current().info()`, the JVM's classpath on
a JVM) with `--runtime=<child>` and the link address it is to dial. Parent and child are then always one build,
which also settles the clusters plan's version check (its CQ4) for spawned children.

#### Q14: how a spawned runtime's failure reaches its parent

The three options of Q14 are not equals once the facts above are in view. Treating a dead child as a **stall**
(the parent's watchdog) is wrong in kind: a stall halts, the answer for a thread that can no longer be trusted, and
a child that exited is not a wedged thread in the parent. So the choice is between **reporting it** and **failing
together**, and the answer differs by where the child runs.

- **A child process: reported, as a message, with a policy.** The parent sees the link go down (`onDisconnected`)
  and the process end (`ProcessHandle.onExit`, with its exit code: 130 or 143 for an orderly close on a signal, the
  watchdog's or `Faults`' status for a halt). Both reach the parent as the clusters plan's link states and hooks, in its daemons' mailboxes and in
  order: `@Disconnected`, then `@Lost` with what was unsent, plus a `ChildExited(runtime, status)` the hooks can
  take. What happens next is the spawn's policy, *proposed*: `restart = NEVER | ON_FAILURE` (with a limit and a
  backoff), and `required`, which closes the parent in order when the child is lost for good.
- **An in-JVM child: fails together for a halt, reported for an orderly exit.** A halt is the process's (above), and
  a stalled thread in a shared heap is the whole process's problem, so a halt in the child halts both, as a halt in
  a lane does today. That is honest rather than a limitation: in-JVM is the "fails together" choice of Q12. An
  orderly exit (a `started` hook that throws, a child closing itself) is reported as for a child process. In-JVM
  children are not restarted. For Q4, this means a spawned in-JVM runtime keeps its own `Lanes`, daemons and
  watchdog timeouts, and runs on a host that neither installs `Faults` nor exits the process.
- **The parent's death reaches the child.** A child process whose link is lost closes in order on its own and does
  not wait to be orphaned. An in-JVM child closes with its parent, before the parent's own `stopping` hooks, so the
  parent's daemons hear its last state. That is the "your parent is stopping" half of Q5.

**Recommended:** as above, with **`required` true by default**. A child that is lost for good closes its parent
in order with a non-zero status unless the spawn says `required = false` (report and carry on) or
`restart = ON_FAILURE`. Degraded-and-silent is the failure §4.1's R5 acceptance forbids ("never as silence"), and a
default that keeps running half a program is the quiet version of it.

#### What else R5 needs ruled

- **Q7, what a link carries.** The bridge needs its list of topics. Ruled D (§5.2).
- **The spellings.** `@Spawn`, `in`, `restart`, `required`, `ChildExited` and `--runtime` are drafts, as the clusters
  plan's names are (its CQ7).

### 5.2 Q7, drafted for ruling (2026-11-29); ruled D (the author, 2026-11-29)

**Ruled** (the author, 2026-11-29): **D, as recommended.** A topic crosses from one runtime to another when a part of
the first sends it and a part of the second hears it; `@Local` on a topic keeps it home; the runtime's own topics
never cross; links do not relay; each generated wiring carries its surface for a parent compiled elsewhere, and the
processor shows each link's surface. The checks below come with it. `@Local` on a topic and `@Surface` stay drafts.

The rest of R5 waits on this one: `@Spawn` cannot generate a link until something says which topics it carries.
R5a lists them by hand, each with its codec and its direction (`Link.child(...).down(...).up(...)`). The draft gives
what the code already decides, the options, a recommendation, and what the recommendation makes the processor check.

#### What exists, which narrows the choices

- **The model already knows each runtime's ends.** Every part's senders (`Sender<T>` parameters), mailboxes,
  `@Hears`, bound reads and writes and derivation inputs are on the model, and `Network` already asks "does any
  part hear this?" (`heard`, used to refuse a job's reply that nobody hears). So "the topics one runtime publishes
  and the other hears" is a join of two lists the processor already builds, not new analysis.
- **The bridge is per topic and per direction.** `ElektroBridge` takes an outbound and an inbound set, each topic
  with its codec, suppresses echoes and does not relay. R5a refuses a topic listed both ways, so nothing loops.
- **A crossing payload is already an intrabuf record**, by §2.5's first rule, for every daemon payload. The codec's
  name is the intrabuf processor's (`<Outer>_<Record>Intrabuf.CODEC`), so the generator can name it, as R5a's test
  does by hand.
- **A child may be compiled elsewhere.** Q13 keeps one entry per compilation, so a parent may name a child whose
  `@VexelRuntime` sits in another module and reaches the parent's processor only as class files. The processor
  cannot read a constant's initializer from a jar (§4.0, R1's notes), but it can read an annotation on a class file.
  Whatever rule is chosen, the child's surface has to travel to the parent that way.
- **Each runtime has topics of its own.** `LinkState`, `ChildExited`, the lifecycle stages and a profile's stages
  are the runtime's, published by its host, and mean nothing in the other runtime. A child's `LinkState` arriving
  at its parent would be read as the parent's own link.

#### The options

| Option | For | Against |
|---|---|---|
| **A. Every topic either side has** | No rule to learn; the bus behaves as one bus | Internal traffic crosses (a child's progress ticks fill the link); every state both sides own is a race across the link; the runtime's own topics need excluding anyway |
| **B. An export list per runtime** (`@VexelRuntime(exports = {...})`, or `@Exported` on a topic) | The surface is written down and reviewable; nothing crosses by accident | A list kept by hand beside ends that already say the same; it drifts; it still needs the direction worked out, or an import list too |
| **C. Derived from the ends** | A topic crosses from X to Y when a part of X sends it and a part of Y hears it, and in no other case. No list; internal traffic stays internal by construction; the same rule as the clusters plan's role graph (its §3.3), so a spawn and a cluster agree | A topic two runtimes each use internally, by chance, crosses; the surface is implicit unless something shows it |
| **D. C, with a way to keep a topic home, and the surface shown** | C's rule, plus `@Local` on a topic's constant (Q16's spelling, already used for a local parameter) for a topic that must never cross, and the processor printing each link's surface | One more annotation's meaning |

**Recommended: D.** It is what the clusters plan proposes (its §9), and the B-style list exists anyway, as a
generated report rather than a hand-kept one. The parts are:

- **The rule.** Down: topics a part of the parent sends and a part of the child hears. Up: the reverse. A topic in
  both lists is refused (below). The runtime's own topics never cross: only channels declared by parts are
  candidates, and the host's topics are not.
- **Keeping one home.** `@Local` on a `Topic` constant keeps it out of every link. A topic heard on both sides and
  sent on one still crosses, and is also delivered at home, as on one bus.
- **No relay.** A link joins two runtimes. A topic sent in a grandchild and heard in its grandparent does not cross
  the middle runtime unless a part there hears it and sends it on. The processor sees all three when it follows
  `@Spawn`s for Q13's dispatch, so it says so as a **note** naming the topic and the runtime in the middle, not
  silently.
- **The surface travels on the generated wiring.** Each generated wiring carries what it sends and hears as an
  annotation (*proposed spelling*: `@Surface(sends = {...}, hears = {...})`, class retention, payload classes as
  values). A parent's processor reads the child's from its class file, wherever the child was compiled, and the
  generated `Link` call lists each topic with its codec, so the native image stays reflection-free.
- **The surface is shown.** The processor writes each link's two lists as a note on the `@Spawn`, and the generated
  wiring's javadoc lists them, so the B-style list is there to review without being kept by hand.

#### What the recommendation makes the processor check

- **One owner across a link.** A state topic written in both runtimes is a compile error at the `@Spawn`, naming
  both writers, as the one-owner check already is within a runtime (bindings plan §6 asks exactly this).
- **A topic crosses one way.** An edge sent and heard on both sides is refused at the `@Spawn` with the fix: split
  it into two topics, or mark it `@Local` and keep each side's traffic home. Echo suppression would let it work, but
  "who hears my send" would then depend on where the child runs, which §2.5 exists to rule out.
- **A crossing payload is portable.** A topic that crosses carries an `@IntrabufMessage` record even when its ends
  are components or bound state rather than daemons, since those are not held to §2.5 today.
- **"Nobody hears it" counts the link.** `Network`'s existing check (a job's reply that nothing in this runtime
  hears) becomes "nothing in this runtime or across its links", so a child answering its parent is not refused.
- **A required child with an empty surface** is a note: a link that carries nothing is likely a typo.

#### What it leaves open

- **Topics published outside parts.** A profile, or code with the host in hand, may publish on the bus directly
  (R5a's test does). Those ends are not on the model, so the rule does not see them. The hand-written
  `Link.child(...).down(...)` stays as the way to add one, and the generated call uses it. Whether `@Spawn` should
  take an explicit `carries = {...}` for this is a spelling for later, if a real case appears.
- **The spellings.** `@Local` on a topic and `@Surface` are drafts, beside the clusters plan's names (its CQ7).

### 5.3 Q6, drafted for ruling (2026-11-30); ruled B (the author, 2026-11-30)

**The question:** does a runtime know what it was built from, as a windowed application does, and must its build run
`vexelray-build-maven-plugin` for that?

#### What exists, which narrows the choices

- **The runtime's own build is stamped** (R0, 2026-11-30). Every module runs `identify` and `isolate`, as every
  sibling in the stack does. So each runtime jar carries its stamp and its own bill, and `isolate` holds the runtime
  to having no platform-specific line, which it already had.
- **The framework already treats the bill as optional.**
  - Its processor's `BuildBill` reads `META-INF/vexelray/build.properties` from the class output while the
    application compiles. The generator bakes it into the wiring as a `BuildInfo` constant, so nothing is read at run
    time and a native image needs no resource for it.
  - With no bill, the shell's `BuildInfo.UNKNOWN` stands, and the compile says so in a note.
  - What reads it:
    - the About window;
    - the automation socket's discovery file and `hello`, and through them the Inspector's history by build;
    - `StackCheck`, which warns at startup when a part on the class path is not the one the application compiled
      against;
    - `Declarations`, which refuses a `@VexelApp` name that differs from its `installer.json` id.
- **None of that is GUI.** The About window is, but the identity, the stack check and the installer check are not.
  R1 left `BuildBill` out only until this was ruled.
- **The knowledge engine does not run the plugin.** Its runtimes would be the first headless ones whose build is
  unknown.
- **The runtime has no build identity at all today.** `RuntimeInfo` holds the name, the former names and the setting
  keys. A headless runtime's log, a child's `ChildReady`, and a future diagnostics link say nothing about the
  binary.

#### The options

- **A. Required.** The processor refuses an entry compiled without a bill. Every runtime then knows its source, at
  the cost of a build plugin that every user of the runtime, the knowledge engine included, must run. It is also the
  framework's rule turned stricter for headless code, with no reason found for the difference.
- **B. Optional, as the framework has it.** With a bill, the generated wiring overrides a `Wiring.build()` that
  defaults to `BuildInfo.UNKNOWN`. Without one, the compile notes it, and the runtime says `source=unknown` wherever
  it reports itself.
- **C. Read at run time** from the class path. This needs no compile-time work, but a native image would need the
  resource kept (against empty reachability config). Every stamped jar also carries a `build.properties`, so which
  bill is the runtime's would be a guess.

#### Recommendation: B. Ruled as recommended (the author, 2026-11-30)

- **The model carries it.** It is front-end input, like everything else the generator writes (§2.10). The model
  gains an optional `Build` (coordinates, source, stack, issues): the annotation processor fills it from the bill,
  and a Pontif front end can fill it from its own build. `Generator` writes `build()` from it.
- **`BuildInfo` is copied into `-core` with the framework's shape whole.** `name`, `built` and `notices` stay in it,
  empty for a headless runtime, so the framework's later move (§4.2) keeps its About window unchanged. `BuildBill`
  comes with it, and so does `StackCheck` (to `-host`, run once at start). *Corrected while building it:* this said "a
  warning and never a halt", but the framework's `StackCheck` halts on a module of the application's own that is not
  the one it was built with (Rasterware FN-31), and only warns for the rest of the stack. It is copied as it is, so a
  runtime does the same, with `Headless.STALE` (3). The R1 copy
  rules apply: a header naming the commit, a line in `docs/copied.md`.
- **The installer check becomes the entry's.** When the bill has an `installer.id`, it must equal the entry's name,
  `@VexelRuntime`'s as `@VexelApp`'s, and the installer's `replaces` must be among its `formerNames`. A headless
  server can be installed as well as a window.
- **Where a runtime says it:**
  - `Headless` writes the source in its start line and answers `--version` with the bill: coordinates, source, then
    each part of the stack.
  - A child's `ChildReady` carries its source. A child process is its parent's own binary (Q13), so the two are equal
    by construction and the parent does not check yet. The field is there for when they can differ.
- **The knowledge engine adopts the plugin in its slice R, at W0** (one plugin block). This is its own choice under B:
  without it, its runtimes run and say `source=unknown`.

**What it costs:**
- `Model.Build`, read by `Reader`, written by `Generator`;
- `Wiring.build()`, `BuildInfo`, `BuildBill`, `StackCheck`;
- `Headless`'s start line and `--version`, and `ChildReady`'s field;
- the golden wiring, updated.

**Shown by:**
- a processor test compiled with a bill in the class output and one without (the note);
- the installer check, refused and met;
- `StackCheck` on a planted mismatch;
- the native acceptance binary's `--version`, answering the source its build was stamped with.

### 5.4 Q22, drafted for ruling (2026-11-30); ruled A (the author, 2026-11-30)

**The question:** how does a parent spawn a runtime several times, a number its deployment chooses rather than its
source? The knowledge engine runs one shard-replica runtime per shard, so a machine holding eight runs eight
(its architecture.md §11.0, *"multiplicity comes from runtimes, not instances"*). Its slice R runs one shard per server
for want of this, and its M9 needs it.

#### What exists, which narrows the choices

- **A `@Spawn` is one child.**
  - Each `@Spawn` gets a generated factory, `linkN()`, spawned at the start of the parent's first phase. Its name
    names its link, its `ChildReady`, its log prefix and its placement setting, `spawn.<name>.in`.
  - Repeating `@Spawn` gives a fixed number of children, each written out by hand.
- **The hand-written `Link` API can already spawn any number.** A daemon of the parent can call
  `Link.child(host, name, wiring)` in a loop. Nothing checks what those links carry, though: Q7's rules (one owner
  across a link, one direction per topic, intrabuf payloads) run on `@Spawn`s only.
- **Placement is already a setting.** `spawn.<name>.in` moves a child into its parent's JVM or out of it, and the
  clusters plan's manifest is to set such settings per node. A count is the same kind of fact: a deployment's, not
  the program's.
- **A child is passed the parent's settings it declares.** So every instance would get the same `knowledge.dir`.
  Each needs its own directory, port or generator id, and the parent's command line names no instance.
- **R4's race rule meets this head on.** A state each instance sends up (the engine's `ShardStatus`) has N writers in
  the parent. Unkeyed, it holds whichever instance spoke last, which is exactly the race R4 now refuses within one
  runtime.

#### The options

- **A. A count on `@Spawn`, overridable by a setting.** `@Spawn(runtime = ShardReplica.class, count = 8)`, and
  `spawn.shard.count` at launch. The generator writes one factory that makes N links. The model knows the spawn is
  counted, so Q7's checks and R4's race rule cover it.
- **B. The hand-written `Link` API, called from a daemon.** It works today and needs nothing built, but what those
  links carry is unchecked, and the program's shape is hidden in a loop the processor cannot read. It stays available
  either way, as it is for ends outside parts.
- **C. One runtime holding N shards inside it.** This is ruled out by the engine's own architecture (multiplicity
  comes from runtimes), and it would put N shards' work on one runtime's daemons.

#### Recommendation: A. Ruled as recommended (the author, 2026-11-30)

- **Declared counted, launched at a count.**
  - `@Spawn(count = 1)` is the default and means one child, named as today.
  - A spawn declared with any other count is **counted**. Its `spawn.<name>.count` setting may change the count at
    launch, to any whole number from 1 up.
  - The setting is refused for a spawn declared single ("declare a count to make it counted"). The compile-time checks
    must know whether a spawn may be many, and a setting that turned a single spawn into many would come too late for
    them.
- **Each instance is named and numbered.**
  - A counted spawn's instances are `<name>-0` to `<name>-<n-1>`, which name each link, `ChildReady`, log prefix and
    restart count.
  - Each child is passed two reserved settings, `spawn.instance` (`shard-3`) and `spawn.index` (`3`), which a part may
    take as any `@Setting`.
- **Per-instance values by a placeholder, not by key.**
  - A setting passed to a counted spawn may hold `{index}` or `{instance}`, filled in per instance:
    `--knowledge.dir=data/{instance}` gives `data/shard-0` to `data/shard-7`. `{{` writes a brace.
  - Settings keyed per instance (`spawn.shard-3.knowledge.dir`) were the alternative. But their keys depend on the
    count, so the parent could not list them among its `settingKeys()`, and an unknown key is a usage error.
- **What crosses, and the checks.**
  - **Up:** a state carried up from a counted spawn must be **keyed**. Unkeyed, it is refused at the `@Spawn`, with
    R4's reason and the fix: key it by the instance (`Topic.state(ShardStatus.class, ShardStatus::instance)`).
  - **Down:** an edge or state carried down reaches **every** instance, and the link's note says so. Sending to one
    instance by key is routing, which is placement's (the engine's M9 directory); it is not built here.
  - Q7's other rules hold for the spawn as a whole, since every instance has the same surface.
- **Failure is per instance.** Each instance has its own link states, outbox and restarts. `required` holds for each:
  an instance lost past its restarts stops the parent, as one child does now (Q14).
- **The count is fixed for the run.** Changing it while running (scaling) is the clusters plan's, with roles and the
  manifest.

**What it costs:**
- `Spawn.count`; `Model.Spawn.count`;
- `Network`'s keyed-up rule and the fan-out note;
- the generator writing a counted factory;
- `Link.Spawn.instances`, with the instance's settings and placeholders;
- the reserved `spawn.instance` and `spawn.index`;
- the count setting refused for a single spawn.

**Shown by:**
- `LinkModelTest`: an unkeyed state up from a counted spawn refused, and accepted once keyed;
- `SpawnTest` compiled and run with three instances, each writing its own directory from `{instance}`;
- `ProcessTest`: one instance killed and restarted while the others run on;
- the native spawner launched with `--spawn.greeter.count=2`.

#### Built (2026-12-05)

As ruled:
- `@Spawn(count)` and `Model.Spawn.count`.
- **`Network`:** a count below 1 is refused. A counted spawn's unkeyed state carried up is refused at the `@Spawn`. The
  link's note says what is carried down goes "to every instance".
- **The generator:** writes `.count(n)` on the factory and `spawnAll(host)` for a counted spawn. A single spawn's
  wiring is unchanged.
- **`Link.Spawn`:**
  - `count(n)`, `spawnAll(host)` and `Link.countKey`;
  - instances named `<name>-<i>`, each moved by its family's `spawn.<name>.in`;
  - `--runtime=<name>-<i>` answered in a child process;
  - `{index}`, `{instance}` and `{{` filled in both the spawn's arguments and the parent's overrides;
  - `spawn.instance` and `spawn.index` passed last, to an instance that declares them;
  - the count setting refused for a single spawn, and `spawn(host)` refused for a counted one.

**Tests:**
- `LinkModelTest` (2 more): the keyed-up rule both ways, and a count of 0.
- `SpawnTest` (2 more):
  - `@Spawn(count = 3)` compiled and run, the parent's `--hand.factor=1{index}` reaching each instance;
  - a counted spawn carrying up a `@Bindable` state, refused, the same spawn single accepted.
- `CountTest` (6, new), on the test binary's counted crew:
  - instances in the JVM, each named, numbered and given its factor;
  - the count set at launch;
  - the setting refused for a single child;
  - a counted spawn refused by `spawn`;
  - one child-process instance killed and restarted as itself while the other two keep their processes;
  - the placeholders.

**Found while building it:**
- **A generated wiring cannot be shared by instances.** The first compiled run had all three instances answer as
  `hands-2`. A generated wiring holds its parts in fields, and three in-JVM launches of one wiring object built into
  the same fields. Each instance is now built from its own wiring, `Wiring.again()`. A hand-written wiring that
  answers none is taken to keep nothing.
- **The keyed-up rule needs the parent to know the topic is a state.** A topic whose class comes from another module
  is read from its class file, which keeps no initializer, so it is taken as an edge unless it is `@Bindable`. An
  unkeyed state from another module, not bindable, was then not caught. `@TopicKind` (landed the same day, for the
  engine's slice R) sets the same state and keyed flags the rule reads, so a topic marked `STATE` is refused and one
  marked `KEYED_STATE` passes. A class-file topic marked neither, and not bindable, is still taken as an edge.

**Not shown:**
- **The native run.** The only native spawn sample spawns the greeter, whose `Progress` is an unkeyed state carried
  up, which is exactly what the rule refuses for a counted spawn. A native counted run needs a sample whose states up
  are keyed. The child-process path it would exercise is the same code `CountTest` runs on the JVM.

### 5.5 Q23, drafted for ruling (2026-12-06); ruled A (the author, 2026-12-06)

**The question:** how does a runtime accept links from peers it did not spawn, and how does a runtime connect to one
it did not start? The knowledge engine's slice 5 needs it first:
- its server takes clients, each the client runtime of an application;
- its embedded mode is the same over in-VM.

R6b's cluster needs it next: shard replicas joining each other and a gateway. The engine's slice 5 plan has it as G1,
with three smaller asks of the same links (G2 to G4, below).

#### What exists, which narrows the choices

- **A parent already listens, for one peer.** `Child` opens a server `Conduit` (`LocalTransport.listening`, UDS or
  `TcpTransport.listening` on loopback), and the child connects to it with the address in `VEXEL_LINK`.
  `onConnected(PeerId)` and `onDisconnected(PeerId)` drive the link's `LinkState`. Nothing in elektro-Q limits a
  listening conduit to one peer.
- **The bridge forgets who sent what.** `ElektroBridge` re-publishes an inbound message on the local bus without its
  `PeerId`, and sends outbound either to `BROADCAST` or to one destination fixed per topic. With one child that loses
  nothing. With many peers, a server could not tell whose request it heard, nor answer only the peer that asked.
- **Q7's checks need both ends compiled together.** What a spawn carries is checked because the parent's processor
  reads the child's wiring (G7: the child is compiled first). An accepted peer is another program, built apart, and
  perhaps at another version.
- **Daemons are fixed at compile time.** A peer cannot get a daemon of its own. A daemon that serves peers serves
  them all, keyed by peer, as a `@Destination` with a connection per key already does for sockets (R3).
- **intrabuf already refuses a schema it cannot read.** A peer whose record has an incompatible schema, or the same
  name with a changed fingerprint, is refused before decoding.

#### The options

- **A. Declared accept and connect ends, with peer-keyed messages.**
  - A runtime declares `@Accept(name = "clients", over = TCP)` on its entry, listening at the setting
    `accept.clients.address`.
  - A runtime that connects declares `@Connect(name = "server", runtime = ...)`, at the setting
    `connect.server.address`.
  - Each connected peer is a link named `<name>-<peer>`, with its own `LinkState`.
  - A message heard from a peer carries the peer to the handler (`@Subscribe void begin(Begin b, Peer from)`). A
    `Sender` sends to one peer with `send(peer, message)`.
  - What may cross is declared on the ends: topics up from peers and down to them. Each end's processor checks its own
    side against Q7's rules. The two sides are matched at connect, by name and intrabuf fingerprint, and a peer that
    does not match is refused with a `LinkState` saying why.
- **B. One link per peer, the peer in every payload.**
  - Each accepted connection gets a bridge like today's child link, and every record carries a session id of the
    application's own.
  - Replies are broadcast, and peers filter them.
  - Nothing to build in the processor. But every peer hears every reply, and a peer could claim another's session id.
- **C. Leave it to the hand-written `Link` API.** An application listens itself, with `Link` calls from a daemon, and
  routes by peer in its own code. Nothing is checked, and each application writes the same routing.

#### Recommendation: A. Ruled as recommended (the author, 2026-12-06)

- **The ends are declared, so the processor knows the surface.**
  - `@Accept` and `@Connect` sit beside `@Spawn` on an entry.
  - A peer is a value of a runtime type, `Peer`: its link's key and its name, and a `@Local` that is never sent.
  - A daemon that hears a topic from an accept end takes the `Peer` as a second parameter.
- **Peer-keyed by construction.**
  - What a daemon hears from peers is delivered with the peer, in arrival order per peer.
  - What it sends down is sent to one peer, or to all of an end's peers with `sendAll`.
  - A state sent down is keyed by peer, as Q22's counted spawn keys states carried up, and for the same reason: many
    readers, one writer each.
- **Lifecycle.**
  - An accept end starts listening in its runtime's first phase, as a spawn starts its child.
  - A peer's link is `connecting`, then `connected`, then `lost` or `closed`, and is heard as a keyed `LinkState`. A
    lost peer is not restarted: it reconnects, or it does not.
  - A connect end starts in its runtime's first phase. With `required = true` (the default), failing to connect within
    its bound fails the runtime's start. A lost connection reconnects with backoff, and each attempt is a `LinkState`.
- **Matching the two programs.**
  - Each end lists what it carries. At connect, the two lists are compared by topic name, direction and intrabuf
    fingerprint.
  - A mismatch is refused before any message crosses, naming the topic.
  - A peer one compatible build apart is accepted (intrabuf `BACKWARD` and `FULL`). Which builds must interoperate is
    the application's rule, on top of this.
- **Bounded per peer** (the engine's G3). Each peer has its own `Outbox` bound. A send that would overflow it is
  answered `Overflow` to the sender, at once, rather than blocking. The application decides what to do: the engine
  ends that client's feed.
- **Message size** (G4). The limit elektro-Q sends in one message is written down and checked when a message is
  sent. A larger one is fragmented by `-link` and reassembled, so no application sizes its records to a frame. If the
  limit is generous (megabytes), a refusal naming it is enough for now. The build finds out which.
- **Asked from outside parts** (G2). Nothing to build if a `Sender` stays safe from any thread. An application's
  threads call into a connect end's runtime through a hand-written API that sends, and completes a future from the
  reply its daemon hears. Shown by the engine's client. If it needs an ask from outside parts, that is a question of
  its own.

#### What it leaves open

- **Authentication of peers.** Who may connect is the application's, on top of the link: the engine's M6. TLS on TCP
  is elektro-Q's transport, and not in this question.
- **Discovery.** A connect end is given an address. Finding peers by name across a network waits for R6b's cluster
  and the clusters plan.

#### Built (2026-12-06)

As ruled, with the choices the ruling left to the build:

- **`-link`, the ends by hand.**
  - `Link.accept(host, name)` gives an `Acceptor`, and `Link.connect(host, name)` gives a `Connector`. Each takes
    `up`, `down`, `over`, `at`, `outbox`, and a connect end also takes `required` and `to`. An address is
    `local:<endpoint>`, `uds:<path>` or `tcp:<host>:<port>`. It comes from the setting `accept.<name>.address` or
    `connect.<name>.address`, else from `at`, else from a default over `over`.
  - **The hello.** A connect end sends `Hello` with one line per carried topic: direction, topic, schema name, id,
    major, minor, compatibility and fingerprint. The accept end answers `Answer`, a welcome with the peer's number or
    a refusal naming the topic (`Carries`).
    - A peer may carry fewer topics than the end, and is sent only what it hears.
    - A topic it does carry must match: the same direction, schema, id, major and compatibility.
    - At the same minor, the fingerprints must match.
    - At another minor, the reader must be able to read the writer: `STRICT` reads its own minor only, `BACKWARD`
      reads its own and older minors, `FULL` reads any minor.
  - **Peers.** A welcomed peer is `Peer(end, id, runtime)`, keyed `<end>-<id>` in `LinkState`.
    - What it sends is published on `Peers.from(end, topic)` as `Peered(peer, message)`, in the order it sent it.
    - A daemon sends with a `PeerSender` on `Peers.to(end, topic)`, to one peer down the end it came by, or to all
      peers with `sendAll`.
  - **`LinkState`** gains `why`, and the states `connecting`, `refused` and `closed`. A refused connect end does not
    try again.
  - **G3, bounded per peer.** Each peer has an `Outbox` of its own (states latest per key) and a writer thread of its
    own, so a slow peer holds up no one.
    - A full queue refuses the message and publishes `Overflow(peer, topic, why, refused)`, once each time the queue
      fills.
    - The ruling's "answered to the sender, at once" became a message the sender may hear: a daemon's send belongs to
      its round, so nothing can answer at the call.
  - **G4, message size.** elektro-Q's TCP and UDS transports read at most 64 MiB in one frame (`Link.MAX_FRAME`), and
    the in-VM transport has no limit. A frame over the limit is refused as it is sent (`Bounded`) and reported as
    `Overflow(..., "too large", ...)`. The link stays up. Nothing is fragmented: no application of the stack sends
    anything near the limit.
  - **G2, asks from outside parts.** Nothing built. A `Sender` is already safe from any thread.
- **The processor.**
  - `@Accept(name, over, outbox)` and `@Connect(name, to, over, required, outbox, up, down)`, both repeatable.
  - **An accept end carries what its daemons say.** Up is each payload a daemon's `@Subscribe` method hears with a
    `Peer` as its second parameter. Down is each `PeerSender<T>` a daemon takes. A runtime with several accept ends
    carries the same on each.
  - **A connect end lists what it carries**, since its accept end is another program built apart.
  - **`Network`** refuses:
    - a `Peer` handler or a `PeerSender` with no accept end;
    - two ends with one name;
    - a topic an end carries both ways;
    - a carried payload that is not an intrabuf record, or has no channel.
    It notes a connect end's topic that nothing in the runtime sends or hears, and counts what an end carries as sent
    or heard across it (`across`), as a spawn's surface is.
  - **The reader** refuses a `Peer` handler outside a daemon, or one with a key filter. **`Resolution`** refuses a
    `PeerSender` outside a daemon. **`BodyCheck`** counts `PeerSender.send` and `sendAll` as sends.
  - **The generator** declares the ends after the spawns, in the first phase. It mails each `Peer` handler from each
    accept end's `Peers.from` topic, builds each `PeerSender` over one daemon sender per end, and adds each end's
    address setting to `settingKeys()`.

**Since built (2026-12-22): closing one peer's link**, the engine's M6 G4. Its failed login could end a session but
not the link, which stayed up until the client went.
- **`PeerSender.close(peer)`**, on the same topic as its sends (a `Peered` with no message), so it keeps its place
  among the daemon's sends. The peer's queue is written first, for at most `Acceptor.CLOSE_BOUND` (2 s), and then the
  link is dropped. Its `LinkState` is `closed`, never `lost`.
- **elektro-Q gained `disconnect(peer)`**, on `Conduit` and on the in-VM, UDS and TCP transports. The netcode transports
  refuse it. In-VM, the other side hears the drop after the frames sent before it, as a socket's does.
- **The connect end is not told it was closed.** It sees `disconnected` and tries again, as a new peer. Keeping a
  program out is the application's.
- Tested in `AcceptTest`: over each transport, a last reply that arrives, the other client's link kept, and the closed
  client back as a new peer; over UDS and TCP, a peer that does not read cut off at the bound.

**Since built (2026-12-22): liveness**, G4 of the engine's slice 7. A machine or router that died left a TCP link up at
both ends until something was sent, and then until TCP gave up.
- **Both ends of an accepted link over TCP send a beat** when they have sent nothing for `Link.BEAT` (10 s), and drop the
  link when not one byte has arrived for `Link.SILENCE` (30 s). The accept end's peer is `lost`; the connect end is
  `disconnected`, and tries again. Both are fixed, not settings: an end whose silence is shorter than the other's beat
  would drop every idle link.
- **It is elektro-Q's**, `TcpTransport.liveness(beat, silence)`, off unless asked for. A beat is an empty frame, which
  the transport never hands on. It is there and not in `-link` because only the transport sees bytes arrive: a large
  message on a slow line is not silence, and neither is a peer whose last message is still being handled.
- **TCP only.** Over UDS and in-VM the other end is on this machine, and its going is seen at once. A spawned child's
  link does not have it either, for the same reason.
- **Both ends need it.** A program built before this sends no beats, so an accept end built since drops it after 30 s
  of idling, and it connects again.
- Tested in `TcpLivenessTest` (elektro-Q: a silent peer, two idle ends, a slow frame, a busy listener) and
  `LivenessTest` (a relay between two runtimes that goes silent with its sockets open; an idle link kept).
- **Found, and fixed with G2** (§5.6): a connect end's dial had no bound of its own, and waited for a machine that is
  gone as long as the system does, 20 s or more.

**Tests:**
- `AcceptTest` (6, new), hand-written wirings:
  - one server and two clients over in-VM, UDS and TCP, each client answered alone, `sendAll` reaching both, and one
    client leaving while the other goes on;
  - a client that carries a topic the server does not, refused naming it, its required end failing its start;
  - a peer's queue of 0, reported as `Overflow`;
  - a connect end not required, started before its server, its message held and sent once welcomed.
- `CarriesTest` (4, new): the hello's lines, a peer that hears less, each mismatch naming its topic, and minors read as
  each compatibility says.
- `PeersTest` (5, new), compiled and run as `SpawnTest` is:
  - the server's and the client's generated ends;
  - one generated server answering each of two generated clients alone;
  - a `Peer` handler with no accept end, a `Peer` on a component, and a carried record that is not intrabuf, each
    refused.
- **The spawner** (`-acceptance-spawn`) accepts as `peers` and connects to itself as `self`, over UDS. It sends an
  `Echo` up and hears the `Echoed` its `Echoer` sends that peer alone, on the JVM and natively, with no reachability
  config.

### 5.6 Q24, drafted for ruling (2026-12-22); ruled A (the author, 2026-12-23)

**The question:** how does a runtime connect to several others of one kind, a number its deployment chooses, and talk to
each alone? The knowledge engine's replicas need it for slice 7's W5 (its G1). Replica 2 of three opens a link to 0 and
one to 1 (its N-15: the higher number connects to the lower, one link a pair, used both ways), and accepts any from
above it.

#### What exists, which narrows the choices

- **A `@Connect` is one link to one address.** Repeating it gives a fixed number, each written out. A replica's number
  of links is its own number, so one program would need none, one or two of them.
- **What goes up is broadcast.** A daemon sends on the topic itself, and every connect end that carries the topic takes
  it. What comes down is published on the topic itself too, so nothing says which link it came by.
- **The accept side already has all of this.** `Peer`, `PeerSender` and a handler's second parameter name one link of
  many. Their messages are on topics of the end's own (`Peers.from`, `Peers.to`), not on the carried topic.
- **A topic crosses one way** (`Network.peerEnds`, `Link.End`, `Carries`). Replicas are equals: any of them may lead, so
  `Append` goes up a link when the higher number leads and down it when the lower does. **The engine's proposal does not
  mention this, and could not carry its own messages without it.** A connect end needs the rule:
  on one topic both ways, it would send out again what it had just heard. On `from` and `to` topics that cannot happen.
- **A connect end writes on the sender's thread.** Its subscriber is inline and writes to the socket while it is open.
  To a peer that has stopped reading, that holds the sending daemon: for `Link.SILENCE` (30 s) if the peer's machine has
  gone, and for as long as it lasts if the peer is only stuck, since it still sends beats. One stuck follower would stop
  its leader's heartbeats to the other. An accept end has a queue and a writer per peer, so it holds up no one.
- **A connect end that is refused never tries again,** since two programs that do not match will not come to. Among
  replicas upgraded one at a time that is not so: the other is restarted with the new build, and nothing would
  connect to it.
- **A setting's key must be known when the runtime is compiled.** An unknown key is a usage error, which is why Q22
  refused settings keyed per instance.

#### The options

- **A. A connect end declared many, whose links are peers.**

  ```java
  @VexelRuntime(name = "shard-replica")
  @Accept(name = "replicas", over = TCP)
  @Connect(name = "peers", to = "replicas", many = true, required = false,
           up = {AskVote.class, Append.class, ...}, down = {AskVote.class, Append.class, ...})
  public final class ShardReplica { ... }

  @Daemon
  final class Replicator {
      Replicator(PeerSender<Append> append) { ... }

      @Subscribe void append(Append a, Peer from) { ... }      // by either end
  }
  ```

  `connect.peers.addresses=tcp:10.0.0.1:7401,tcp:10.0.0.2:7401` gives one link per address. A daemon uses the types it
  uses on an accept end, and does not see which side opened a link.
- **B. The engine's proposal.** `@Connect(count = n)`, `connect.peers.count`, `connect.peers.<i>.address`, and a new
  sender that names an end by its number.
  - The keys depend on the count, which Q22 ruled out.
  - A daemon then has two of everything: a handler with a `Peer` and one with a number, a `PeerSender` and the new
    sender, for the same message, by which side opened the link.
  - It still needs the one-way rule lifted.
- **C. No change.** Two `@Connect`s, neither required, each message sent to both with the number it is for, and dropped
  by the other. Every record batch crosses the network once per replica that does not want it, and the one-way
  rule refuses it all the same, unless each message has a second type for the other direction.

#### Recommendation: A. Ruled as recommended (the author, 2026-12-23)

It adds one attribute and one setting, and no type.

| | Decided how | Why, and what else it could be |
|---|---|---|
| **1. Declared** | `many = true`. Not a count | The source has no number worth writing: it is in the addresses. `@Spawn` has one because its instances need nothing else said |
| **2. Launched** | `connect.<name>.addresses`, a list split on commas. No addresses, no links. `connect.<name>.address` is refused for a many end, and `addresses` for a single one | One setting, known when compiled. None is ordinary: replica 0 connects to no one, and neither does a server on its own |
| **3. Named** | Link *i* is `Peer(<name>, i, "")`, keyed `<name>-<i>` in `LinkState`, *i* its place in the list from 0. **It keeps its name when it reconnects**, unlike an accept end's peer. `Peer.at(name, i)` makes it | A replica must be able to speak first, before it has heard anything to take a `Peer` from. Given the lower replicas in order, *i* is the replica's number |
| **4. Both ways** | A many end, and an accept end, may carry an **edge** up and down. A single connect end still may not, nor may any end carry a state both ways | Nothing on `from` and `to` topics can be sent back by mistake. A state has one owner across a link, as now |
| **5. Sending** | `PeerSender` sends down accept ends and up many ends. Each link has a queue of `outbox` and a writer of its own, and a full one is reported as `Overflow` | As an accept end's, so one stuck peer holds up no one. A single connect end is left as it is |
| **6. While it is down** | What is sent to a link that is not connected is **dropped**, as for an accept end's peer that has gone. What was queued when it dropped is dropped too | Raft sends again whatever still matters, and up to 256 stale batches arriving at once would only slow a follower's return. *Else:* hold them, as a single connect end does |
| **7. Refused** | Tried again at the longest backoff, and logged when the reason changes. A single end still stops | A cluster upgraded one machine at a time heals by itself |
| **8. Required** | As Q22 has it: holds for each link. The engine says `required = false` | Replicas start in any order. Required, replica 2 would not start until 0 and 1 had |
| **9. Closed by a daemon** | `PeerSender.close(peer)` drops the link, and it is tried again with the backoff it had, not from the start | For a peer that fails the replicas' key (N-14). Else a wrong key would be tried four times a second |

**What a daemon must still do itself:**
- **Learn which replica an accepted peer is.** An accept end's `Peer` has a number of its own. The engine's first
  message between replicas proves the key and says its number, in both directions.
- **Check the end.** A runtime with several accept ends carries the same topics on each, so a client could send an
  `Append`. The engine's plan has its handlers check `Peer.end()` already (its §9).

**What it costs:**
- `Connect.many`; `Model.End.many`; the reader and its refusals;
- `Network`: the one-way rule narrowed, a many end counted as somewhere a `Peer` comes from;
- the generator: `Peer` handlers mailed from many ends that carry the topic down, `PeerSender`s over those that carry it
  up, the `addresses` key;
- `-link`: the accept end's peer queue and writer taken out of `Acceptor`, for both to use; a connector of many;
  `Carries` matching a topic by name and direction; a type registered once when it goes both ways;
- `Peer.at`.

The hello and what is on the wire do not change. Neither does any end declared today.

**Shown by:**
- `CarriesTest`: an edge both ways matched, and refused when the other end carries it one way;
- `PeersTest`, compiled and run: a daemon with one handler and one sender over both an accept end and a many end; a
  state both ways refused; a single connect end's edge both ways still refused;
- `ManyTest`, hand-written wirings, over each transport:
  - three runtimes joined as replicas are, each telling each of the others something of its own, started in every order;
  - no addresses;
  - one killed and back under the same `Peer`, what was sent meanwhile not delivered;
  - one that stops reading, the others still answered in time;
  - one refused, then restarted with a build that matches, and connected.

#### What it leaves open

- **G2, several addresses for one link** (built since, below). It is the other meaning of a list, tried in turn until one answers, and it
  belongs to a single end. It can take `connect.<name>.address=a,b` without meeting `addresses`. Its shorter backoff and
  a bound on the dial (§5.5, *liveness*) would serve many ends too: until then, a machine that is gone holds an
  attempt for as long as the system waits.
- **Changing the addresses while running.** The engine's set of replicas is fixed while it runs (its N-7). Roles that
  come and go are the clusters plan's.
- **Finding peers by name.** Still the clusters plan's, as Q23 left it.

#### Built (2026-12-23)

As ruled:
- **`-link`.** `Link.connect(host, name)...openMany(addresses...)` gives a `Connectors`: a link per address, each a
  `Peer.at(name, i)`. Each has one connection after another (`Attempt`, taken out of `Connector`) and, while it is
  welcomed, a queue and a writer (`PeerQueue`, taken out of `Acceptor`). An accept end and a single connect end behave
  as before. Nothing on the wire changed.
- **The ends' lists.** An accept end and a many end may list an edge both ways; `Carries` matches a topic each way it
  goes. An accept end that only hears a topic refuses a peer that would hear it too.
- **The processor.** `@Connect(many)` and `Model.End.many`. A `Peer` handler is mailed from each end that brings its
  payload in, and a `PeerSender` sends on each end that takes its payload out. So one with no accept end is accepted
  when a many end lists it, and refused, naming the list, when none does.
- **`connect.<name>.addresses`** is the many end's one setting. The other kind's setting is refused at the start, and
  so is an address given twice, which would be two links to one.

**What the ruling left to the build:**
- **Nothing that came over a link is heard before its `connected`,** so a daemon that hears a message has heard the link
  is up.
- **`Overflow`'s count outlives a connection,** since the peer does.
- **A required many end with no addresses starts.** Required holds for each link, and there are none.

**Tests:**
- `ManyTest` (17, new), hand-written wirings joined as replicas are:
  - each telling each other something of its own, both ways over one link a pair, over in-VM, UDS and TCP, and
    started in each order;
  - no addresses;
  - one gone and back under the same name, what was sent meanwhile not delivered;
  - one that does not read, its queue reported full and the other answered in time;
  - one refused, then restarted to match, and connected; one required and refused, its runtime's start failed;
  - one a daemon closes, tried again later each time;
  - the other kind's setting and an address given twice, refused; a single end's topic both ways, still refused.
- `PeersTest` (5 more), compiled:
  - the generated ends;
  - three runs of one program, one handler and one sender between them, each hearing each other;
  - a single end's topic both ways, a many end's state both ways, and a `Peer` handler no end brings anything to, each
    refused.
- `CarriesTest` (1 more): a topic both ways matched each way.

**Not shown:** a native run. The spawner's accept and connect ends cover the same generated shape natively, but no
native sample declares a many end yet.

#### Several addresses for one link (G2, built 2026-12-23)

The engine's client is given every server of a cluster, and only the leader accepts. So a single connect end takes a
list, `connect.<name>.address=a,b,c`, or `.at(a, b, c)`:
- **Tried in turn,** from the first, with no wait before the next. After a round in which none welcomed it, it waits. It
  is one link still: one `LinkState`, one outbox, and `Connector.address()` says where it is.
- **A drop is tried again where it was,** since the network is the commoner cause. A server that has gone refuses the
  dial, and the next is tried at once.
- **A refusal passes to the next address,** and is `refused`, for good, once every address has refused it one after
  another.
- **`connect.<name>.backoff`** (`500ms`) is the longest wait between tries, 5 s without it. A many end takes it too.
- **A dial over TCP has 2 s** (`Link.DIAL_BOUND`, by elektro-Q's new `TcpTransport.connectTimeout`), **and the hello 5 s**
  (`Link.ANSWER_BOUND`). It was as long as the system waits, and 30 s. This holds for every connect end.

Tested in `AddressesTest` (7: the one that accepts found, then the next when it stops, with what was sent between them
delivered; one that answers no dial, one that connects and says nothing, and one that refuses, each passed; refused by
all; the backoff; no address) and elektro-Q's `TcpConnectTimeoutTest`. `Connect(many)` differs in what a list means: a
link to each, against one link to whichever welcomes it.

### 5.7 Q25, drafted for ruling (2026-12-23); ruled A (the author, 2026-12-23)

**The question:** how does a daemon open and close an accept end? The knowledge engine needs it for slice 7's W7 (its
G5). Its N-13 has the port `clients` open only on the replica that leads, so that a proxy's plain TCP check, or a client
trying its addresses in turn (§5.6, G2), finds the leader by which port accepts. The engine says what it needs and not
how. Everything below about how is this draft's.

#### What exists, which narrows the choices

- **An accept end listens from `started` to the runtime's close.** One that cannot listen fails the start.
- **A daemon acts by sending.** It is handed senders and never the end itself, so what it does can be tested by what it
  sent. `PeerSender.close(peer)` is a send too, and takes its place after the sends before it.
- **`Listening(end, address)` says where an end listens,** as a state keyed by the end. Nothing says it no longer does.
- **An accept end's peers are closed at once** when the runtime closes: what is queued for them is dropped. One closed by
  a daemon is written what it was sent first, within 2 s.
- **elektro-Q's listener closes its port and its connections together.** It cannot stop accepting and keep them.

**Found and fixed on the way, in elektro-Q** (they need no ruling):
- **A check that leaves by a reset was logged as a fault, with a stack trace,** each time. HAProxy's plain check leaves
  so. A connection reset before it said anything is now no fault. One that closes was already silent.
- **A closed port could not always be listened at again at once.** The close returned while the listener might still be
  taking in a last connection, which was then left open, and the port with it. 12 to 18% of immediate reopenings failed;
  now none of 3,000 do. (`TcpProbeTest`.) The UDS transport's loop is written the same way and has not been measured.

#### The options

- **A. The end is told by a message.**

  ```java
  @VexelRuntime(name = "shard-replica")
  @Accept(name = "clients", over = TCP, open = false)       // closed until a daemon opens it
  @Accept(name = "readers", over = TCP)
  public final class ShardReplica { ... }

  @Daemon
  final class Replicator {
      Replicator(Sender<Listen> listen) { ... }

      void leads()   { listen.send(new Listen("clients", true)); }
      void follows() { listen.send(new Listen("clients", false)); }
  }
  ```

  `Listen(end, open)` is a state of the runtime's own, keyed by the end: what it should be, latest wins. Sent twice, it
  does nothing the second time. `Listening` answers with what it is.
- **B. The daemon is handed the end.** A new constructor parameter, such as `@End("clients") AcceptEnd`, with `open()`
  and `close()`. A failure to listen is a throw where the daemon can catch it. But binding and draining happen on the
  daemon's thread, a daemon under test needs a stand-in, and the processor learns a new kind of parameter.
- **C. No change.** The end always listens, and a follower refuses each peer at its hello or its login. A proxy's plain
  check then sees every replica's port open, and sends clients to followers. The engine's N-13 rejected this.

#### Recommendation: A. Ruled as recommended (the author, 2026-12-23)

It adds one attribute and one message.

| | Decided how | Why, and what else it could be |
|---|---|---|
| **1. Declared** | `open = false`: it does not listen until told. The default is as now. Any accept end may be told to close, whichever it began as | The setting in the source says what a fresh start does. A replica starts as a follower |
| **2. Checked** | `open = false` where no part sends `Listen` is a compile error: it could never open. A `Listen` naming an end the runtime lacks is logged as an error, and does nothing | The name is a value, so the processor cannot see it. *Else:* B, where it is in an annotation |
| **3. Closing** | It stops accepting **at once**. Each peer is then written what it was sent before, within 2 s, and is `closed`. What a peer sends after is not heard | A proxy moves on as soon as the port refuses, and a client can be told why first: send it that, then `Listen(…, false)`. *Else:* drop them all at once, as the runtime's close does |
| **4. Opening again** | On the same address, once the last peers are gone, so within 2 s of closing. Peers are numbered on, never again from 1 | A `Peer` held from before then means no one, not someone else |
| **5. It cannot listen** | When told to open while running: tried again, from 250 ms up to every 5 s, until it can or is told to close. Logged when the reason changes | A leader with its port taken should not stop: the port may come free, and another replica may take over. *Else:* fail the runtime, which its parent restarts |
| **6. Told at the start** | An end with `open = false` binds its port once at the start and lets it go. If it cannot, the start fails | Else a follower with a wrong address, or a port another program has, says so only when it first leads. *Else:* only check the address is well formed |
| **7. Reported** | `Listening(end, address, why)`: `address` is empty when it does not listen, `why` says what stopped it, empty when it was told to | A daemon, and a test, can wait for it. It adds a component to a record the engine reads by `address()` and never makes |

**What a daemon must still do itself:**
- **Tell its clients before it closes the end,** if they should know why. A client sees a dropped link and tries its
  next address either way.
- **Not lean on the port for safety.** A replica that has lost the lead but does not know it still has its port open.
  The engine's lease is what stops it answering.

**What it costs:**
- `Accept.open`, `Model.End.open`, and the two checks;
- `Listen`, and `Listening.why`;
- `Acceptor`: its listener made and dropped any number of times, with one thread of its own that binds, drains and
  retries, so no daemon waits on a socket;
- elektro-Q: a listener that stops accepting and keeps its connections, for TCP, UDS and in-VM.

The hello and what is on the wire do not change.

**Shown by:**
- `ListenTest`, over each transport:
  - closed at the start, opened, closed and opened again, a client with two addresses following the one that is open;
  - what was sent to a peer before the close is delivered, and a peer that does not read holds it up 2 s at most;
  - told to open and close faster than it can: it ends as last told;
  - a port taken when told to open, and listened at once it is free; taken at the start, the start fails;
  - checks that connect and leave, by closing and by reset, log nothing and are no peer;
- `PeersTest`, compiled: a daemon that opens its end; `open = false` with no one to open it refused.

#### What it leaves open

- **Pausing without closing:** keep the peers there are and take no more. Nobody has asked for it. `Listen` could say it
  later.
- **Which daemon may.** Any that takes a `Sender<Listen>`. Two that do get the note any keyed state with two writers does.

#### Built (2026-12-23)

As ruled:
- **`Listen(end, open)`**, a keyed state marked `@Local`, and **`Listening`** with its `why`.
- **`Acceptor`** makes a listener, with its own conduit, each time it opens. One thread of its own opens, drains and
  retries, so telling it holds up no daemon. What a daemon says in its own `@Started` is heard.
- **`@Accept(open)`**, `Model.End.open`, `.openAtStart(false)` in the wiring, and the refusal of an end nothing can open.
- **elektro-Q:** `Transport.stopAccepting` and `Conduit.stopAccepting`, for TCP, UDS and in-VM.

**What the ruling left to the build:**
- **A `Sender<Listen>` in a runtime with no accept end** is a compile error too.
- **`why` is what the system said,** the innermost cause, such as `java.net.BindException: Address already in use: bind`.
- **A peer that says hello as the end closes** has its link dropped at once, so it goes on to its next address.

**Found and fixed on the way:**
- **UDS and in-VM had, by their code, the race measured over TCP** (above): a connection arriving as the listener closed was left open, its client
  waiting on nobody. Both now take it in whole or drop it.
- **An accept end over UDS deleted whatever socket file was at its path,** another program's live one too. elektro-Q
  already clears one that nobody answers at, and now that is all that is cleared.
- **An accept end over TCP that could not listen hid why:** saying where asked the listener for a port it did not have.

**Tests:**
- `ListenTest` (17, new): what the draft lists, over each transport where the transport matters, and an address taken at
  the start with the program that has it still listening after.
- `PeersTest` (3 more), compiled: a daemon that opens its end as it starts, and the two refusals.
- elektro-Q: `StopAcceptingTest` for each transport, and `TcpProbeTest`.

**Not shown:** a native run, and a real proxy. The checks in `ListenTest` and `TcpProbeTest` stand in for one: they connect
and leave, half by a reset and half by closing.

---

## 6. Non-goals

- Changing `vexelray-framework` or any application on it. That is the later migration (§4.2), with its own plan.
- Runtime discovery of anything. Profiles are found on the processor path at compile time. The binary contains
  plain generated Java, as now.
- Keyed or dynamic daemons. A daemon is fixed at compile time. More of something is more runtimes (§2.6).
- Moving atchung, elektro-Q or intrabuf. The runtime depends on `atchung-core` as `-core` already does, and only
  `-link` depends on the wire.
- Designing the knowledge engine's protocol, storage or cluster beyond what §2.7 needs to show the runtime fits.

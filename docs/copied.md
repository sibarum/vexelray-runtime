# What was copied, and where it departs

Every file `vexelray-runtime` took from `vexelray-framework` (or from `vexelray`), the commit it came from, and every
place it departs from its source. The later migration (clean-slate plan §4.2) started here: diff each source forward
from the commit named, port anything fixed in the framework since, and treat each departure as a decision, not drift.

**Source commit:** `vexelray-framework` `3aded73` (`develop`, 2026-11-17), read with `git show`, so the framework's
uncommitted work at the time is not in these copies.

**Diffed forward to `5bbb48e`** (2026-12-06, the framework migration's M0): every copied source compared with
`vexelray-framework` at that commit. One fix ported: `Timer`'s *a closed timer drops what it is asked* (`65fb61e`),
with its test, so `Timer` and `TimerTest` now name `65fb61e` as their source. Not ported, each for its reason: the
processor's `Declarations` exempting the framework's own starter from `returnsAnInterface` (`918b92b`), a rule the
runtime does not have (ruled out 2026-11-29); `@VexelApp(startsHidden)` with `Window`, `VexelApplication` and `Wiring.startsHidden()`
(`31cb143`), which are the GUI's; `BuildInfo`, `StackCheck` and `BuildBill`, unchanged since `aa8f0e1`.

**Closed 2026-12-08** (the framework migration's M6). The migration is done: since M2 and M4 the framework has no
copy of anything listed here, because it takes these classes from the runtime, so there is nothing left to diff
forward and **these files are the code now, not copies**. The last check: every `vexelray-framework` commit after
`5bbb48e` is the migration's own (M0–M5), and the copied `vexelray-gui` files below were not changed in that
repository between `4e5555ae` and their deletion there at M4, so nothing fixed at a source is unported. A fix now
lands here. The headers' *Copied from* lines and the departures below stay as the record of where each file came
from and why it differs.

## Rewrites applied to every copy

These are mechanical and are not repeated per file:

- `dev.vexelray.framework.api` → `dev.vexelray.runtime.api`; `dev.vexelray.framework.core` and the generic half of
  `dev.vexelray.framework.shell` → `dev.vexelray.runtime.core`.
- `Shell` → `Host` in the static doors (`Inboxes`, `Jobs`, `Sources`, `Destinations`) and in the tests. `Host` keeps
  `Shell`'s accessor names, so when the framework migrates, `Shell extends Host` and these calls are unchanged.
- `AppInfo` → `RuntimeInfo` in the tests and in `Faults`.
- `dev.vexelray.diag.Diagnostics.dropped` → the runtime's own `Diagnostics.dropped`, the same contract, so `-core`
  depends on JDK + atchung only.
- `@VexelApp` → `@VexelRuntime` in javadoc references.
- Each file's first line names its source; a `// Departs:` line, where present, says what changed beyond the above.

## `vexelray-runtime-api`

| File | Source | Departs |
|---|---|---|
| `All`, `Closer`, `Component`, `ConditionalOnType`, `Destination`, `Hears`, `MainThread`, `Provides`, `Publishes`, `Setting`, `Source`, `Stability`, `Subscribe`, `Withers` | `-api` | Repackaged only. `MainThread`'s javadoc is rewritten as the profile's flag (R2, ruled 2026-11-28). |
| `Configuration`, `package-info` | `-api` | Links point at `@VexelRuntime`; `package-info` says "hook registrations" where it said "a frame-stage array". `Configuration` gains `daemons()`, beside `components()`. |
| `Default` | `-api` | Says "run mode" where it linked `RunMode`. |
| `OnMode` | `-api` | `RunMode[] value()` → `String[] value()`, checked against `Profile.modes()` (plan §3.3, option a). |
| `Job` | `-api` | `lane()` added, for named job lanes (components.md §14, question 2). |
| `View` | `-api` | `window()` and the frame-tick wording moved to the GUI profile's view driver (plan §2.3, Q3). `LANE` is `"<view>"`, not `"<gui>"`. |
| *Not copied:* `RunMode`, `VexelApp`, `Draw`, `BeforeFrame`, `FrameStage` | | GUI (plan §1.1). |
| *New:* `VexelRuntime`, `Daemon`, `Superseded`, `Hook`, `Started`, `Stopping`, `Stopped` | | Ruled as drafted, 2026-11-28 (Q10, Q11). So are `Local`, `Deadline` and `IdempotencyKey` (Q16). `VexelRuntime` mirrors `@VexelApp`'s `name`/`formerNames`/`starters`. |
| *New:* `Bindable`, `Owned`, `Live`, `Derive`, `Changed` | | Bindings plan §2, drafts for ruling (BQ8 on the names). |
| *New:* `Local`, `Deadline`, `IdempotencyKey` | | Clean-slate plan §2.5's spellings, drafts for ruling (Q16), so the processor has something to read. |

## `vexelray-runtime-core`

| File | Source | Departs |
|---|---|---|
| `Timer`, `Stalled`, `MainThreadBeat`, `WakeSource` | `-core` | Repackaged only. `Timer` and its test from `65fb61e` (diffed forward, 2026-12-06). |
| `Disposer` | `-core` | Since 2026-12-17 the lanes are no longer resources in it: `Host` stops them (`quiesce`: the jobs' subscriptions, the last tick, the lanes) before the first resource is closed, so no component is closed while a handler of its own runs (`CloseOrderTest`). The generated wiring registers a component with its lane (`register(part, lane)`), and one whose lane is still inside a handler after the bound is left open and logged; everything else is closed. |
| `Watchdog` | `-core` | `watch(stalls, shortest)`: more to watch than the lanes, each by its own timeouts (a runtime's daemons, plan Q20); `heartbeat(every)`, a line in the log saying it is looking and what is stalled. |
| `Lanes` | `-core` | `jobs(String lane)` added: a named job lane is a bounded pool of its own (cores threads, idle threads let go), its group under the job lane's, closed with the rest. |
| `Ask`, `Answer` | `-core` | Links to `CloseRequested` became `{@code}` (Q5). |
| `Launch` | `-core` | `RunMode` → `String mode`: `SESSION` (was `WINDOWED`) and `FIXED` (was `FRAMES`), plus a reserved `--mode=<name>` for a profile's other modes. |
| `Crew` | `-shell` | Closed by the logic's own thread after its last tick, and delivers nothing once the close has given up on the lanes (`Logic.abandon`), 2026-12-17. |
| `Senders`, `Absences`, `Sources`, `Destinations` | `-shell` | The rewrites above only. |
| `UncleanExits` | `-shell` | Public since 2026-12-06 (migration plan D17), with what the GUI's start and `Headless` call; logs as `runtime.crash`. Unchanged at the framework's `a5c48f3`. |
| `InputRecording`, `Replay` (2026-12-06, from `a5c48f3`, migration plan D15) | `-shell` | In `-core` beside `Host`, which holds the recording (`--replayable`, `Host.REPLAYABLE`), its `again` and a public `replay()`. `Replay` runs on a `Host`: the run says how to build its parts again (`Host.replayHost`, `Host.rebuild`: `config` and `run` here, which the GUI's host overrides with `CONFIG` and `MODEL`), and says "the same sends" where it said "widget writes". `HeadlessHost`'s replay host has the same settings file and stages. Copied with `ReplayTest`, on a `Host`. |
| `Logic` | `-shell` | Flushes the components' bindings after each tick that ran to quiescence, in the order of their reads (`adopt`, `again`, `afterTick`; bindings plan B0). A tick with nothing delivered and no flush owed runs as before. |
| `Jobs` | `-shell` | `reply` and `effect` overloads taking a named job lane; the old ones run on the shared lane. `Host.jobLane(lane)` counts a named lane's jobs in `owesNothing`. |
| `Inboxes` | `-shell` | The `CloseRequested` addressing is cut until Q5. |
| `Faults` | `-shell` | Public, with a public `install(RuntimeInfo)`, so any host installs it. |
| `Host` | `-shell` `Shell` | The generic half: launch, info, bus, timer, senders, disposer, lanes, job lane, owed, `--logic`, inboxes, settings (`--key`, `-D`, then the overridable `stored(key)`, then the default). New: `lifecycle()`, `daemons()`, `start()`, `close()`'s ordered stages, `stages()` for a subclass's own. `startComponents()` keeps its name. New for bindings: `bindingGraph()`, a component's `bindings(...)`, and `start()` checking the graph first. New for links (R5a): `stop()`, `stop(status, why)`, `stopStatus()`, `closing(hook)`. |
| `Wiring` | `-shell` | Two phases, `config(Host)` and `run(Host)`, for the headless profile; the window's members stay in the GUI's. New for R5b: `runtime(name)` and `runtimes()`, what `--runtime` picks from; `settingKeys()`, its own and its children's. |
| `RuntimeInfo` | `-shell` `AppInfo` | `name`, `formerNames`, `settingKeys`; the window's title and size stay in `AppInfo`. |
| `BuildInfo` (2026-11-30, from `aa8f0e1`) | `-shell` | Whole, `name`, `built` and `notices` kept so a windowed host's About window reads the same record (Q6, ruled 2026-11-30). `frameworkIssues()` became `issuesOf(part)`, since the runtime names nothing of the framework's (`GuardsTest` refused the constant); a windowed host asks it for the framework's tracker. Added: `runtimeIssues()`, the runtime's own. `Wiring.build()` returns it, `UNKNOWN` by default, as the framework's shell does. |
| `Diagnostics` | `vexelray` `vexelray-diagnostics` | `dropped`, `recorded`, `reset` only. |
| *Not copied:* `Heard` | `-shell` | It is what `Frames` (the GUI's headless test runner) hands back; it belongs with `-testing`. |
| *New:* `Lifecycle`, `Daemons` | | Plan §2.4, §2.9. `Daemons` flushes a daemon's bindings after each batch, at its opening and as the close begins, and paces each daemon by its `Pacing` (Q20): a timed park after every batch, a batch limit, and what the watchdog asks of it (`stalled()`). `settle(bound)`: each open daemon delivers what is queued, for a link closing its children (R5a). |
| *New:* `Pacing` | | Plan Q20: a daemon's frame, batch limit and watchdog timeouts. |
| *New:* `Bindings`, `BindingGraph` | | Bindings plan B0. `Bindings.Change` (equals, or identity for `@Bindable(identity = true)`) is BQ6. |

Tests copied with their classes: `LanesTest`, `WatchdogTest`, `TimerTest`, `DisposerTest`, `LaunchTest` (modes as
strings), `LogicTest`, `JobsTest`, `SourcesTest`, `DestinationsTest`, `UncleanExitsTest`. All pass unchanged in
substance.

## `vexelray-runtime-model`

Ported, not copied: the rules moved off javac `Element`s onto the model (clean-slate plan §2.10), so each file is a
rewrite that keeps its source's rules and messages. **Source commit:** `vexelray-framework` `65fb61e` (`develop`,
2026-11-21), later than the commit above, so a diff for the migration starts there.

| File | Source | Departs |
|---|---|---|
| `Resolution` | `-processor` `Graph` | Reads the model. Modes, roots and refusals are the `Environment`'s, not `RunMode`'s and `Framework`'s; the runtime's refusals (`Environment.RUNTIME_REFUSED`) name the runtime's `Senders`, `Lanes` and `Disposer`, and executors by name only (no assignability without javac). `ComputeQueue` (T3.1) and the `Shell` refusal are the GUI's, left for its profile. A recipe may take a main-thread value when it is `@MainThread` itself (plan §2.3's one-direction rule; `Graph` refused it outright, under T7.1). New: daemons (no part, no inbox, portable or local injection, one `@MainThread` daemon), lifecycle hooks (§2.9), and `@OnMode` spelling (§3.3 (a)). |
| `Network` | `-processor` `Channels` | Reads the model. The close hearers (`CloseRequested`) and the widget package are the GUI's, left for its profile. New: the portability rules on payloads (§2.5) and the binding rules (bindings plan §4.1). |
| `Planner` | `-processor` `Generator` | The decision half: what is built, in which phase and modes, in which order, from what. Phases are names compared by index. |
| `Generator` | `-processor` `Generator` | The writing half, over a `Plan`, returning the source instead of writing through a `Filer`. The GUI's members (window, build bill, bus graph text, close and answer hearers, icon, views, draws) are left for its profile. Daemons are new. A recipe answering null is passed on, guarded, and reported through `Absences` naming what takes it, as the framework did. `topics()` is sorted by name, so two front ends meeting channels in different orders write the same wiring. Destinations are written as `Generator.destination` wrote them. Bound state is refused by name (bindings B2). |
| *New:* `Model`, `Environment`, `Part`, `Param`, `Type`, `Value`, `Channel`, `Mailbox`, `Hook`, `Bound`, `Plan`, `Problem`, `Rule`, `Where` | | The model's data, its outcome, and a profile's rule over it. |

## `vexelray-runtime-spi`

`Profile` gains `rules()` (a profile's checks over the model) and `environment()` (its facts as the model reads
them). `Check` stays as the javac half of the split, for what only a Java body shows.

## Not copied yet

From the processor, as of 2026-11-30: only these, each on purpose. (`BuildBill` came in on 2026-11-30, with Q6.)

- **`Report`**, by design: the runtime reports through the model's `Problem`s and javac's `Messager`/`Trees`, and
  counts nothing.
- **`Declarations.returnsAnInterface`**, left out (the author, 2026-11-29): it refuses a `@Provides` returning a public
  record or a concrete class of the application's own, and the runtime's T2.6 tells an author to provide a record of
  immutable values, which both samples do. T2.6 stands; a provider may return a record or a concrete class.

Everything else generic is copied (below), and what is GUI stays the GUI profile's (clean-slate plan §1.4).

## `vexelray-runtime-processor`

| File | Source | Departs |
|---|---|---|
| `Reader` | `-processor` `Graph`, `Declarations`, `Channels`, `Topics`, `Mirrors` (their reading halves) | A rewrite: declarations become the model, and the reader refuses only what is about how a declaration was written (one constructor, a `@Subscribe` of one parameter, a hook taking nothing). Parts and configurations are read in name order, since a round's order is javac's. A channel's kind is read from its initializer's `Topic.state`/`Topic.edge` through `Trees`, as `Channels.kindWritten` did; one with no source to read is an edge. Deep immutability is `Shareable`'s (below). Destinations and bound state, refused by name at first, are read since (below, and the bindings plan §7.3). |
| `RuntimeProcessor` | `-processor` `VexelProcessor` | The round logic only: entries chosen through `Profiles`, the whole program checked in the round its entry is seen, a library at the last round. No GUI vocabulary; the build bill is the `Reader`'s (below). Its `init` installs `BodyCheck`, as `VexelProcessor` installed `StepCheck`. A note from the reader no longer stops the wiring; only an error does. |
| `BuildBill` (2026-11-30, from `aa8f0e1`) | `-processor` | Repackaged only. The `Reader` reads it into the model's `Build` (Q6, ruled 2026-11-30), which `Generator` writes as `build()`, as the framework's `Generator` wrote it; with none, the framework's note. The `Reader` also holds the entry's name to the bill's `installer.id` and its `formerNames` to `installer.replaces`, as the framework's `Declarations` holds `@VexelApp`'s, for any entry annotation. |
| `BodyCheck` (2026-11-29) | `-processor` `StepCheck` (unchanged since `3aded73`) | Its generic half: the body reader (`EFFECTS`, `PACKAGES`, `PURE_FILE`, the `ANALYZE` listener, `follow`, `overridable`, `Body`, `effectOf`), a ledger's steps with T4.5's `@Publishes` check and its converse (`Sent`, `Sends`, `Finder`, `named`, `unsent`), and a `@Component`'s deliveries (T5.8). Cut as the GUI's: `@Draw`, display functions, handlers handed to `Gui`, and a view's deliveries. A daemon's deliveries are not held to T5.8: its own thread is where blocking work belongs. Added: a `@Derive` method (bindings plan §2.4), held like a display function (every effect, sends, shared state, `exact` following) and confined like a step; `SENDS` gains `Owned.set`/`update`; a note for a `@Changed` hook writing a state its class derives from (BQ5). `Mirrors` and `Topics.name` are inlined. Errors go to `Trees.printMessage`, since there is no `Report`. Kept as found: an effect is matched by method name through supertypes, so a static helper named like a listed method (`wait`) is refused as that method. |
| `Shareable` (2026-11-29) | `-processor` `Shareable` | The generic half: the GUI's handles and values accepted by contract (`Node`, `Feed`, `ImageSdg`, `TechniqueView`, `Paint`/`Role`/`Ink`) and the drawn-state rules are cut, to be a profile's trusted value types. Read by `Reader` into the model's `Value`: `unshareable` is `why` (state that stays: a provided value, a job's field), and the new `uncrossable` is `crossing` (a payload, T2.4). Replaces the reader's own-fields check. |
| `RecordWithers` (2026-11-29) | `-processor` `RecordWithers` | `@Generated` names `RuntimeProcessor`. Run from `RuntimeProcessor.process` in the round the record is seen, as `VexelProcessor` ran it. |
| `Unresolved` (2026-11-29) | `-processor` `Unresolved` | The runtime's parts, a daemon added, read by annotation name; errors to the `Messager`. Run at the head of each round: a type the wiring reads that does not resolve stops the checks and the wiring for that build. |
| `Declarations` (2026-11-29) | `-processor` `Declarations` | The generic shape checks, read by annotation name. Cut as the GUI's: `@Draw`, `@BeforeFrame`, `@MainThread`'s refusal (the model's, by profile), `@VexelApp`'s starters, icon, names and second app. Cut as the `Reader`'s or the model's already: constructor counts, a configuration's no-arg constructor, a job with no `run`, a `@Subscribe`'s parameter count, a destination's shape. Not ported: `returnsAnInterface` (above, ruled out). Adapted: `@Subscribe` is a daemon's too, a capacity of 0 is the default, `@Setting` binds any part's constructor, a daemon is one kind only (`@Daemon`'s javadoc promised it), `@Job(lane)` is held to the lane rules, and the reserved lanes are the runtime's, `logic` and `job`. |
| `Reader`, 2026-11-29 | | A daemon's `@Subscribe` may take a `Superseded` after the message, read into `Mailbox.superseded` and handed the delivery's by the generator; anywhere else it is refused by name. `Superseded` and `@Daemon` described this since R2, and the reader refused it until `DeclarationsTest` found it. |
| Tests | `-processor` `StepCheckTest`, `WithersTest`, and `VexelProcessorTest`'s T4.5 and T5.8 sections | `StepCheckTest` and `WithersTest` as they were, run with `RuntimeProcessor`. The T4.5 and T5.8 cases ported onto `-testing`'s `Compilation` as `LedgerAndDeliveryTest`, the bus-graph assertion and the view's case left out. `DeclarationsTest` is new, one case per ported check, since the framework's were spread through `VexelProcessorTest`'s app harness. |
| `Reader`, later | | Destinations as components.md section 12 shapes them (`open`, `write(C, M)`, `close(C)`, `run(Q, C)` when also a `@Source`), and a source's `run(request, closer)` and `stop`, as `Channels.destination` and `Generator.destination` read and wrote them. |

## `vexelray-runtime-host`

| File | Source | Departs |
|---|---|---|
| `StackCheck` (2026-11-30, from `aa8f0e1`) | `-shell` | The logger is `runtime.stack`. `Headless` runs it before anything starts, unless spawned in another's JVM (whose class path its parent checked): a part that differs is a warning, a module of the runtime's own ends the start with `Headless.STALE` (3, the framework's `EXIT_STALE`). Copied with `StackCheckTest`, unchanged. |
| `Logs` (2026-12-06, from `a5c48f3`, migration plan D13) | `-shell` | Public, for the GUI's host to call. Takes `RuntimeInfo` for `AppInfo` (it read only the name), and is handed how to redirect native standard error (a `Predicate<Path>`), which was `NativePlatform.redirectStandardError`: the runtime names no OS binding, and a console process has one. `Headless` runs it unless spawned, right after the launch is parsed and before `StackCheck`, which now follows it as `VexelApplication`'s order has it. *New:* `LogsTest`. |
| `Relaunch` (2026-12-06, from `a5c48f3`, migration plan D17) | `-shell` | `current` and `awaitPredecessor` are public, for the GUI's host; the logger is `runtime.relaunch`. `Headless` waits for a predecessor right after `Logs`, before the settings are read, and `HeadlessHost.relaunch()` is how to start the process again. Copied with `RelaunchTest`, unchanged. |
| `BugReport` (2026-12-06, from `a5c48f3`, D17) | `-shell` | Public, with what the GUI's prompt calls. Its `system` takes `UncleanExits.Ended`, which is `-core`'s copy (above), now public and logging as `runtime.crash`: not in the plan's D17, and already the runtime's since the skeleton. `Headless` keeps a marker outside an automation or test run (`vexelray.bugReport`, as the GUI's prompt reads it, with `write` for its `ask`), and for an earlier run that left one, with nobody to ask, writes the report beside the log and says where. Copied with `BugReportTest`, unchanged. |

## `vexelray-runtime-home`

From `vexelray-gui`, not the framework (framework migration plan D14, 2026-12-06): what an application keeps between
launches, JDK only, so `vexelray-gui-core` and an application's `-core` take it without the runtime's lanes and bus.

| File | Source | Departs |
|---|---|---|
| `AppHome`, `Settings` (from `4e5555ae`) | `vexelray-gui-core`'s `dev.vexelray.gui.core.app` | Repackaged to `dev.vexelray.runtime.home`. `Settings` drops gui-core's `@Stability` (the class and every member `FROZEN`, `open` `EXPERIMENTAL`). Copied with `AppHomeTest` and `SettingsTest`, unchanged. `HeadlessHost` answers `Host.stored` from it, opened by `Headless` before the first phase, after adopting a former name's folder as `VexelApplication` does. |

## `vexelray-runtime-automation`

From `vexelray-gui`'s `vexelray-gui-automation` (`4e5555ae`), not the framework (framework migration plan MQ5, 2026-12-06):
the automation socket, its protocol, and the verbs with no window in them, so `ottermate` drives a headless runtime as
it drives a window. Repackaged to `dev.vexelray.runtime.automation`; what the GUI's verbs call from another package is
public. `vexelray-gui-automation` still has its own copies, and keeps them until it is rebuilt on this.

| File | Source | Departs |
|---|---|---|
| `AutomationServer` | the same | The background run's tray, presence, announcements and hold are a `Desk` handed in (`AutomationServer.desk`), not vexelray-os's `BackgroundRun`, so the runtime names no OS binding; a headless run has `Desk.NONE`, and nobody checks in. The runtime's `Diagnostics`. `help <verb>` is read from the commands served. |
| `Commands` | the same | Three more defaults, `help`, `changes` and `fields`, which `Schema` reads, so the server holds no list of the GUI's verbs. |
| `Schema` | the same | Its verbs are the served `Commands`' help lines, plus `hand`; only `hello`'s fields are its own. |
| `Hearing` | the same | Its wait is a constant of its own (30 s, the GUI driver's `await`). |
| `Discovery` | the same | `AppHome` is `-home`'s. |
| `Sockets`, `Capability`, `BusGraph`, `Replays`, `Timeline` | the same | The package. |
| `Requests` | the framework's `Driver` (`8cbebe2`) | Only how a launch asks for sockets: the flag, the property, then `VEXELRAY_AUTOMATION`; and `automation.available`. |
| Tests | `AutomationServerTest`, `SocketsTest`, `HearingTest`, `DiscoveryTest`, `BusGraphTest`, `ReplaysTest`, `SchemaTest` | Those that drove the GUI's `Windows` drive `RuntimeCommands` or a stand-in; the cases of the GUI's own verbs (the recorder, the loop, the unbuilt domains) stay with it. |
| *New:* `RuntimeCommands`, `RuntimeDriver`, `Desk` | | The runtime's verbs (`settle`, `replay`, `bus graph`, `hear`, `log`, `mark`, `stop`), and what opens them for a `Host`. `Domains`, the GUI's table of unbuilt verbs, stays the GUI's. |

## `vexelray-runtime-testing`

| File | Source | Departs |
|---|---|---|
| `Compilation` | `-processor`'s `VexelProcessorTest` harness | Any processors on the class path, or those named; a diagnostic is read back at its source line. |
| `ProfileTableTest` | `-processor`'s `FrameworkTableTest` | A base over the `Profile` SPI, for every profile. |
| *New:* `Golden`, `Models` | | |

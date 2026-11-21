# What was copied, and where it departs

Every file `vexelray-runtime` took from `vexelray-framework` (or from `vexelray`), the commit it came from, and every
place it departs from its source. The later migration (clean-slate plan §4.2) starts here: diff each source forward
from the commit named, port anything fixed in the framework since, and treat each departure as a decision, not drift.

**Source commit:** `vexelray-framework` `3aded73` (`develop`, 2026-11-17), read with `git show`, so the framework's
uncommitted work at the time is not in these copies.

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
| `All`, `Closer`, `Component`, `ConditionalOnType`, `Destination`, `Hears`, `MainThread`, `Provides`, `Publishes`, `Setting`, `Source`, `Stability`, `Subscribe`, `Withers` | `-api` | Repackaged only. `MainThread`'s javadoc still states the GUI's refusal (T7.1); R2 rewrites it as the profile's flag. |
| `Configuration`, `package-info` | `-api` | Links point at `@VexelRuntime`; `package-info` says "hook registrations" where it said "a frame-stage array". |
| `Default` | `-api` | Says "run mode" where it linked `RunMode`. |
| `OnMode` | `-api` | `RunMode[] value()` → `String[] value()`, checked against `Profile.modes()` (plan §3.3, option a). |
| `Job` | `-api` | `lane()` added, for named job lanes (components.md §14, question 2). |
| `View` | `-api` | `window()` and the frame-tick wording moved to the GUI profile's view binding (plan §2.3, Q3). `LANE` is `"<view>"`, not `"<gui>"`. |
| *Not copied:* `RunMode`, `VexelApp`, `Draw`, `BeforeFrame`, `FrameStage` | | GUI (plan §1.1). |
| *New:* `VexelRuntime`, `Daemon`, `Superseded`, `Hook`, `Started`, `Stopping`, `Stopped` | | Proposed for R2's ruling (Q10, Q11). `VexelRuntime` mirrors `@VexelApp`'s `name`/`formerNames`/`starters`. |
| *New:* `Bindable`, `Owned`, `Live`, `Derive`, `Changed` | | Bindings plan §2, drafts for ruling (BQ8 on the names). |

## `vexelray-runtime-core`

| File | Source | Departs |
|---|---|---|
| `Watchdog`, `Timer`, `Disposer`, `Stalled`, `MainThreadBeat`, `WakeSource` | `-core` | Repackaged only. |
| `Lanes` | `-core` | `jobs(String lane)` added: a named job lane is a bounded pool of its own (cores threads, idle threads let go), its group under the job lane's, closed with the rest. |
| `Ask`, `Answer` | `-core` | Links to `CloseRequested` became `{@code}` (Q5). |
| `Launch` | `-core` | `RunMode` → `String mode`: `SESSION` (was `WINDOWED`) and `FIXED` (was `FRAMES`), plus a reserved `--mode=<name>` for a profile's other modes. |
| `Crew`, `Senders`, `Absences`, `UncleanExits`, `Sources`, `Destinations` | `-shell` | The rewrites above only. |
| `Logic` | `-shell` | Flushes the components' bindings after each tick that ran to quiescence, in the order of their reads (`adopt`, `again`, `afterTick`; bindings plan B0). A tick with nothing delivered and no flush owed runs as before. |
| `Jobs` | `-shell` | `reply` and `effect` overloads taking a named job lane; the old ones run on the shared lane. `Host.jobLane(lane)` counts a named lane's jobs in `owesNothing`. |
| `Inboxes` | `-shell` | The `CloseRequested` addressing is cut until Q5. |
| `Faults` | `-shell` | Public, with a public `install(RuntimeInfo)`, so any host installs it. |
| `Host` | `-shell` `Shell` | The generic half: launch, info, bus, timer, senders, disposer, lanes, job lane, owed, `--logic`, inboxes, settings (`--key`, `-D`, then the overridable `stored(key)`, then the default). New: `lifecycle()`, `daemons()`, `start()`, `close()`'s ordered stages, `stages()` for a subclass's own. `startComponents()` keeps its name. New for bindings: `bindingGraph()`, a component's `bindings(...)`, and `start()` checking the graph first. |
| `Wiring` | `-shell` | Two phases, `config(Host)` and `run(Host)`, for the headless profile; the window's members stay in the GUI's. |
| `RuntimeInfo` | `-shell` `AppInfo` | `name`, `formerNames`, `settingKeys`; the window's title and size stay in `AppInfo`. |
| `Diagnostics` | `vexelray` `vexelray-diagnostics` | `dropped`, `recorded`, `reset` only. |
| *Not copied:* `Heard` | `-shell` | It is what `Frames` (the GUI's headless test runner) hands back; it belongs with `-testing`. |
| *New:* `Lifecycle`, `Daemons` | | Plan §2.4, §2.9. `Daemons` flushes a daemon's bindings after each batch, at its opening and as the close begins. |
| *New:* `Bindings`, `BindingGraph` | | Bindings plan B0. |

Tests copied with their classes: `LanesTest`, `WatchdogTest`, `TimerTest`, `DisposerTest`, `LaunchTest` (modes as
strings), `LogicTest`, `JobsTest`, `SourcesTest`, `DestinationsTest`, `UncleanExitsTest`. All pass unchanged in
substance.

## Not copied yet

The processor's generic classes (`Graph`, `Declarations`, `Channels`, `Topics`, `Mirrors`, `Report`, `Unresolved`,
`RecordWithers`, `BuildBill`, the generic halves of `StepCheck` and `Shareable`) and their tests. R1 has them land as
internal code read against a throwaway copy of today's vocabulary; that is the next piece of R1.

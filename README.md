# vexelray-runtime

The VexelRay runtime model, for any jar or native-image binary: parts built once in an inferred order, components on
lanes, jobs, sources and destinations, **daemons** (the runtime's basic unit) with **lifecycle hooks**, a watchdog
and an orderly close; and **runtimes that spawn and link to each other**, in one JVM or as child processes, over
elektro-Q. `vexelray-framework` is its GUI profile (since 2026-12-08, the framework's
[runtime migration](../vexelray-framework/docs/plans/runtime-migration.md)): what an application writes for a window
is this runtime's vocabulary and processor with the framework's `GuiProfile`.

The plan is [docs/plans/clean-slate.md](docs/plans/clean-slate.md); its §4.0 says what is built. It was a clean-slate
implementation written in the framework's shapes so that the framework could move onto it; what was copied, and every
place it departs, is in [docs/copied.md](docs/copied.md). Bound state is planned in
[docs/plans/bindings.md](docs/plans/bindings.md), and placing runtimes across machines in
[docs/plans/clusters.md](docs/plans/clusters.md).

## Modules

| Module | What |
|---|---|
| `vexelray-runtime-api` | The vocabulary: `@Daemon`, `@Hook` and the built-in hooks, `@VexelRuntime`, `@Spawn` and `@Surface`, the portability drafts (`@Local`, `@Deadline`, `@IdempotencyKey`), the binding drafts (`@Bindable`, `Owned`, `Live`, `@Derive`, `@Changed`), and the framework's generic annotations. JDK-only. |
| `vexelray-runtime-core` | `Host` (the generic half of `Shell`), `Wiring`, `Lifecycle`, `Daemons`, `Bindings`, `BuildInfo` (what a runtime was built from), and the framework's lanes, tick, jobs, sources, destinations and watchdog. JDK + atchung. |
| `vexelray-runtime-model` | The wiring model (`Model`): parts, channels, bound state, spawns and the build as data; the checks on it (resolution, colour, channel, portability and binding rules, what each link carries, loops between daemons and states written from two threads); the construction `Plan`; and the `Generator` that writes it as a wiring. What every front end builds. JDK-only, processor path. |
| `vexelray-runtime-spi` | `Profile`: what a kind of executable contributes to the processor, its `environment()` and its `rules()` over the model. Processor path. |
| `vexelray-runtime-processor` | The annotation processor (`RuntimeProcessor`): reads declarations, `@Spawn`s and the build bill into the wiring model, reports its refusals at their Java elements, and writes the runtime's wiring. Also the profile loader and the built-in headless profile. |
| `vexelray-runtime-host` | `Headless`: runs a wiring, picks the runtime with `--runtime=<name>`, answers `--version`, checks the stack on the class path against the build (`StackCheck`), gives the main thread to a main-thread daemon, closes in order on a signal, and fires extra stages at named points. `Background`: the same runtime launched on a thread of its own, for a library that runs one in an application's process. |
| `vexelray-runtime-link` | Runtimes spawning runtimes: `Link`, a child in the parent's JVM or as a child process of the same binary over `uds` or `tcp`, one or a counted number of it (`@Spawn(count)`, `spawn.<name>.count`), its link states, restarts and outbox; and `Runtimes`, the two-runtime test harness. The only module that names elektro-Q. |
| `vexelray-runtime-testing` | For profile and runtime authors' tests: `Compilation` (compile with the processors, read diagnostics back by line), `Golden`, `ProfileTableTest`, `Models`. |
| `vexelray-runtime-acceptance` | The `greeter` runtime, compiled by the processor: three daemons, one writing a file and one on a loopback socket. Its tests run it as a JVM program and, with `-Pnative`, as a native binary, ask its `--version`, and stop it with a signal (Ctrl+C on Windows). |
| `vexelray-runtime-acceptance-spawn` | The `spawner`, which spawns the greeter as a child process of the same binary, or in its own JVM by a setting. Its tests run both, on the JVM and natively. |
| `vexelray-runtime-architecture` | Constant-pool guards (no GUI, engine or framework name in the runtime; elektro-Q in `-link` only) and the headless profile's table test. Test scope only. |

## Build

`vexelray-framework/bootstrap.sh` clones and installs the stack in order, this repository included (after
`atchung`). By hand:

```bash
mvn install
```

Needs JDK 25, and in the local repository: `vexelray-build-maven-plugin` 0.2.1-SNAPSHOT (every module is stamped with
its exact source, and `isolate` keeps platform code out), `atchung` 1.5-SNAPSHOT and `intrabuf` 0.1.4-SNAPSHOT.

```bash
mvn -Pnative verify -pl vexelray-runtime-acceptance,vexelray-runtime-acceptance-spawn
```

Builds the acceptance runtimes as native binaries, with no reachability config, and runs them. Needs GraalVM (with
`native-image`) as the JDK, and on Windows the MSVC build tools.

## Using it

Import `vexelray-bom` (from `vexelray-framework`) and name the runtime's libraries without versions: `-core` and
`-host` to run a headless runtime, `-link` to spawn one, `-processor` on the annotation processor path, and
`-testing` in test scope. A runtime built with `vexelray-build-maven-plugin`'s `identify` goal knows what it was built
from (`--version`, its start line); without it, it runs and says `source=unknown`.

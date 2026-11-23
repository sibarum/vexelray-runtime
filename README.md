# vexelray-runtime

The VexelRay runtime model, for any jar or native-image binary: parts built once in an inferred order, components on
lanes, jobs, sources and destinations, **daemons** (the runtime's basic unit) with **lifecycle hooks**, a watchdog
and an orderly close. `vexelray-framework` is to become its GUI profile.

The plan is [docs/plans/clean-slate.md](docs/plans/clean-slate.md). It is a clean-slate implementation that will be
refactored into `vexelray-framework`, so it is written in the framework's shapes: what was copied, and every place it
departs, is in [docs/copied.md](docs/copied.md).

## Modules

| Module | What |
|---|---|
| `vexelray-runtime-api` | The vocabulary: `@Daemon`, `@Hook` and the built-in hooks, `@VexelRuntime`, the portability drafts (`@Local`, `@Deadline`, `@IdempotencyKey`), the binding drafts (`@Bindable`, `Owned`, `Live`, `@Derive`, `@Changed`), and the framework's generic annotations. JDK-only. |
| `vexelray-runtime-core` | `Host` (the generic half of `Shell`), `Wiring`, `Lifecycle`, `Daemons`, `Bindings`, and the framework's lanes, tick, jobs, sources, destinations and watchdog. JDK + atchung. |
| `vexelray-runtime-model` | The wiring model (`Model`): parts, channels and bound state as data, the checks on it (resolution, colour, channel, portability and binding rules), the construction `Plan`, and the `Generator` that writes it as a wiring. What every front end builds. JDK-only, processor path. |
| `vexelray-runtime-spi` | `Profile`: what a kind of executable contributes to the processor, its `environment()` and its `rules()` over the model. Processor path. |
| `vexelray-runtime-processor` | The annotation processor (`RuntimeProcessor`): reads declarations into the wiring model, reports its refusals at their Java elements, and writes the runtime's wiring. Also the profile loader and the built-in headless profile. |
| `vexelray-runtime-host` | `Headless`: runs a wiring, gives the main thread to a main-thread daemon, closes in order on a signal, and fires extra stages at named points. |
| `vexelray-runtime-testing` | For profile and runtime authors' tests: `Compilation` (compile with the processors, read diagnostics back by line), `Golden`, `ProfileTableTest`, `Models`. |
| `vexelray-runtime-acceptance` | The `greeter` runtime, compiled by the processor: three daemons, one writing a file and one on a loopback socket. Its tests run it as a JVM program and, with `-Pnative`, as a native binary, and stop it with a signal (Ctrl+C on Windows). |
| `vexelray-runtime-architecture` | Constant-pool guards and the headless profile's table test. Test scope only. |

## Build

```bash
mvn install
```

Needs JDK 25, and `atchung` 1.5-SNAPSHOT (with `Pump.drain(max)`) and `intrabuf-runtime` 0.1.3 in the local
repository.

```bash
mvn -Pnative verify -pl vexelray-runtime-acceptance
```

Builds the acceptance runtime as a native binary and runs it. Needs GraalVM (with `native-image`) as the JDK, and on
Windows the MSVC build tools.

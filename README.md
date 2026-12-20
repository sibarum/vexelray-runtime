# vexelray-runtime

The VexelRay runtime: how any VexelRay program is put together, runs, shuts down, and talks to other programs, with
nothing about windows in it. You declare the parts of a program with annotations. An annotation processor checks
them and generates plain Java wiring, so there is no reflection, no classpath scanning, and a native-image build
needs no reachability config.

A **runtime** is a program built this way: a compiled set of parts plus a host process that owns the main thread.
The same model serves very different programs:

| Kind of program | How it uses the runtime |
|---|---|
| **A desktop application** | [`vexelray-framework`](../vexelray-framework) is the runtime's **GUI profile**. It adds only what a window needs (`@VexelApp`, `@Draw`, frame pacing, window messages, a `Shell` host). Everything else in a GUI app is this repository. |
| **A server or service** | [`vexelray-knowledge-engine`](../vexelray-knowledge-engine) runs a server runtime that spawns one shard-replica runtime per shard, in its own JVM or as child processes, from one native binary. |
| **A library that needs its own runtime** | `Background.launch` runs a runtime on its own thread inside someone else's application. The engine's `KnowledgeClient` and `KnowledgeEmbedded` work this way. |
| **A command-line tool or worker** | The built-in headless profile: `@VexelRuntime` and `Headless.run`. The [`greeter`](vexelray-runtime-acceptance) is a complete example. |
| **Another kind of executable** | Write a profile: its build phases, what its host hands out, its own annotations, stages and checks. |
| **Another language** | The generator works from a model, not Java source. Pontif's compiler is planned as a second front end. |

## A runtime in one screen

```java
@VexelRuntime(name = "greeter")
public final class Greeter {
    public static void main(String[] args) {
        Headless.host().driven(RuntimeDriver::open).runAndExit(new GreeterWiring(), args);
    }
}

@IntrabufMessage(name = "greeter.Line")
public record Line(@IdempotencyKey String id, String text) {
    public static final Topic<Line> TOPIC = Topic.edge(Line.class);
}

@Daemon
public final class Journal {
    private final JournalFile file;
    private BufferedWriter out;

    public Journal(@Local JournalFile file) { this.file = file; }

    @Started  void open()              { out = Files.newBufferedWriter(file.path()); }
    @Subscribe void line(Line line)    { out.write(line.text()); out.newLine(); }
    @Stopping void close()             { out.close(); }
}
```

`GreeterWiring` is generated. It builds every part in an inferred order, starts the daemons, delivers `Line`
messages to `Journal` on its own thread, and closes everything in reverse on Ctrl+C or a signal. The same program
answers `--version`, takes `--greeter.journal=<path>` from its `@Setting`s, builds natively, and can be driven by
`ottermate` with `--automation=0`. (Exception handling is left out above. The real class is in
[`vexelray-runtime-acceptance`](vexelray-runtime-acceptance/src/main/java/dev/vexelray/runtime/acceptance/Journal.java).)

## Documentation

Start with the guides; the plans are the design record.

| Guide | What it covers |
|---|---|
| [Concepts](docs/guide/concepts.md) | Parts (providers, components, jobs, sources, destinations, views, daemons), messages (state and edge topics), threads and lanes, the lifecycle, bound state, settings and modes, and what the processor checks |
| [Writing a headless runtime](docs/guide/headless.md) | The POM, an entry, daemons and payloads, running it, its command line, exit codes, native builds and automation |
| [Linking runtimes](docs/guide/links.md) | `@Spawn` (in-JVM or child process, counted), `@Accept` and `@Connect` for peers, what a link carries, `LinkState`, `Background`, and testing with `Runtimes` |
| [Profiles and front ends](docs/guide/profiles.md) | Making the runtime serve a new kind of executable: the `Profile` SPI, custom lifecycle stages, the model, and testing a profile |
| [Status](docs/status.md) | What is built, what waits on whom, and the open questions |

| Design record | |
|---|---|
| [docs/plans/clean-slate.md](docs/plans/clean-slate.md) | The runtime's plan, milestones R0–R6, and every ruling with its reasons |
| [docs/plans/bindings.md](docs/plans/bindings.md) | Bound state: `@Bindable`, `Owned`, `Live`, `@Derive`, `@Changed` |
| [docs/plans/clusters.md](docs/plans/clusters.md) | Placing runtimes across machines (direction ruled, mostly not built) |
| [docs/copied.md](docs/copied.md) | Where each file came from in `vexelray-framework`, and where it departs (closed) |

## Modules

| Module | What | Who needs it |
|---|---|---|
| `vexelray-runtime-api` | The vocabulary: `@VexelRuntime`, `@Daemon`, `@Component`, `@Job`, `@Source`, `@Destination`, `@View`, `@Configuration`/`@Provides`, `@Setting`, `@OnMode`, the lifecycle hooks, `@Spawn`/`@Accept`/`@Connect`, the portability rules (`@Local`, `@Deadline`, `@IdempotencyKey`), bound state. JDK-only. | Every application |
| `vexelray-runtime-core` | `Host`, `Wiring`, `Lifecycle`, `Daemons`, `Bindings`, lanes, the tick, jobs, sources, destinations, the watchdog, `BuildInfo`. JDK + atchung. | Every application |
| `vexelray-runtime-flow` | `Flow`: an interaction written in one place, each step run where what it touches lives, on atchung's `Chain` ([flows.md](docs/plans/flows.md)); built by the generated wiring from a `@Flows` class. JDK + `-api` + atchung. | A program with flows |
| `vexelray-runtime-kron` | The timeline: `Timed<T>`, a bound state read by a view as a kronometer cell ([bindings.md](docs/plans/bindings.md) §5), and `Plays`, which plays a flow's `play` step, a kronometer `Motion`, and answers when it settles ([flows.md](docs/plans/flows.md) §7.5). Built by the generated wiring from a profile's `KronBridge` root. JDK + `-api` + `-flow` + atchung + kronometer. | A view that animates bound state, or a flow that plays a motion (the GUI profile) |
| `vexelray-runtime-home` | `AppHome` (the per-user `$HOME/.<name>/` directory) and `Settings` (its properties file). | Through `-host`; a GUI profile through its own host |
| `vexelray-runtime-host` | `Headless` (runs a runtime as a program), `Background` (runs one on a thread inside another program), logging, `StackCheck`. | A headless program |
| `vexelray-runtime-link` | Runtimes linked to runtimes: spawned children, accept and connect ends, `LinkState`, outboxes, restarts; and `Runtimes`, the test harness. The only module that uses elektro-Q. | A program that spawns or links |
| `vexelray-runtime-automation` | `RuntimeDriver`, the automation socket a headless runtime opens for `ottermate`. | Optional |
| `vexelray-runtime-processor` | The annotation processor: reads declarations into the model, reports refusals at their Java elements, writes the wiring. Holds the built-in headless profile. | Annotation processor path |
| `vexelray-runtime-model` | The wiring model as data, its checks, the construction `Plan` and the `Generator`. What every front end builds. | Processor path |
| `vexelray-runtime-spi` | `Profile`, `Stage`, `Check`: what a kind of executable contributes to the processor. | Profile authors |
| `vexelray-runtime-testing` | `Compilation` (compile with the processors and read diagnostics by line), `Golden`, `ProfileTableTest`, `Models`, and `KioskProfile`, a worked example profile. | Test scope |
| `vexelray-runtime-acceptance` | The `greeter` runtime, run on the JVM and natively. | This repository |
| `vexelray-runtime-acceptance-spawn` | The `spawner`, which spawns the greeter in-JVM or as a child process. | This repository |
| `vexelray-runtime-architecture` | Guards: no GUI, engine or framework name in the runtime; elektro-Q in `-link` only. Test scope. | This repository |

## Build

```bash
mvn install
```

Needs JDK 25, and in the local repository `vexelray-build-maven-plugin` 0.2.1-SNAPSHOT, `atchung` 1.5-SNAPSHOT and
`intrabuf` 0.1.4-SNAPSHOT. `vexelray-framework/bootstrap.sh` clones and installs the whole stack in order, this
repository included (after `atchung`).

```bash
mvn -Pnative verify -pl vexelray-runtime-acceptance,vexelray-runtime-acceptance-spawn
```

Builds the acceptance runtimes as native binaries, with no reachability config, and runs them. Needs GraalVM (with
`native-image`) as the JDK, and on Windows the MSVC build tools.

## Using it

Import `vexelray-bom` (from `vexelray-framework`) and name the runtime's libraries without versions. The
[headless guide](docs/guide/headless.md#the-build) has the full POM. A runtime built with
`vexelray-build-maven-plugin`'s `identify` goal knows what it was built from (`--version`, its start line); without
it, it runs and says `source=unknown`.

Public types are marked `@Stability`. `EXPERIMENTAL` means it works and its shape may still move; that is the mark
on everything until the v1 freeze pass reads it. The only `FROZEN` members today are `Settings`' accessors, carried
over from `vexelray-gui-core`. An unmarked public type is one nobody has reviewed yet.

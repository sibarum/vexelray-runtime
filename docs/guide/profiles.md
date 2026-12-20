# Profiles and front ends

The runtime's model (parts, messages, lanes, daemons, the lifecycle, links) is the same for every kind of program.
What differs between a windowed app, a headless server, a CLI tool or a kiosk is **what the host owns and what
happens around the daemons**. This guide covers the places that difference is declared, and the second axis of
reuse: describing a program in something other than Java annotations.

## Four layers, each with one place

| Layer | Who writes it | Where it lives | What it adds | What it can't do |
|---|---|---|---|---|
| **Profile** (compile time) | A kind of executable | The annotation processor path, found by `ServiceLoader` | Phases, what the host hands out, refusals, the settings source, the view driver, run modes, its own annotations, checks and lifecycle stages | Lift a refusal the runtime makes for every profile, or a portability rule |
| **Host** (run time) | The same kind of executable | A subclass of `dev.vexelray.runtime.core.Host` | The values it hands out, what the main thread does, when each of its stages fires | Build parts (the wiring does) or reorder daemons |
| **Starter** (compile time, shipped as code) | A library | A `@Configuration` listed in an entry's `starters` | Providers, components, jobs, sources, destinations, daemons, `All<T>` contributions | Be found without being listed |
| **Abstract daemon** (run time, shipped as code) | A library | A class a project's `@Daemon` extends | Hook and `@Subscribe` methods with shared behaviour: a log that opens and flushes, a listener that binds and stops | Be a daemon by itself |

The rules that keep them composable:

- **One entry, one profile per compilation.** The processor runs the profile whose entry annotation the compilation
  uses. `@VexelRuntime` selects the headless profile; `@VexelApp` selects the GUI's. Two entries in one compilation,
  or an entry whose profile is not on the processor path, is a compile error naming what is missing.
- **A library meant for several kinds of executable** is compiled with no entry, gets only the general checks, and
  ships as starters. The knowledge engine's shard parts are one such library, used by three runtimes.
- **A profile and its host are a pair.** The profile names its host and wiring base by string, so the host's own
  dependencies (a graphics stack, say) stay off the processor path. A table test holds the strings to the real classes.
- **Hosts extend `Host`, not each other.** `Host` owns the bus, lanes, timer, watchdog, disposer, settings, logic
  lane, daemons and lifecycle. A fix there reaches every kind of executable. The `Shell` fix of 2026-12-17 (stop every
  lane before closing any part) came from a GUI app and fixed headless runtimes too.

## The smallest extension: stages on the headless host

A kind of executable that needs different **stages** but not different **values** needs no host of its own. A CLI
tool that wants an `args-parsed` stage declares a hook annotation:

```java
@Hook("args-parsed")
@Target(ElementType.METHOD) @Retention(RetentionPolicy.CLASS)
public @interface ArgsParsed {}
```

At run time, `Headless` fires it at one of its named points (`LAUNCHED`, `CONFIGURED`, `BUILT`, `RUNNING`):

```java
Headless.host()
        .stage(new Lifecycle.Stage("args-parsed", Lifecycle.Order.FORWARD, Lifecycle.Failure.HALT), Headless.Point.LAUNCHED)
        .launch(new ToolWiring(), args);
```

The processor accepts a hook only for a stage its profile declares (`Profile.stages()`). The built-in headless
profile declares none beyond `started`, `stopping` and `stopped`, so a kind of executable with stages of its own
also needs a profile that declares them. That profile can be the headless one's table with `stages()` added.

## Lifecycle stages

A stage is declared once, on the profile, as a `dev.vexelray.runtime.spi.Stage`:

| Field | Means |
|---|---|
| `name` | Lower-case words joined by `-` |
| `reverse` | Whether its hooks run in reverse construction order |
| `haltOnFailure` | Whether a failing hook ends the start, or the rest still run |
| `hook` | The hook annotation's canonical name, meta-annotated `@Hook(name)` |
| `payload` | What it hands its hooks, or empty: `@WindowOpened void opened(WindowKey key)` |
| `each` | Fires any number of times after `started` (`Stage.each(...)`) instead of once |

An **each** stage, such as a window opened or a peer lost, is delivered to a daemon's or component's hook as a
mailbox, on its own thread or lane, in arrival order with its other mail. The processor recognises any annotation
carrying `@Hook`, so a new stage needs no change to the processor. The generated wiring registers each hook as a
direct method reference.

## Writing a profile

`dev.vexelray.runtime.spi.Profile`:

| Method | What it says | Headless | GUI |
|---|---|---|---|
| `entry()` | The entry annotation that selects it | `@VexelRuntime` | `@VexelApp` |
| `phases()` | Construction phases, in order. A part is built in the latest phase of anything it takes. | `config`, `run` | `config`, `model`, `gui`, `tree`, `window`, `attach` |
| `wiringBase()`, `phaseMethod(phase)` | The generated wiring's base class and the method each phase goes in | `Wiring` | the framework's wiring base |
| `hostType()` | The host the phase methods take | `Host` | `Shell` |
| `roots()` | What the host hands out: type, accessor, first phase, main-thread or not, local or portable | | the `Gui`, the window, ... |
| `handBacks()` | Host defaults a part replaces by providing its own | | |
| `refused()` | Types a part may not take here, each with its reason | | |
| `mainThreadForApplication()` | Whether application code may own the main thread | yes (one `@MainThread` daemon) | no |
| `settings()` | Where `@Setting` values come from | `host.setting(k, def)` | the same, over `Shell` |
| `views()` | How a `@View` is driven: its floor phase, what it may take, the drainer, whether on the main thread | none | the GUI thread, each frame |
| `trustedValues()`, `trustedHandles()` | Types accepted as shareable on their own contract: values everywhere, handles only where a value crosses | | `Paint`, `Role`, `Ink`; `Feed`, `ImageSdg`, `TechniqueView` |
| `addressed()` | Payloads that name an address, each by its accessor: what a flow's address trigger, `Flow.on(Trigger.class, "<address>")`, filters by. A profile that drives views also gets the `view` place for `Flow.tell` ([flows.md](../plans/flows.md) §7.4) | none | `Addressed::address` |
| `annotations()` | Annotations only this profile understands; under another profile each is a compile error | | `@Draw`, `@InWindow` |
| `modes()` | Run modes for `@OnMode` and the per-mode provider question | `session`, `fixed` | `session`, `fixed` |
| `stages()` | Lifecycle stages beyond the three built in | none | none yet |
| `rules()` | Checks over the **model**: every front end runs them | | `Shell` is the framework's; a close is answered |
| `checks()` | Checks over **Java bodies**: only the annotation processor runs them | | the icon, `@Draw`'s rules, view code |
| `members(...)`, `after(...)`, `target(...)` | Extra members and statements in the generated wiring, read from the entry's own annotation members | | `@VexelApp`'s window facts, draw registrations |

Register it on the processor path in `META-INF/services/dev.vexelray.runtime.spi.Profile`. The runtime's processor
then loads it. The application's binary never sees the profile, so nothing about it reaches native-image.

**A library's own trust** is not a profile's: a compilation runs one profile, and a library's parts are read again
under whichever entry lists them. A library vouches for its handles with `dev.vexelray.runtime.spi.Vouch`
(`values()`, `handles()`), registered in `META-INF/services/dev.vexelray.runtime.spi.Vouch` on the processor path,
and every compilation adds it to its trust whatever the profile. The knowledge engine's `knowledge-vouch` is one: a
daemon hands its open transaction to a job on a `@Local` topic.

**Worked examples:**
- **`KioskProfile`** in `vexelray-runtime-testing`: a made-up kind of executable, a screen of views. It has a
  `screen` phase between `config` and `run`, a `KioskHost` owning a main-thread `Screen`, views drained on the main
  thread, entry members read from `@Kiosk(title, fullScreen)`, and an annotation of its own, `@Paint`, whose check
  reads Java bodies. Read it first. The runtime's tests compile with it through `new RuntimeProcessor(new KioskProfile())`.
- **`HeadlessProfile`** in `vexelray-runtime-processor`: the built-in profile.
- **`GuiProfile`** in `vexelray-framework/vexelray-framework-profile`: a full real profile, with its host `Shell`.

## Testing a profile

- **`ProfileTableTest`** (`-testing`): extend it with your profile and your host on the test class path. It holds
  every string the profile names (host, wiring base, roots, accessors, stages) against the real classes.

  ```java
  final class KioskProfileTableTest extends ProfileTableTest {
      protected Profile profile() { return new KioskProfile(); }
  }
  ```

- **`Compilation`**: compile sources in-process with your profile's processor and read diagnostics back by line, or
  read the generated wiring with `generated(path)`.
- **`Golden`**: compare a generated wiring against a checked-in file. The framework's migration compared every
  consumer's wiring before and after this way.
- **`Models`**: build wiring models directly, for rule tests that need no Java source.

## One model, several front ends

The generator does not read javac elements. It takes a **model** (`vexelray-runtime-model`): plain Java data
describing the parts, the values each takes, the topics each hears and sends with their kinds, `All<T>` sets, modes,
spawns, bound state and lifecycle hooks. Every decision about the program is made on the model:

- phase inference and construction order;
- one provider per type per mode, `@Default` back-off, `All<T>`;
- the colour rules and main-thread values;
- the channel rules and portability rules;
- what each link carries;
- the profile's `rules()`;
- the generated wiring (`Plan`, then `Generator`).

**A front end builds the model.**

| Front end | Builds it from | Status |
|---|---|---|
| The annotation processor (`-processor`) | Java declarations, read through `javax.lang.model` | Built |
| Pontif's compiler | A Pontif program's static conductor topology, by calling `-model`'s API in-process | Planned, Pontif's work |
| By hand | Java that builds the model directly (`Models` in `-testing`) | Used by the runtime's tests |

What stays in a front end is only how the program was written: reading Java bodies, the shape of an annotation's
use, and how a source location is reported. The model carries an opaque location per element, so a refusal names the
Java element or the source line it came from. **A program from any front end gets the same refusals** for everything
on the model.

### How Pontif maps on

| Pontif | Runtime |
|---|---|
| A conductor (single-owner state, an inbox) | A `@Daemon` |
| `main`, the conductor pinned to the main thread | The `@MainThread` daemon on the headless host |
| Widgets, the per-frame cell fold | Components in the tick |
| `expr on Thread`, `… on Gpu` | A job on a named lane |
| `spawn Conductor over process` / `over host` | A spawned runtime |
| `[Result \| Unreachable]` on a remote seat | The deadline rule |
| The journal as the wire format | Intrabuf payloads |

The full mapping and its reasons are in [clean-slate.md](../plans/clean-slate.md) §2.10 and §2.11.

## What a new kind of executable looks like

| You want | You write |
|---|---|
| A new service or worker | Nothing new: `@VexelRuntime` and the headless profile ([headless.md](headless.md)) |
| A tool with its own startup stages | Hook annotations, a profile declaring them, and `Headless.stage(...)` |
| An executable with its own values or main-thread loop (a window, a screen, a device) | A profile, a `Host` subclass, and a wiring base. `KioskProfile` is the template. |
| A program described in another language | A front end that builds the model and calls the generator |
| Shared behaviour for many programs | Starters (a `@Configuration` listed by name) and abstract daemons |

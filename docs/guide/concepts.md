# Concepts

What a VexelRay runtime is made of, how its parts talk and run, and what the processor holds them to. This page is
the model. [headless.md](headless.md) builds a program with it, [links.md](links.md) connects programs, and
[profiles.md](profiles.md) makes it serve a new kind of executable.

Each annotation's Javadoc in `vexelray-runtime-api` is the reference: its full rules, and whether it is *checked and
generated* or only *checked*. The design reasons and rulings are in [clean-slate.md](../plans/clean-slate.md).

## The idea in four sentences

1. A program is a fixed set of **parts**, each declared with an annotation and built once by its one constructor.
2. Parts talk only by **messages**, typed records whose type names their channel.
3. An **annotation processor** reads the declarations at compile time, checks them, and writes a plain Java `Wiring`
   that builds the parts in an inferred order and connects their mailboxes.
4. A **host** runs that wiring: it owns the main thread, runs the lanes and daemons, fires the lifecycle stages, and
   closes everything in reverse.

Nothing is discovered at run time. The processor reads only the compilation it is given, plus types named by class
literal (`starters`) or by string (`@ConditionalOnType`). Annotations have `CLASS` retention, so nothing reflects and
native-image needs no metadata. The house rule is *a compile error beats a startup error beats a runtime error*.

## Parts

| Kind | Declared by | What it is | Where it runs |
|---|---|---|---|
| **Provided value** | `@Provides` method in a `@Configuration` class | A value the container builds once: a settings record, a resource, a type from another library | Built on the wiring's thread; not an actor |
| **Component** | `@Component` | An actor with state and mailboxes, reached only by messages | The logic lane's tick, or a named lane of its own |
| **Job** | `@Job` | Slow work: one `run(Request)` returns one `Reply`; no state | The job lane, a bounded thread pool |
| **Source** | `@Source` | Keeps producing from outside: a socket, a child process, a device. A job that sends while it runs | A thread of its own per run (`vexel-source-<name>`) |
| **Destination** | `@Destination` | Writes outside: a socket's sending half, a file, a terminal. With `@Source` on the same class, a two-way connection | A writer thread per connection |
| **View** | `@View` | Presentation: turns logic's messages into what a person or client sees, and back | Wherever the profile's view driver drains it (the GUI thread in a window) |
| **Daemon** | `@Daemon` | **The basic unit.** A thread of its own for the runtime's life, with a mailbox drained in arrival order | `vexel-daemon-<name>` |

One class is one kind. Every part has **one non-private constructor**, and its parameters are its dependencies.
Those parameters can be provided values, `@Setting`s, `Sender<T>`s for what it sends, `Owned<T>`/`Live<T>` for
bound state, and what the profile hands out. A part never holds another component: they talk by messages whether or
not they share a thread, so moving one to another thread costs capacity and never behaviour.

**Daemons are fixed at compile time.** No daemon is created while the runtime runs, and there are no keyed
instances. Work that varies is either more messages in one daemon's mailbox, or more runtimes
([links.md](links.md)).

### Providers and starters

```java
@Configuration
public final class StoreConfig {
    @Provides
    public Store store(@Setting(value = "store.dir", def = "data") String dir) { return Store.open(dir); }

    @Provides @Default                         // stands back if the application provides its own Clock
    public Clock clock() { return Clock.systemUTC(); }

    @Provides @OnMode("session")               // built only in that run mode
    public Banner banner(Greeting greeting) { ... }

    @Provides
    public Shelf shelf(All<Piece> pieces) { ... }   // every provider of Piece, in a stable order
}
```

- A provider is called **once**. Its result is passed on by reference.
- **Exactly one provider wins per type per mode.** A non-`@Default` provider beats a `@Default` one, and two
  non-defaults are a compile error naming both. `All<T>` collects every provider of `T` instead. `Optional<T>`
  accepts zero or one.
- A provider may return `null` to mean *absent*. Its dependents are still built and handed the `null`, and it is
  reported once as a warning.
- A `void` provider runs for its effect. A provider returning an `AutoCloseable` is closed at shutdown.
- `@ConditionalOnType("com.example.Thing")` keeps a provider or part only if that type is on the **compile**
  classpath. It is decided at build time, and a failed guard leaves no code at all.
- A **starter** is a `@Configuration` class named in the entry's `starters`. It is how a library contributes parts,
  and how a module lists the components, jobs, sources and destinations compiled in it
  (`@Configuration(components = ..., ...)`). Starters are **listed, not discovered**.

### Settings and modes

`@Setting("key")` on a parameter binds one configuration value, typed by the parameter at compile time. The
precedence, highest first:

1. `--key=value` on the command line
2. `-Dkey=value`
3. the user's settings file, `$HOME/.<name>/settings.properties` (`AppHome`, in `-home`)
4. the annotation's `def`

A missing or malformed value falls through to the next source. A bad `def` or an unsupported type is a compile error.

A **run mode** is chosen at launch. The headless profile has `session` (runs until stopped, the default) and
`fixed` (a bare positive count: run that many iterations, then exit); `--mode=<name>` picks any other the profile
declares. `@OnMode` restricts a part or provider to some modes. It is a startup branch in the generated wiring, and
the processor narrows each dependent to the modes its inputs exist in, saying so as a note.

## Messages

A **payload** is a record that declares its channel as a `static final Topic` constant. The parameter type of a
`@Subscribe` method, or the `T` of a `Sender<T>`, finds the channel, so there is no topic name to misspell. A
payload with no topic, or two, does not compile.

```java
public record Shout(String id, String text, @Deadline long deadline) {
    public static final Topic<Shout> TOPIC = Topic.edge(Shout.class);
}
public record Status(String path, int lines) {
    public static final Topic<Status> TOPIC = Topic.state(Status.class, Status::path);   // keyed by path
}
```

The topic's **kind** is its delivery policy:

| Kind | Means | Delivery |
|---|---|---|
| **Edge** (`Topic.edge`) | *Something happened.* | Every message, in order. A mailbox holds 64 by default (`@Subscribe(capacity)`); one more is a fault naming the topic. |
| **State** (`Topic.state`) | *This is true now.* | Latest per key wins; cannot overflow. A newer value supersedes an older one still waiting. |

Payloads are deeply immutable. A payload that may cross between runtimes is an intrabuf record
(`@IntrabufMessage`), so the same type travels over a link with no DTO layer.

`@TopicKind` repeats a topic's kind where a class file keeps it. A library of parts compiled in another module needs
it on its state topics, because a class file keeps no initializer and the processor would otherwise read the topic
as an edge.

### Hearing and sending

- `@Subscribe void on(Payload p)` declares a mailbox. A component may have any number; each is a mailbox of its own.
- `Sender<T>` in a constructor is how a part sends. It is never handed the bus.
- A component built on a ledger takes its `Inbox` and lists what it hears with `@Hears` and what its steps send with
  `@Publishes`, so the message graph is still declared.
- A job's request and reply are its `run` parameter and return type. A reply nobody hears is a compile error.
- A daemon's delivery may take `Superseded` as a second parameter and ask, between its own steps, whether a newer
  state for the key, its stop message, or the close is waiting.

## Threads

| Thread | Who runs there | Notes |
|---|---|---|
| **Main** | The host. Under the GUI profile, the window. Under the headless one, at most one `@MainThread` daemon, if declared. | A main-thread value can only be injected into main-thread code; a compile error otherwise. |
| **Logic lane** | Every component, in one **tick** of rounds, in an order fixed by the wiring | No two components ever run at once. `--logic=main` runs the ticks on the main thread. |
| **Named lane** | A component with `@Component(lane = "physics")` | Same rounds, its own thread: for heavy work, never for blocking. |
| **Job lane** | Jobs (`@Job(lane)` for a named pool) | Two requests may run at once; replies may arrive in either order. Not watched by the watchdog. |
| **Daemon** | Each daemon | Hooks and deliveries on its own thread, so its state needs no locks. |
| **Source / destination** | A thread per run or connection | A source's send waits for room, so a fast source is paced by its hearer. |

Component state asks for no synchronisation: a `volatile`, an `Atomic*` or anything from `java.util.concurrent`
in a component's fields is refused, as evidence something else touches it.

### Daemon pacing

After each batch a daemon parks until its next **frame**, so messages that arrive while it works wait for that
frame. A daemon with a quiet frame hears a lone message at once; a storm is taken a batch a frame. The shared frame
is 30 Hz headless and the display's frame under the GUI. A daemon changes its own:

```java
@Daemon(frame = "5ms", batch = 256)        // a replica under write load
@Daemon(frame = Daemon.BACK_TO_BACK)       // the next batch at once
@Daemon(stall = "30s")                     // a started hook that replays a large log
@Daemon(busy = "2s")                       // report a daemon that finds work waiting every frame for 2 s
```

The knowledge engine measured a 100 µs frame within 0.08 ms of a polling driver for a lone commit
([clean-slate.md](../plans/clean-slate.md), *R6a as built*).

## Lifecycle

| Stage | Hook | When | Order | Failure |
|---|---|---|---|---|
| `started` | `@Started` | After every part is built and every daemon runs, before any first delivery | Construction order, one at a time | Halts the start |
| `stopping` | `@Stopping` | When the orderly close begins, before the bounded wait ends in an interrupt | Reverse | Reported; the close continues |
| `stopped` | `@Stopped` | On the closing thread, after every daemon has ended, before parts are closed | Reverse | Reported; the close continues |

A daemon's `started` and `stopping` hooks run **on its own thread**. `@Daemon(after = Journal.class)` moves a
daemon's hooks after another's on the way up and before them on the way down. Hooks are found on superclasses, so a
library can ship an abstract daemon whose hooks do the common part. A subclass hook for the same stage overrides the
inherited one and calls `super` if it wants both.

A hook method takes nothing (or its stage's payload), returns `void`, declares no checked exception, and there is one
per stage per class. A profile adds its own stages through `@Hook` ([profiles.md](profiles.md#lifecycle-stages)).

**The close** (`Host.close`), in order:
1. The host's closing hooks run (a spawned child, for one, is closed first).
2. Every daemon is superseded, so a long delivery can return, and `stopping` fires.
3. The daemons end within their bound, then are interrupted. `stopped` fires.
4. The lanes quiesce: the jobs take no more requests, the logic lane runs its last tick to components that are all
   still open, and the lanes stop within their bound.
5. Parts are closed in reverse construction order.

A component whose lane is still inside a handler after the bound is left open and logged, never closed under it. A
watchdog backstop is armed first, so a close that wedges still ends.

**The watchdog** reports a lane or daemon that stalls. Sources, the job lane and a daemon blocked in a read are not
watched, because waiting is their job.

## Bound state

For **state**, and only for state, you can declare dependencies instead of wiring messages by hand. The full design
is [bindings.md](../plans/bindings.md).

```java
@Bindable
public record Written(int lines) {
    public static final Topic<Written> TOPIC = Topic.state(Written.class);
    public static final Written INITIAL = new Written(0);
}

@Daemon final class Journal {
    Journal(Owned<Written> written) { ... }        // the one writer: written.set(...), published once a batch
}

@Daemon final class Printer {
    @Derive static Progress progress(Level level) { ... }   // pure; re-run when an input changes
    @Changed void show(Progress now) { ... }                // after derivations, only when it changed
}
```

- **`Owned<T>`**: the one writer. Writes take effect at once for the owner and are published once, at the end of
  its batch, only if not `equals` to the last.
- **`Live<T>`**: a reader's view of the latest value, stable within a batch.
- **`@Derive`**: a static, pure function from states to a state. Its purity is checked on its body. Derivations
  form no cycle.
- **`@Changed`**: runs on the part's thread after its derivations, once per batch in which the value changed.

Edges stay `@Subscribe` and `Sender<T>`: *"save was pressed"* is a decision a part makes on purpose, not a fact to
derive. A bound value works the same whether its owner is on this lane, another daemon, or another runtime behind a
link.

## Portable daemons

A daemon must be correct over the wire, because the runtime it talks to may be another process or machine. The
processor holds every daemon to four rules:

| Rule | Spelled | Refused when |
|---|---|---|
| Payloads are intrabuf records | `@IntrabufMessage` on the record | A daemon hears or sends a payload that is not one |
| Every ask has a deadline | `@Deadline` on a request's component | A daemon asks a job with a request that has none |
| Anything that changes state takes an idempotency key | `@IdempotencyKey` on an edge's component | A daemon hears an edge with none (a state topic is idempotent by its key already) |
| Injection is portable or explicitly local | `@Local` on a constructor parameter | A parameter is neither an intrabuf record nor marked `@Local` |

`@Local` on a topic keeps it from crossing a link even when both sides use it.

## What the processor checks

Each refusal is a compile error at the Java element it is about. The main families:

- **Shape.** One constructor, final fields where required, `void` mailboxes with one parameter, no checked
  exceptions, one kind per class, annotation members spelled correctly (durations, modes, names).
- **Resolution.** Every parameter supplied. One provider per type per mode. `All<T>` not also taken as a plain `T`.
  No provider calling another directly.
- **Colour.** Main-thread values only into main-thread code. No component held by a provider or another component.
- **Channels.** Every payload has one topic. A job's reply is heard. Edge mailboxes are bounded. A state is not
  written from two threads. Loops of topics between daemons are noted, and refused when every daemon on the loop
  runs back to back.
- **Portability.** The four rules above.
- **Bindings.** One owner per bindable state, `INITIAL` present, unkeyed topic, no derivation cycle, pure
  derivations.
- **Links.** What each link carries, a state not written on both sides, a topic not crossing both ways, a counted
  spawn's carried-up state keyed ([links.md](links.md#what-a-link-carries)).
- **The profile's own** checks and refusals ([profiles.md](profiles.md)).

What a compile error cannot catch: method bodies in general (the processor reads declarations, with a few
body-reading checks such as `@Derive`'s purity), and a hand-written `Wiring`.

## The generated wiring

For an entry `Foo`, the processor writes `FooWiring` beside it, extending the profile's wiring base. It contains:

- constructor and provider calls, each in the phase its parameters put it in;
- each mailbox subscribed and each sender built;
- hooks registered as direct method references;
- an `if` per run mode where a part differs by mode;
- the runtime's `@Surface`: what it sends and hears, so a parent compiled elsewhere can check a link to it.

You can read it in `target/generated-sources/annotations`. A hand-written `Wiring` is still allowed, which is useful
in tests.

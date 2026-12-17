# Writing a headless runtime

A headless runtime is a program with no window: a service, a worker, a tool. This guide builds one, using the
[`greeter`](../../vexelray-runtime-acceptance/src/main/java/dev/vexelray/runtime/acceptance) acceptance runtime as the
worked example. Read [concepts.md](concepts.md) for the model behind each piece.

## The build

Import `vexelray-bom`, depend on the host, and put the runtime's processor on the annotation processor path. Add the
intrabuf processor too, because a daemon's payloads are intrabuf records.

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>dev.vexelray.framework</groupId>
      <artifactId>vexelray-bom</artifactId>
      <version>0.2.1-SNAPSHOT</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>

<dependencies>
  <dependency>                                   <!-- Headless, and with it -core, -api and -home -->
    <groupId>dev.vexelray.runtime</groupId>
    <artifactId>vexelray-runtime-host</artifactId>
  </dependency>
  <dependency>                                   <!-- optional: the automation socket for ottermate -->
    <groupId>dev.vexelray.runtime</groupId>
    <artifactId>vexelray-runtime-automation</artifactId>
  </dependency>
  <dependency>                                   <!-- optional: only to spawn or link to other runtimes -->
    <groupId>dev.vexelray.runtime</groupId>
    <artifactId>vexelray-runtime-link</artifactId>
  </dependency>
  <dependency>
    <groupId>sibarum.intrabuf</groupId>
    <artifactId>intrabuf-runtime</artifactId>
  </dependency>
</dependencies>

<build>
  <plugins>
    <plugin>
      <artifactId>maven-compiler-plugin</artifactId>
      <configuration>
        <annotationProcessorPaths>
          <path>
            <groupId>dev.vexelray.runtime</groupId>
            <artifactId>vexelray-runtime-processor</artifactId>
            <version>${vexelray.runtime.version}</version>
          </path>
          <path>
            <groupId>sibarum.intrabuf</groupId>
            <artifactId>intrabuf-processor</artifactId>
            <version>${intrabuf.version}</version>
          </path>
        </annotationProcessorPaths>
      </configuration>
    </plugin>
  </plugins>
</build>
```

Add `vexelray-runtime-testing` in test scope for `Compilation`, and `vexelray-runtime-link` for the `Runtimes`
harness ([links.md](links.md#testing-linked-runtimes)).

Optionally, run `vexelray-build-maven-plugin`'s `identify` goal, as this repository's parent POM does. The binary
then knows the exact commit it was built from, prints it on `--version` and its start line, and `StackCheck` can
compare the libraries on the class path against the build. Without it, the runtime says `source=unknown`.

## The entry

```java
@VexelRuntime(name = "greeter", starters = StorageStarter.class)
public final class Greeter {
    public static void main(String[] args) {
        Headless.run(new GreeterWiring(), args);
    }
}
```

- `name` is the runtime's identity: its home directory `$HOME/.greeter/`, its log names, its `--runtime` name.
  `formerNames` moves an old home directory to the new one after a rename.
- `starters` lists `@Configuration` classes from other modules or libraries. Nothing is discovered.
- `GreeterWiring` is generated beside the entry by the processor. A compilation has at most one entry; a library of
  parts compiled with no entry gets only the general checks and is listed as a starter by the runtimes that use it.

`Headless.host()` is the builder form, for options beyond the defaults:

```java
Headless.host()
        .driven(RuntimeDriver::open)                    // open the automation socket if the launch asks for one
        .runAndExit(new GreeterWiring(), args);
```

`run` and `runAndExit` exit the process with the runtime's status; `launch` returns it instead.

## Parts

The greeter has one of most kinds:

| Class | Kind | What it shows |
|---|---|---|
| `GreeterConfig` | `@Configuration` | `@Provides` with a `@Setting`, `All<Piece>`, an `@OnMode("session")` provider, a `void` provider run for its effect |
| `Printer` | `@Daemon` | `@Local` parameters, a `Sender<Shout>`, `@Started` sending an ask with a `@Deadline`, `@Subscribe`, `@Derive`, `@Changed`, `@Stopping` |
| `Journal` | `@Daemon` | Owns a file: opened in `@Started`, written per message, flushed in `@Stopping`. Owns the bound state `Written`. |
| `Listener` | `@Daemon` | A loopback socket bound in `@Started`, read on a thread of its own, sending `Line`s; closed in `@Stopping` |
| `Shouter` | `@Job` | `Shouted run(Shout)` on the job lane |
| `Counter` | `@Component` | On the logic lane; hears `Shouted`, sends `Tally` |
| `Meter` | `@Component` | Only derives: `Level` from the journal's `Written` |

A daemon in the shape most programs need, trimmed from the greeter's `Listener`:

```java
@Daemon
public final class Listener {
    private final int port;
    private final Sender<Line> lines;
    private ServerSocket server;

    public Listener(@Setting(value = "greeter.port", def = "0") int port, Sender<Line> lines) { ... }

    @Started
    public void bind() {
        server = new ServerSocket();
        server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
        new Thread(this::accept, "greeter-acceptor").start();   // reads off the daemon's thread
    }

    @Stopping
    public void close() { server.close(); }                      // ends the acceptor's read
}
```

Add `@Daemon(after = Journal.class)` when one daemon's `started` must follow another's, such as a listener that
binds only once the journal has opened and replayed.

And the payloads it hears and sends:

```java
@IntrabufMessage(name = "greeter.Line")
public record Line(@IdempotencyKey String id, String text) {      // an edge a daemon hears: needs a key
    public static final Topic<Line> TOPIC = Topic.edge(Line.class);
}

@IntrabufMessage(name = "greeter.Shout")
public record Shout(String id, String text, @Deadline long deadline) {   // an ask: needs a deadline
    public static final Topic<Shout> TOPIC = Topic.edge(Shout.class);
}
```

A daemon should not block in a read (an `accept`, a socket read) inside a `@Subscribe` method, because that holds its
mailbox. Read on a thread of its own, as the listener does, or declare a `@Source`. A source gets a thread per run,
an orderly stop, and back-pressure from its hearer.

### The main thread

The headless profile lends the main thread. At most one daemon may be `@MainThread`; the host runs its mailbox on
the main thread instead of starting a thread for it. Use this for a library with main-thread affinity, or a process
whose one job is a loop. Without one, the main thread waits for the close.

## Running it

```
java -cp ... dev.vexelray.runtime.acceptance.Greeter [options] [--key=value ...]
```

What `Headless` does, in order:

1. `--version` prints what the binary was built from and exits 0.
2. `--runtime=<name>` picks which runtime of a multi-runtime binary runs ([links.md](links.md#one-binary-many-runtimes)).
3. Parses the command line against the runtime's `@Setting` keys. An unknown key prints the usage and exits.
4. Configures logging, then checks the stack on the class path against the build.
5. Installs the fault policy, then opens the user's settings file.
6. Builds every part, starts the lanes and daemon threads, fires `started`, and opens the daemons' mailboxes.
7. Opens the automation socket, if the launch asked for one and the entry is `driven`.
8. Gives the main thread to the `@MainThread` daemon, or waits.
9. On SIGTERM, Ctrl+C or a stop, closes in order ([concepts.md](concepts.md#lifecycle)).

### Options every runtime takes

| Option | Effect |
|---|---|
| `--key=value`, `-Dkey=value` | A `@Setting` value. The settings file `$HOME/.<name>/settings.properties` is the third source; the annotation's default the fourth. `-D<name>.home=<dir>` moves the home directory. |
| `--version` | Print the build and exit 0 |
| `--runtime=<name>` | Choose a runtime in a binary that holds several |
| `--mode=<name>` | Choose a run mode the profile declares. A bare positive count selects `fixed`. The default is `session`. |
| `--log=<level>` | The log level |
| `--logic=main` | Run the logic lane's ticks on the main thread |
| `--automation=0` | Open the automation socket on a free port (needs `driven`); `automation.control` and `automation.diagnostics` open each capability alone |
| `--spawn.<name>.in=same\|child`, `--spawn.<name>.count=<n>` | Move or count a spawned child at launch ([links.md](links.md)) |

### Exit codes

| Status | Means |
|---|---|
| 0 | Closed in order |
| 1 | `CLOSE_FAILED`: a `stopping` or `stopped` hook failed |
| 2 | `USAGE`: the command line could not be read, or `--runtime` named no runtime |
| 3 | `STALE`: a module of the runtime's own on the class path differs from the build |
| 70 | `START_FAILED`: a `started` hook failed, or a fatal fault |

The watchdog reports a lane that makes no progress for 10 seconds (`Headless.STALL_THRESHOLD`) and a daemon past its
`stall` or `busy` bound.

## Native builds

A generated wiring is plain constructor calls and method references, so `native-image` needs no reachability
config. The greeter's `native` profile uses `native-maven-plugin`'s `compile-no-fork` goal with the entry as
`mainClass`:

```bash
mvn -Pnative verify -pl vexelray-runtime-acceptance
```

Its tests run the binary, ask its `--version`, and stop it with a signal (Ctrl+C on Windows). The knowledge engine's
shard runtime builds the same way and survives three kills mid-workload as a child process.

## Driving it with ottermate

With `.driven(RuntimeDriver::open)` and `vexelray-runtime-automation` on the class path, `--automation=0` opens a
socket on a free port and prints `automation: localhost:<port>`. `ottermate --launch <command>` reads it, and
`ottermate --app <name>` finds it through a discovery file. A headless runtime answers the runtime's verbs (`settle`,
`bus graph`, `log`, `mark`, `replay`, `stop`) and the ones every socket answers (`hello`, `help`, `hand`). The
`ottermate` guide is `vexelray-gui/docs/guides/ottermate.md`.

## Inside another program

`Headless` owns its process. To run a runtime inside an application that is not yours, use `Background`:

```java
try (Background client = Background.launch(new ClientWiring(), Duration.ofSeconds(30),
                                           "--connect.server.address=" + address)) {
    ...
}
```

It runs on a thread of its own and returns once the runtime runs. It installs no fault policy and no signal hook,
leaves logging alone, and never exits the process. So only `stop` or `close` ends it. Its watchdog still halts the
process on a stall.

## Testing

- **The processor's checks**: `Compilation.of(sources...).in(dir).run()` compiles in-process with the processors and
  reads back each diagnostic by line: `c.errorAt("2 non-private constructors", "class Panel")`.
- **A running runtime**: `Runtimes.of(new FooWiring()).hearing(Topic...).launch(args)` runs it on a thread of its
  own, records what its bus carries, and lets a test `publish`, `await` and `stop`
  ([links.md](links.md#testing-linked-runtimes)).
- **A hand-written `Wiring`** in a test is allowed, to build a part graph the processor would refuse or to test one
  part alone.

# Linking runtimes

Daemons are fixed at compile time, so a program gets **more of something** or **another process** by running more
runtimes and linking them. Two runtimes linked share topics: a message one sends arrives in the other's mailboxes as
if it were local. Links are in `vexelray-runtime-link`, the only module that uses elektro-Q. A runtime that links to
nothing never loads it.

There are two ways to link:

| | `@Spawn` | `@Accept` / `@Connect` |
|---|---|---|
| **Who starts whom** | The parent starts the child | Neither: the two programs are started apart |
| **Compiled** | Child before parent; the parent's processor reads the child's wiring | Apart; each end lists what it carries, checked when they connect |
| **Shape** | A tree: one parent, its children | A server and its clients, or any peers |
| **Used by** | The knowledge engine's server spawning its shard replicas | The engine's server accepting `KnowledgeClient`s |

The [`spawner`](../../vexelray-runtime-acceptance-spawn/src/main/java/dev/vexelray/runtime/acceptance/spawn/Spawner.java)
acceptance runtime uses all three annotations.

## Spawning

```java
@VexelRuntime(name = "server")
@Spawn(runtime = Shard.class, in = Spawn.In.CHILD_PROCESS, over = Spawn.Over.UDS, restarts = 3)
public final class Server { ... }
```

`runtime` names the child's entry, another `@VexelRuntime` compiled before this one, in its own module or
compilation. The parent's processor reads the child's generated wiring from its class file.

| Member | Default | Means |
|---|---|---|
| `in` | `SAME_PROCESS` | In the parent's JVM, or `CHILD_PROCESS`: a process started from the parent's own executable with `--runtime=<name>` |
| `over` | `LOCAL` (in-VM) | The transport: `LOCAL`, `UDS` or `TCP`. A child moved out of the JVM over `LOCAL` runs over `UDS`. |
| `restarts` | 0 | How many times a failed child process is started again, after a doubling backoff. An in-JVM child is never restarted: it fails with its parent. |
| `required` | `true` | A required child that fails to start fails the parent's start; one that ends on its own closes the parent in order with a non-zero status. Otherwise it is only reported. |
| `count` | 1 | Any other count runs that many instances (below) |
| `name` | the child's runtime name | The link's name: in its thread, log lines and `LinkState` |

**Moving it at launch.** Where a child runs is a deployment fact, so a setting overrides the annotation:
`--spawn.shard.in=same` or `--spawn.shard.in=child`, on the command line or as `-D`. The knowledge engine runs its
shards in-JVM in tests and as child processes in production from the same build.

**What happens:**
- The child starts in the parent's `started` stage, with its own daemons and watchdog.
- When the parent closes, the child closes first.
- A child process whose parent ends without asking closes by itself.
- A child process's output is relayed into the parent's, each line prefixed `[<name>]`.
- Settings reach the child from the parent's command line.

### Counted spawns

```java
@Spawn(runtime = Shard.class, in = Spawn.In.CHILD_PROCESS, count = 4)
```

The instances are named `shard-0` to `shard-3`, and `--spawn.shard.count=<n>` sets how many at launch. A spawn
declared with the default count of 1 refuses that setting, because the processor's checks depend on whether a spawn
may be many.

- An instance that declares `@Setting("spawn.instance")` or `@Setting("spawn.index")` is handed its name or number.
- A setting passed down may contain `{instance}` or `{index}`, filled in per instance:
  `--knowledge.dir=data/{instance}`. Write `{{` for a literal brace.
- What the parent sends down reaches every instance.
- A state carried **up** must be keyed, by the instance or by what each writes. Otherwise the parent would hold
  whichever instance spoke last, so the processor refuses it.
- Each instance has its own link, outbox and restarts, and `required` holds for each.

### A runtime that only runs spawned

`@VexelRuntime(spawned = true)` says a runtime never runs on its own. What its parts read that nothing in it owns,
and the replies it gives that nothing in it hears, are then notes in its own compilation, not errors. Every parent
that spawns it is held to them instead: a state the child reads that nothing in the parent writes is an error at the
`@Spawn`, saying which state and where to put it.

## One binary, many runtimes

A generated wiring that spawns overrides `Wiring.runtime(name)`, so one jar or native binary holds every runtime it
may become, following spawns as far as they go. `--runtime=<name>` picks one at launch, and an unknown name prints
the list. This is how a parent starts a child process from its own executable, and how one native build serves every
node role.

## Accepting and connecting

For programs built and started apart. One side accepts:

```java
@VexelRuntime(name = "server")
@Accept(name = "clients", over = Spawn.Over.TCP)
public final class Server { ... }

@Daemon
final class Sessions {
    Sessions(PeerSender<Reply> reply) { ... }

    @Subscribe
    void begin(Begin begin, Peer from) { reply.send(from, new Reply(...)); }   // answers that peer alone
}
```

The other connects:

```java
@VexelRuntime(name = "client")
@Connect(name = "server", to = "clients", up = Begin.class, down = Reply.class)
public final class Client { ... }
```

**What each end carries:**
- **The accept end** carries what its daemons say. A `@Subscribe` method that takes a `Peer` as its second parameter
  is carried up from peers, each message with the peer that sent it. The payload of each `PeerSender<T>` a daemon
  takes is carried down. `PeerSender.send(peer, m)` answers one peer; `sendAll(m)` sends to every peer that hears it.
- **The connect end** lists what it carries, `up` and `down`, because the other end is another program. When the two
  connect, the accept end compares the lists and refuses a mismatch, naming the topic.

**To several of one kind.** `@Connect(name = "below", to = "above", many = true, required = false, ...)` is a link to
each address in `connect.below.addresses`, split on commas, or to none. Runtimes that are equals, such as replicas, join
with one accept end and one of these:
- Each link is a `Peer`, and a daemon hears and sends exactly as it does on an accept end, with one handler and one
  `PeerSender` for both. Link *i* is `Peer.at("below", i)`, and keeps that name when it reconnects, so a daemon can speak
  first, once it hears the link's `LinkState` is `connected`.
- An edge may be in both `up` and `down`. A state may not.
- Each link has its own queue, reported as `Overflow` when full. What is sent to a link that is not connected is dropped,
  where a single connect end holds it.
- A refused link is tried again, so equals can be upgraded one at a time.
- An accepted peer has a number of the accept end's own. Which of the equals it is, it must say itself.

**Where:**
- An accept end listens at `accept.<name>.address`: `tcp:0.0.0.0:7400`, `uds:/run/x.sock` or `local:x`. Without that
  setting it uses a default for its `over`. It listens in `started` and closes in the runtime's close, unless a daemon
  says otherwise (below).
- A connect end connects to `connect.<name>.address`. Without that setting, it uses the same default the accept end
  named in `to` listens at. It may give several, split on commas, such as the servers of a cluster of which one leads:
  they are tried in turn until one welcomes it, and again from the one it was on when the link drops.

**Opening and closing an accept end.** A daemon with a `Sender<Listen>` sends `new Listen("clients", false)` to close the
end and `true` to open it, as a server does that takes clients only while it leads. A proxy's plain TCP check, or a client
given several addresses, then finds the leader by which port accepts.
- `@Accept(name = "clients", open = false)` is closed until told. It still tries its address once at the start, so a wrong
  one stops the runtime then.
- The latest `Listen` for an end wins, and saying the same again does nothing.
- To close, its address stops accepting at once. Each peer is written what it was sent before, within 2 s, and is then
  `closed`. So send the peers the reason first. What a peer sends after is not heard.
- To open again, it waits for that to end. Peers are numbered on.
- If it cannot listen, its port taken, it tries again until it can or is told to close.
- `Listening(end, address, why)` is a state that says what it does: `address` is empty while it does not listen, and `why`
  is what stops it.

**Behaviour:**
- A `required` connect end (the default) that is not welcomed within its bound, or is refused, fails the start.
- A dropped connection is tried again after a wait that doubles from 250 ms to `connect.<name>.backoff` (5 s
  without it). With several addresses the wait is after each has been tried. What is sent up while it is down is held, up to `outbox` edges
  (256 by default).
- Over TCP a dial has 2 s to be answered, and over any transport the accept end has 5 s to welcome or refuse.
- A refusal is final, once every address of the end has refused it.
- On an accept end, each peer is a link of its own with an `outbox` queue. A send to a peer whose queue is full is
  never waited for. It is refused and reported once per fill as an `Overflow` (`FULL` or `TOO_LARGE`, with a count)
  on the sender's bus, and the application decides what that peer deserves. The knowledge engine ends that client's
  feed.
- `PeerSender.close(peer)` closes one peer's link and leaves the others up, for a peer that may not stay, such as one
  whose login failed. What the daemon sent it before is written first, so send it the reason, then close. A peer that
  does not read is cut off after 2 s. Nothing more is heard from it, except what is already in a mailbox. Its connect
  end sees a dropped link and tries again, so refuse it again if it must stay out.
- A peer that reconnects is a new peer.
- Over TCP, each end sends a beat when it has sent nothing for 10 s, and drops a link nothing has arrived on for 30 s.
  So a machine or a router that dies without closing the link is noticed at both ends, and a proxy between them does
  not see an idle connection. No daemon hears a beat. Both ends must be built with it (`Link.BEAT`, `Link.SILENCE`).

## What a link carries

For a spawn, nothing is listed on the annotation. **A topic crosses from one runtime to the other when a part of
the first sends it and a part of the second hears it.** The processor works this out from both runtimes' wirings
(each wiring's `@Surface`) and prints what each link carries as a note.

- A topic marked `@Local` never crosses, even when both sides use it.
- The runtime's own topics never cross, and a link does not relay from one link to another.
- A state written on both sides is refused, and so is a topic that would cross both ways, but for an edge on an accept
  end or a connect end with `many`.
- Every carried payload is an intrabuf record, which is why daemons are held to the
  [portability rules](concepts.md#portable-daemons).

## Link states

Each link publishes a `LinkState(runtime, state, why)` on its runtime's bus, one value per link. A daemon hears it
like any state, in its mailbox in order with what came over the link, so it sees the link go down before anything
sent after.

| Link | Keyed by | States |
|---|---|---|
| A spawned child | The child's name | `connected`, `disconnected`, `lost` |
| A peer of an accept end | `<end>-<id>` (`Peer.name()`) | `connected` once its hello is accepted, then `lost`, or `closed` when a daemon or the end closes it |
| A connect end | Its name | `connecting` per attempt, `connected`, `disconnected` (it retries), `refused` with why (final), `closed` |
| A link of a connect end with `many` | `<name>-<i>` (`Peer.name()`) | The same, but it is tried again after `refused` too |

When a child ends, `ChildExited(id, runtime, status, parent)` follows its `lost`. Its `status` is 0 for an orderly
close, 70 for a failed `started` hook, 1 for a failed closing hook, or the status it was stopped with. `parent` says
whether the parent's own close ended it.

## Inside an application: `Background`

A library that needs a runtime inside an application's process uses `Background.launch(wiring, within, args...)`.
It runs on its own thread and returns once the runtime runs. It installs no fault policy or signal hook and never
exits the process, so close it yourself, with try-with-resources or `stop(within)`. The knowledge engine uses it
twice: `KnowledgeClient` launches a client runtime that connects to a server's accept end, and `KnowledgeEmbedded`
launches the whole server runtime inside the application.

## Testing linked runtimes

`Runtimes`, in `-link`, runs a runtime and the children it spawns inside a test, as an application would. It records
what crosses to the parent from the start, and waits on what arrives instead of sleeping:

```java
try (Runtimes.Running app = Runtimes.of(new ParentWiring()).hearing(Pong.TOPIC).launch("--worker.factor=7")) {
    app.publish(Ping.TOPIC, new Ping("p1", 1));
    Pong pong = app.await(Pong.TOPIC, p -> p.n() == 7, Duration.ofSeconds(10));
    assertEquals(List.of(LinkState.CONNECTED), app.states("worker"));
    assertEquals(0, app.stop());
}
```

- A child process is started with the test JVM's `java` and class path.
- `LinkState` and `ChildExited` are always recorded. `states(link)`, `exits()` and `awaitExit(link, within)` read them.
- A wait that runs out throws an `AssertionError` saying what was heard, so it works under any test framework.

The knowledge engine runs its whole suite a second time with every engine hosted by a runtime launched through
`Runtimes`.

## Not built yet

Placing runtimes across machines is designed in [clusters.md](../plans/clusters.md) but not built. That covers roles
and a deployment manifest, a per-sender link policy, the peer and role hooks, a preboot gate before go-live, and
joining a live cluster. The knowledge engine's three-node replication test (R6b) waits on that engine's M8. See
[status.md](../status.md).

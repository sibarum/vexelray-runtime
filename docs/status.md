# Status

Where `vexelray-runtime` stands, as of 2026-12-23. The plans hold the detail and the reasons. This page is the
summary, and it should be updated whenever a milestone moves.

## Built

| Milestone | What | Done |
|---|---|---|
| **R0** | The repository, its modules, the architecture guards | 2026-11-30 |
| **R1** | The framework's generic half, copied, with its tests ([copied.md](copied.md)) | 2026-11-30 |
| **R2** | The vocabulary: `@Daemon`, the lifecycle hooks, `@VexelRuntime`, `@OnMode(String[])`, `@View` without windows, `@Job(lane)`, the portability annotations | Ruled 2026-11-28 |
| **R3** | The profile SPI, the headless profile, `-host`, the wiring model and generator, the `greeter` on the JVM and natively | By 2026-11-30 |
| **R4** | Daemons: threads, ordered mailboxes, hooks on the daemon's thread, supersession, a main-thread daemon, pacing, ordered bounded close | By 2026-11-30 |
| **R5** | Runtimes spawning runtimes: in-JVM or child process, over in-VM, `uds` or `tcp`, link states, restarts, outboxes, one binary holding every runtime, `Runtimes` | 2026-11-30 |
| **R6a** | The knowledge engine on the runtime (its slice R): the shard's steps on daemons, a server spawning shard replicas, one native binary through kills and restarts, the engine's suites on daemons | 2026-12-06 |
| **Bindings B0–B2** | `@Bindable`, `Owned`, `Live`, `@Derive`, `@Changed`: checked, generated, and run natively ([bindings.md](plans/bindings.md)) | 2026-11-29 |
| **Bindings B3** | `Timed<T>`: a view reads a bound state on the GUI's frame clock, as a kronometer cell ([bindings.md](plans/bindings.md) §7.5) | 2026-12-20 |
| **Counted spawns** (Q22) | `@Spawn(count)` and `spawn.<name>.count` | 2026-11-30 |
| **Accepted links** (Q23) | `@Accept`, `@Connect`, `Peer`, `PeerSender`, `Overflow` | 2026-12-06 |
| **`Background`** | A runtime on its own thread inside another program (the engine's G5) | 2026-12-17 |
| **What an accept end reports, heard** | `Listening`, the address an end bound; `Overflow` and `Peer` intrabuf records, so a daemon hears a refusal (the engine's G8 and G9) | 2026-12-17 |
| **Closing one peer's link** | `PeerSender.close(peer)`, over elektro-Q's new `disconnect` (the engine's M6 G4) | 2026-12-22 |
| **Liveness** | A link over TCP whose other end vanishes is dropped after 30 s of silence, and an idle one is kept by beats, over elektro-Q's new `TcpTransport.liveness` (G4 of the engine's slice 7) | 2026-12-22 |
| **Connecting to several** (Q24) | `@Connect(many = true)`: a link to each address given at launch, each a `Peer` spoken to alone, in the same messages both ways (G1 of the engine's slice 7) | 2026-12-23 |
| **Several addresses for one link** | `connect.<name>.address=a,b,c`, tried in turn until one welcomes it; the longest backoff a setting; a dial bounded at 2 s (G2 of the engine's slice 7) | 2026-12-23 |
| **An accept end a daemon opens and closes** (Q25) | `@Accept(open = false)`, `Listen(end, open)`, and `Listening` saying where it listens or why it cannot (G5 of the engine's slice 7) | 2026-12-23 |
| **A daemon hands a job its handle** | A daemon's payload on a `@Local` topic is held to T2.4, not §2.5, since it never crosses a link; `Vouch`, a library's trusted types on the processor path (the engine's G7, ruled 2026-12-17) | 2026-12-17 |
| **Lanes stop before parts close** | `Host.stopLanes` quiesces every lane before the disposer closes anything | 2026-12-17 |

**The framework is on the runtime.** `vexelray-framework` moved onto it in its own plan
([runtime-migration.md](../../vexelray-framework/docs/plans/runtime-migration.md), M0–M6, done 2026-12-08). The
framework is now the runtime's GUI profile. Every consumer on 0.2.x and `develop` moved with its tests passing,
generated wirings matched before and after, and the framework's binaries build natively with no hand-written config.
[copied.md](copied.md) is closed: the files listed there are the code now, not copies.

## Waiting on others

| Item | Waits on | Notes |
|---|---|---|
| **R6b**: three replica runtimes and a gateway on loopback pass the engine's first replication test | The knowledge engine's **M8** (replication) | Under way: the engine's MVP closed on 2026-12-22, and its slice 7, which is M8, was ruled the same day. It asks four things of the runtime, and all are built: liveness (G4), a connect end to several peers (G1), a connect end with several addresses (G2), and an accept end a daemon opens and closes (G5). The gateway runtime moved to the engine's M9. |
| **The diagnostics link** across a spawned child | The `vexelray-gui-automation` split | |
| **Pontif as a front end** | Pontif's own work | The model and generator are ready for it ([profiles.md](guide/profiles.md#one-model-several-front-ends)) |

## Designed, not built

- **Clusters** ([clusters.md](plans/clusters.md)). The direction was ruled on 2026-11-23: one binary deployed
  everywhere, roles and a manifest, connectivity per link, a preboot gate. Built so far: link states, outboxes,
  restarts and `--runtime`. Not built: roles and the manifest, `@Link` and its per-sender policy, the link state as a
  topic, peer and role hooks, preboot and go-live, joining a live cluster.

- **Flows** ([flows.md](plans/flows.md)). Proposed and ruled 2026-12-18 (FQ1–FQ8): an interaction written in one
  place, each step run where what it touches lives, the topics, senders and mailboxes between steps generated; an
  extension of atchung's `Chain`. F0, the coordinator over owner, job and decision steps with the retrigger policies,
  is built in `vexelray-runtime-flow`, and F1, the flow node and its checks on the wiring model, in `-model` (both
  2026-12-18). F2, `@Flows` read by the processor and written into the wiring, is built (2026-12-19); the greeter has
  a flow. F3, a profile's view place and address triggers through the SPI, is built (2026-12-20); the calculator's
  explorer tools are flows. F4, the timeline place and `play`, is built (2026-12-20) on bindings B3; the calculator's
  Reset glides home. Waits (`any`, `all`, `none`) and runs keyed by address, flows-first P1, are built the same day
  (flows plan §7.6), and so is a run as a cause, carried through bindings and daemons (§7.7).
  F5, the text editor's 17 view-to-job requests as flows, is built the same day (§7.8); the editor's
  decisions, F6, the same day (§7.10): a ledger's state is an owner place, and the editor's close-tabs and run
  chains and its five own round trips to its jobs are flows on its ledger. A run hearing a stream until an end,
  `during`/`until` (flows-first P3), is built the same day (§7.9). A method run twice in one flow, `@Gives`, and
  several triggers for one flow, `orOn`, are built (2026-12-21, §7.11). A flow whose every place is a view is coordinated
  on the view's own queue, so a drag's moves are told in the frame that dispatched them, as measured under automation.
  A run that is cut, or whose played step runs out of time, stops its motion (2026-12-23, §7.12).

## Open questions

From [clean-slate.md](plans/clean-slate.md) §5:

| | Question | Where it stands |
|---|---|---|
| **Q4** | Does an embedded runtime keep its own watchdog and lanes, or share its host's? | Open. `Background` gives it its own; nothing shares yet. |
| **Q5** | A generic "shutdown requested: finish or refuse" | Left to the GUI profile for the migration (MQ3). The "your parent is stopping" half is answered by links. Generalising later only adds. |
| **Q9** | One entry per compilation; shared logic compiled with no entry | The engine's slice R used this shape three times and it held. Awaiting a formal ruling. |
| **Q18** | Quiescence and well-clocked cycles over daemons, for Pontif | Needs re-expressing as a protocol over messages |
| **Q19** | Snapshot reads across daemons | A library above the runtime, or the knowledge engine |
| **Q21** | Which fields decide a write | A future direction, not scheduled |

## Drafts

The API is marked `@Stability(EXPERIMENTAL)` until the v1 freeze pass. Some spellings are drafts by ruling and may
still change: `@Spawn`'s `in` and `restarts`, `@VexelRuntime(spawned)`, and `@Surface`. Each says so in its
Javadoc.

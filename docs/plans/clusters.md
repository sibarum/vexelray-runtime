# Clusters: where a daemon runs, and how a network of runtimes comes online

*The design record. What is built of it is in [links.md](../guide/links.md).*

Status: **direction ruled in conversation** (2026-11-23). The author ruled the shape of the design (§1).
**Built since, for a runtime spawning a child** (the clean-slate plan's R5, 2026-11-29 and 2026-11-30): §4.1's
states for a spawned link (`LinkState`: connected, disconnected, lost), §4.2's outbox for a child process (states
latest per key, edges to a capacity), restarts, and one binary holding every runtime it may become (`--runtime`).
**Not built:** roles and the manifest (§3), `@Link` and its per-sender policy, the link state as a topic (§4.3), the
peer and role hooks (§5), preboot and go-live (§6), and joining a live cluster (§7). The names, the spellings and everything marked *proposed* are drafts to be ruled, as R2's API drafts are. This
plan builds on the clean-slate plan's §2.4–§2.9 and answers parts of its Q11, Q12, Q13 and Q14 (§9).

**The ask** (the author, 2026-11-23): a daemon needs a way to say where it runs: *"In-process on a different
thread? Separate process, spawned at startup? Some other physical device on a network?"*, and how those scenarios
are defined in code.

**The short answer.** A daemon's code never says where it runs; the §2.5 portability rules exist so that it doesn't
have to. Daemons belong to runtimes (clean-slate §2.4), and runtimes are what get placed. In a cluster, every device
runs the same binary, the compiled program declares which runtimes exist as **roles**, and a deployment **manifest**
says which node takes which role. The network the runtimes need is derived from their topics, not declared.
Connectivity is a state of each link, and the node as a whole has one gate, **preboot**, before its first delivery.

---

## 1. What the author ruled (2026-11-23)

1. **One binary, deployed everywhere.** *"You'd deploy the latest version of the service (eventually VexelRay will
   build webservices also) to all the devices."* The executable is run once on every device at go-live.
2. **The network is derived from the messaging layer.** *"The system must be aware of which runtimes the network
   provides, and how it relates to the subscriptions and publishers of the Atchung/ElektroQ layer. Reachability is
   only verified where it's needed."* A full mesh is not required.
3. **Connectivity is per link, not per application.** *"It's not a state that applies to the entire app, it's a
   state that applies to individual messaging lanes. Outboxes can alleviate intermittent connectivity hiccups, but
   longer-term outages still necessitate a timeout."*
4. **Remote processes have lifecycle hooks**, *"so that the app can respond to disconnect and reconnect events, so
   that the app can choose to fail fast or wait for a response"*. Hooks exist **both per peer and per role**.
5. **Preboot stays, as a node-wide gate.** The first delivery does not happen until preboot is over.
6. **Go-live can be manual.** *"Some deployments may require first-delivery to be a manual trigger, not something
   that automatically happens once everything clicks into place."*
7. **A restarted node joins without ceremony.** *"A restarted node joins a cluster that's already beyond the
   preboot stage, so it begins working immediately, using some of the same hooks as a fresh boot, and some
   different hooks too."*

---

## 2. Placement belongs to runtimes, not to `@Daemon`

`@Daemon` keeps no placement member. Putting `where = PROCESS` on the class would tie portable code to one
deployment, and the knowledge engine needs the opposite: its single-server and clustered layouts (clean-slate §2.7)
are the same runtimes, laid out differently.

| Where it runs | How it is said | Status |
|---|---|---|
| A thread in this process | Nothing: every daemon already has its own thread | Built (R4) |
| Another runtime in this JVM | A spawn, linked over the in-VM transport (clean-slate §2.6) | Proposed: `@Spawn(runtime = ..., in = SAME_PROCESS)` |
| A child process started by its parent | A spawn over `uds`/`tcp`, from the same binary (§3.1) | Proposed: `@Spawn(runtime = ..., in = CHILD_PROCESS, restart = ...)` |
| Another device | A role in a cluster, assigned by the manifest (§3) | Ruled in direction, this plan |

*Proposed*: a compiled placement is a default that a setting can override, so moving a runtime out of process is a
configuration change. To keep that safe, the processor holds the portability rules at **every** runtime boundary,
even one that is in-process today. Then moving a runtime can never turn a program that compiles into one that
breaks. `@Local` values come from their own runtime's providers, so a daemon that takes one cannot be split from
them.

*Proposed sugar*: `@Spawn(daemon = Indexer.class, ...)` has the processor generate a one-daemon runtime, so a single
daemon can be placed apart without hand-writing a runtime around it. It is still a runtime underneath.

---

## 3. Roles and the manifest

### 3.1 The compiled half

One binary holds every runtime definition the cluster uses, which answers clean-slate Q13 (§9). *Proposed
spelling*:

```java
@VexelCluster(name = "knowledge", goLive = GoLive.AUTO, roles = {
    @Role(runtime = Gateway.class),
    @Role(runtime = Shard.class, min = 3, link = @Link(lostAfter = "30s", outbox = 256)),
    @Role(runtime = Indexer.class),
})
final class Knowledge {}
```

`min` is the number of nodes the role needs to count as available (§5.2). `@Link` gives the role's default link
policy (§4.2).

### 3.2 The deployed half

The same manifest is copied to every device. *Proposed format*:

```toml
[cluster]
go-live = "manual"            # overrides the compiled default

[node.a]  address = "10.0.0.1:7400"  roles = ["gateway"]
[node.b]  address = "10.0.0.2:7400"  roles = ["shard", "indexer"]
[node.c]  address = "10.0.0.3:7400"  roles = ["shard"]
[node.d]  address = "10.0.0.4:7400"  roles = ["shard"]
```

Each device is started as its own node: `knowledge --node=b --cluster=cluster.toml`.

### 3.3 Which links are required

The compiled model knows every role's publishers and subscribers, so it knows the **role graph**: `Gateway → Shard`
exists because `Query` is published in one and subscribed in the other. The manifest lays that graph onto nodes:
node a needs links to b, c and d because they hold shards, and none to a node holding only roles it never talks to.
Only those links are opened and checked for reachability (ruling 2).

*Proposed*: because both halves are known before go-live, a manifest can be checked offline against the compiled
model. The check covers every role present, every `min` met, and an address for every required pair. Going live is
then not the first time a missing node is noticed.

---

## 4. Links

### 4.1 Three states per link

| State | Meaning | Sends |
|---|---|---|
| **connected** | Traffic or keepalives arriving | Go straight through |
| **disconnected** | Silent, within the link's grace period | Held in the link's outbox |
| **lost** | Silent past `lostAfter` | The link's policy: fault, fail the pending asks, discard the outbox |

Every link starts disconnected when a node launches. A keepalive goes out only on a link that has been quiet for a
while; ordinary traffic counts as proof of life.

### 4.2 Outboxes and the portability rules

The rules of clean-slate §2.5 are what make an outbox safe:

- **State topics coalesce.** Only the latest value per key waits, so a state outbox cannot overflow, however long
  the outage.
- **Edge topics queue up to the outbox's capacity.** Each carries an idempotency key, so resending after a reconnect
  is safe even if the first send arrived.
- **Asks carry deadlines.** An ask whose deadline passes while its link is down completes with a timeout. Most of
  "fail fast or wait" is therefore already said by the deadline.

What is left is a policy per route. The role's `@Link` is the default, and a sender may override it. *Proposed*:

```java
Planner(@Link(whileDisconnected = FAIL) Sender<Query> queries)   // refuse at once instead of queuing
```

### 4.3 The link state as a topic

*Proposed*: every link's state is also on a built-in state topic, `LinkState(role, node, state)`. Status displays,
health endpoints and `ottermate` can read it. The hooks (§5) are the convenient form; the topic is the one anything
can observe.

---

## 5. Hooks

### 5.1 The table

| Hook | Fresh boot | Restarted or new node joining | Its peers, seeing it arrive | Payload |
|---|---|---|---|---|
| `@Started` | ✓ during preboot | ✓ during preboot | — | — |
| `@GoLive` | ✓ once, before the first delivery | — | — | — |
| `@Joined` | — | ✓ once, before the first delivery | — | `Join` (§7.2) |
| `@Disconnected` / `@Reconnected` / `@Lost` | after go-live | after joining | `@Reconnected` | `Peer` (role + node); `@Lost` adds `Unsent` |
| `@Unavailable` / `@Available` | after go-live | after joining | `@Available`, if the role was below `min` | the role |
| `@Stopping` / `@Stopped` | ✓ | ✓ | — | — |

The hook names are proposals. The two levels (peer and role) and the split between a fresh boot's hooks and a
join's are ruled (rulings 4 and 7).

### 5.2 Peer and role

A peer hook is about one node: shard node c went quiet. A role hook is about the role as a whole: fewer than `min`
(or a quorum, for a role that declares one) of the shard role's nodes are reachable. Losing one replica of three is
`@Disconnected(c)` and nothing at role level. Losing two is also `@Unavailable(Shard)`.

### 5.3 Rules the hooks are held to (proposed)

- **A daemon gets only the hooks for links its own topics use.** The planner hears about shards, not indexers. The
  processor works this out from the role graph, and refuses a hook for a role the daemon never talks to.
- **A hook is a message in the daemon's mailbox, not a callback.** It runs on the daemon's thread in arrival order.
  A daemon always sees `@Reconnected(c)` before the first message from c after the gap, never the reverse. That
  ordering is why they are hooks and not listeners.
- **Hooks carry payloads.** Clean-slate §2.9 has hook methods with no parameters, and Q11 asks whether a stage may
  carry a payload. These hooks need one (which peer, which role, what was unsent), so this plan's answer is yes.

```java
@Daemon
final class Planner {
    @GoLive                         void live() { ... }
    @Disconnected                   void shardDown(Peer peer) { ... }
    @Reconnected                    void shardBack(Peer peer) { ... }
    @Lost                           void shardGone(Peer peer, Unsent unsent) { ... }
    @Unavailable(Shard.class)       void noShards() { ... }       // stop accepting queries
    @Available(Shard.class)         void shardsBack() { ... }
}
```

---

## 6. A fresh boot: preboot and go-live

### 6.1 The order on each node

1. **Build.** The wiring builds every part.
2. **`@Started`.** Local setup on each daemon's thread: open the log, replay it, warm caches. It overlaps the network
   forming, so a slow replay is not added on top of the handshake.
3. **Preboot.** Required links form. Each pair checks:
   - **The same build**, from `vexelray-build`'s stamp. A node on another version is refused by name.
   - **The same wiring**: a fingerprint of the topics and their intrabuf schemas. The topic set is known at compile
     time, so two nodes prove they speak the same protocol before any message flows.
   - **The same cluster**: the cluster's key, ideally mutual TLS. A node in preboot accepts connections from the
     network, and this is its attack surface.

   Daemons stay parked. What they sent in `@Started` waits in outboxes, and what arrives waits in mailboxes.
4. **Ready.** Every required link is connected and every role meets its `min`.
5. **Go-live**, automatically on ready or on the manual trigger (§6.2). `@GoLive` runs, then the first delivery.
6. **Live.** Per-link states, outboxes and peer and role hooks apply from here until the node closes.

The order of steps 2 and 3 (local setup during preboot, not after it) is proposed.

### 6.2 The manual trigger (proposed)

- **Set per deployment.** `goLive` on `@VexelCluster` is the default; the manifest's `go-live` overrides it.
- **One command for the whole cluster.** The operator triggers any one node, and that node sends `GoLive` over its
  links. Nobody runs a command on every device.
- **Refused until ready.** The refusal names what is missing: "shard role: 2 of 3, node d unreachable".
- **Authenticated** as the links are. Going live is as powerful as anything else in the system.
- **Several doors, one message.** A CLI subcommand (`knowledge go-live --cluster=cluster.toml`), an `ottermate`
  command, or an admin endpoint once a web profile exists.

Nodes need not cross go-live at the same instant. A message from a node that is already live to one still in
preboot waits in the receiver's mailbox until its own go-live arrives, so the order holds without a cluster-wide
barrier.

---

## 7. Joining a live cluster

### 7.1 How a node knows

The link handshake also carries the cluster's phase. When a node leaves its preboot:

- **Some peer reports live:** it is joining a running cluster. It goes live as soon as its required links connect,
  with no manual trigger, even in a manual deployment (ruling 7).
- **No peer reports live:** it is part of a fresh start, and waits for go-live (§6).

A whole-cluster restart is a fresh boot with no special case: every node is in preboot, nobody reports live, and
the manual trigger applies again.

### 7.2 The cluster epoch and `Join` (proposed)

Each go-live creates an **epoch**, an id every node keeps on disk. It tells the kinds of join apart, because their
catch-up work differs:

| `Join` | The node | Its catch-up |
|---|---|---|
| **rejoin** | holds the current epoch: it was a member, and its local state is behind | e.g. a shard asks its replicas for the log tail since its last applied index |
| **new member** | holds no epoch: it was added to a live cluster | a full transfer, or nothing, depending on the role |
| **stale** | holds an older epoch: left over from a cluster that has since been restarted | starts clean |

### 7.3 The order for a joining node

1. Build, then `@Started`.
2. Links connect. The handshake reports live and gives the epoch.
3. `@Joined(Join)`. The daemon knows it is catching up.
4. **State resync.** Each peer resends its current value of every state topic this node subscribes to. State is
   latest-wins, so this is cheap and always correct. Edges missed while the node was down are gone unless the
   application replicates them (Raft does), and recovering them is the `@Joined` hook's work.
5. Live traffic.

Steps 3–5 reach the mailbox in that order, so a daemon never sees live traffic before it knows it is catching up.

---

## 8. Risks

- **A split cluster starting twice.** Joining automatically when a peer reports live is safe. Starting a fresh
  cluster automatically is not. If a partition leaves some nodes restarting while the rest stay live on the other
  side, the restarted group sees no live peer and could go live as a second cluster. The epoch catches it: a node
  that remembers an epoch but finds no live peer knows the cluster may still be running. Such a node needs a quorum
  of the manifest's nodes in its preboot, or the manual trigger (CQ3).
- **Strict build checks against rolling upgrades.** Refusing a different build means an upgrade is a full stop. A
  rolling upgrade needs the check relaxed to "wiring-compatible", which needs topic schema versioning (CQ4).
- **NAT.** Required links across NAT need either addresses the operator forwards (in the manifest) or a rendezvous
  or relay node for hole punching. The first is simple; the second is a project of its own (CQ6).
- **Link count.** Deriving links from the role graph keeps them to what topics need, but a role many others talk to
  (a gateway in front of hundreds of shards) still has many. Fine for tens of nodes; to be measured beyond that.

---

## 9. What this answers in the clean-slate plan

- **Q11 (lifecycle hooks):** stages may carry payloads (§5.3). Whether a daemon may wait for another's `started` is
  replaced, across the network, by the preboot gate: nothing is delivered until required links are up.
- **Q12 (how a runtime is spawned):** both in-JVM and child process, chosen at the spawn with a setting able to
  override it (§2), plus the cluster case, where runtimes are assigned rather than spawned.
- **Q13 (several runtime definitions in one binary):** yes. Every device runs the same binary (ruling 1).
- **Q14 (how a spawned runtime's failure reaches its parent):** for a cluster peer, as link states and hooks:
  disconnected, then lost after the timeout, at peer and role level (§4, §5). The in-JVM and child-process cases
  stay open.
- **Q7 (what a link carries):** *proposed*: what the role graph says crosses between the roles at its ends, and
  nothing else. An explicit export list per runtime is the alternative.

---

## 10. Open questions

- **CQ1: Going live degraded.** May an operator go live with a role below `min` (`go-live --force`), or is ready a
  hard requirement? A forced start helps in an emergency and is dangerous as a habit.
- **CQ2: Outbox durability.** In memory covers network hiccups. Covering a crash of the sending process needs the
  outbox on disk. Start in memory, and add durability as a per-link option later?
- **CQ3: A node with an epoch and no live peer.** Manual trigger only (the proposed default), or a quorum of the
  manifest's nodes as an option (§8)?
- **CQ4: Version checks.** Exact build only (an upgrade is a full stop), or wiring-compatible with versioned topic
  schemas (rolling upgrades)?
- **CQ5: Role assignment.** Always from the manifest (as drafted), or may roles be handed out during preboot by a
  rule (the node with the most disk becomes a shard)?
- **CQ6: NAT.** Forwarded addresses in the manifest only, or a rendezvous or relay node?
- **CQ7: Names.** `@VexelCluster`, `@Role`, `@Link`, `@Spawn`, `@GoLive`, `@Joined`, `@Disconnected`,
  `@Reconnected`, `@Lost`, `@Unavailable`, `@Available`, `Peer`, `Join`, `Unsent`, `LinkState`, the three link
  states, "preboot" and "epoch".
- **CQ8: Who owns this.** The cluster layer needs `-link` (R5) and a manifest reader. Is it part of the headless
  profile, a cluster profile of its own, or a library of starters over `-link`?

---

## 11. Non-goals

- A daemon choosing or changing its own placement at run time. Placement is the manifest's and the spawn's.
- Dynamic roles or daemons created while the cluster runs. Roles are compiled; nodes take them by manifest.
- Consensus or replication in the runtime. Raft, log catch-up and recovering missed edges are the application's
  (the knowledge engine's), done in its hooks.
- A full mesh. Only the links the role graph needs are opened.

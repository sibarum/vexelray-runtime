# Plans: the design record

These are the plans the runtime was designed and built from. Each keeps the questions as they were put, the author's
rulings with their dates, and what building found. Read them for **why** something is the way it is. For **how to
use** the runtime, start with the guides in [../guide](../guide); for where things stand, [../status.md](../status.md).

| Plan | Scope | State |
|---|---|---|
| [clean-slate.md](clean-slate.md) | The runtime itself: what was generic in the framework (§1), profiles, daemons, links, lifecycle hooks and front ends (§2), the repository (§3), milestones R0–R6 (§4), the open questions Q1–Q24 with each ruling (§5), non-goals (§6) | R0–R5 and R6a built; R6b waits on the knowledge engine's M8 |
| [bindings.md](bindings.md) | Bound state: declared dependencies between states, wiring generated | B0–B3 built |
| [flows.md](flows.md) | Flows: an interaction written in one place, each step placed by what it touches, the plumbing generated | Ruled 2026-12-18; F0–F6 built (F5: the editor's views' requests; F6: its decisions) |
| [clusters.md](clusters.md) | Where a daemon runs, and how a network of runtimes comes online | Direction ruled; the spawned-link half built, the cluster half not |

Related records elsewhere:

- [../copied.md](../copied.md): what was copied from `vexelray-framework` and where it departs. Closed 2026-12-08.
- [vexelray-framework/docs/plans/runtime-migration.md](../../../vexelray-framework/docs/plans/runtime-migration.md):
  moving the framework onto the runtime. Done 2026-12-08.
- [vexelray-knowledge-engine/docs/plans/slice-R-runtime.md](../../../vexelray-knowledge-engine/docs/plans/slice-R-runtime.md):
  the engine's adoption, which is this plan's R6a.

**Conventions.** Section numbers (§2.4) and question numbers (Q12, BQ3) are cited from code and from other
repositories, so they are not renumbered. A plan's status paragraph is its first, and is kept current. Where a
guide and a plan disagree, the code decides. Fix whichever is wrong.

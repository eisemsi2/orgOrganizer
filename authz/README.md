# authz: SpiceDB schema and privacy tests

```
authz/
├── schema.zed                 # the authorization schema (single source)
└── validations/               # scenario files: relationships + assertions
    ├── 01-canonical-hierarchy.yaml
    ├── 02-private-graphs.yaml
    ├── 03-delegation-and-consults.yaml
    ├── 04-cases-tasks-responses.yaml
    ├── 05-tenant-isolation.yaml
    └── 06-archived-private-graph.yaml
```

Run locally: `./scripts/validate-authz.sh` (uses `zed` if installed, e.g. `brew install authzed/tap/zed`, otherwise Docker). CI runs it on every change under `authz/` (`.github/workflows/authz.yml`).

Each validation file loads `schema.zed`, writes a small org as relationships, then checks:
- `assertTrue` / `assertFalse`: specific (object, permission, subject) checks
- `validation`: **exhaustive** lists of *exactly* who holds a permission. They catch over-granting to subjects nobody thought to assert about. Use them for the most sensitive objects (private-graph nodes, private responses, cases).

Background reading: [docs/authorization-and-privacy.md](../docs/authorization-and-privacy.md), [ADR-0008](../docs/adr/0008-spicedb-rebac.md).

---

## 1. Object types

| Definition | Represents | Key relations |
|---|---|---|
| `user` | A person | |
| `tenant` | Customer organization | `admin`, `member` |
| `graph` | Canonical org graph or a private graph | `tenant`, `owner`/`member` (private), `browser`/`structure_admin` (canonical) |
| `node` | A position | `graph`, `parent`, `holder`, `delegate` (expiring), `consultable_by` |
| `project` | Cross-cutting effort | `tenant`, `lead`, `member_node` |
| `case` | A question asked at an origin node | `origin`, `asker`, `shared_with` (expiring) |
| `task` | One node's work item in a case | `case`, `assignee` |
| `response` | A node's output for a task | `task`, `author`, `shared_with` (expiring) |

## 2. Permission reference

### node
| Permission | Meaning | Who gets it |
|---|---|---|
| `operate` | Acts as this position right now | holder, active delegates |
| `manage` | Authority over the node and its subtree | operators of this node or any ancestor; private-graph owner |
| `view_content` | Read outputs (responses, memory) | `manage` + private-graph shared members |
| `view_structure` | Know it exists, read its charter | `view_content` + all tenant members for canonical nodes |
| `edit` | Change charter, binding, children | `manage` + tenant admins (canonical only) |
| `ask` | A user may send a question directly here | `manage` + operators of nodes that may consult it |
| `configure` | Change how the node works in a case: its hold policy ([ADR-0022](../docs/adr/0022-aggregation-holds.md)) | `manage` (no admins: when answers wait for review is authority, not structure) |
| `grant_tools` | Switch on agent tools at the node ([ADR-0025](../docs/adr/0025-agent-tools-over-mcp.md)); switching them off is `configure` | `holder` only: the agent acts with the holder's own token, so no manager, delegate or admin |
| `accept_task_from` | **Node→node**: a node may hand this node a task during a case | any ancestor node; nodes that may consult it |

### case / task / response
| Object | `view` granted to |
|---|---|
| case | asker, operators of the origin node, explicit shares |
| task | everyone who `manage`s the assignee, plus case viewers |
| response | everyone with `view_content` on the author node, plus case viewers, plus explicit shares |

All permissions are intersected with **tenant membership**.

## 3. Design decisions (and why)

**D1: Private graphs are private by a *missing edge*.** A private graph's root node has no `parent` into the canonical graph, so recursion from ancestors can't reach it. No deny rules ("exclusions") are needed. Exclusions are easy to get wrong and hard to reason about. Every node of a private graph gets authority from `graph->owner_access`, so the owner manages the whole private graph regardless of its internal shape.

**D2: Four levels instead of one "can access".** `manage` (authority), `view_content` (read outputs), `view_structure` (see that it exists), `edit` (change it) are separate, because real roles need different combinations:
- tenant admins: `edit`/`view_structure` on canonical nodes, **no** `view_content`
- peers: `view_structure` on canonical nodes (charter discovery), no content
- private-graph shared members: `view_content`, no `manage`

**D3: Two kinds of checks.** User→object checks ("can Priya see case c1?") and **node→node** checks ("may node vp_sales hand a task to node cfo?"). During a case, delegation happens *as the system acting for a node*, not as a user, so every hop is checked with `accept_task_from`.

**D4: Hierarchy and consults are separate permissions.** The first version had `accept_task_from = parent + parent->accept_task_from + consultable_by`. The test suite caught that the recursion also inherited the parent's consult links: if sales may consult the CFO node, sales could hand tasks to *every node below* the CFO, skipping the CFO. Fixed by recursing only through `accept_from_ancestor`. Consult links are **one-way**, **not inherited** by the consulting node's children, and **not transitive**.

**D5: Case visibility does not flow up automatically** ([ADR-0015](../docs/adr/0015-case-visibility.md)). A manager's question is visible to the asker and the origin node's operators, **not** to the asker's managers. Otherwise every question a manager asks would be visible to their boss, which discourages honest use and turns the product into a monitoring tool. Accountability is kept differently: whoever `manage`s an assignee sees the **tasks reaching their subtree and the responses produced in it**. They see what their people were asked and what they answered, but not the rest of the case.

**D6: Tenant membership gates everything (defense in depth).** Invariant I6 says no relationship should cross tenants, and offboarding should remove a user's relationships. If either fails (a bug or a half-finished offboarding), `& in_tenant` still denies. Removing a user from `tenant#member` is therefore an **instant kill switch** for all their access.

**D7: Expiring relationships for temporary access.** `delegate` and all `shared_with`/`member` sharing use `with expiration`. SpiceDB ignores expired relationships at check time and garbage-collects them. No cron job, no stale access. Requires a SpiceDB version with relationship expiration (`use expiration`); pin it in Docker Compose.

**D8: Delegates never inherit private graphs.** Private access goes only through `graph#owner/member`, never through `node#delegate`.

**D9: Declassification is a new object, not a permission change.** The published copy is a new `response` authored by the owner's **public** node. The private original keeps its relationships unchanged forever. `04-cases-tasks-responses.yaml` asserts that the original stays visible to Alice only.

**D10: Archived private graphs** ([ADR-0016](../docs/adr/0016-private-graph-archival.md)). When the owner stops holding the anchor node, `owner` is replaced by an expiring `member` relationship (read-only for the retention window), shares are capped to the same expiry, and nobody manages the graph any more. The new anchor holder gets nothing.

## 4. Invariants enforced outside SpiceDB

The schema language can't express these, so Postgres (constraints/triggers) and the graph service enforce them **before** relationships are written:

| # | Invariant | Enforced by (see [db/README.md](../db/README.md)) |
|---|---|---|
| I1 | At most one `parent` per node, in the same graph | Single `parent_id` column + composite FK `(tenant_id, graph_id, parent_id)` |
| I2 | No cycles in `parent` | `nodes_check_hierarchy` trigger under a per-graph advisory lock |
| I3 | `consultable_by` only within the same graph | Composite FKs including `graph_id` |
| I4 | Canonical graph never has `owner`/`member` | CHECK constraints + `graph_shares_check` trigger |
| I5 | `browser`/`structure_admin` only on the canonical graph | Emitted only for canonical graphs by the `authz_relationships` view |
| I6 | No cross-tenant relationships | Composite FKs `(tenant_id, id)` everywhere + forced row-level security |
| I7 | An active node's `parent` is active (archiving never cuts off a subtree, #23) | `nodes_parent_active` constraint trigger, deferred to commit, under the same per-graph lock as I2 (V15) |

The table below is implemented by the `authz_relationships` view (`db/migration/V6__authz_relationships_view.sql`). `db/tests/mapping/` proves that the view emits exactly the relationships of scenarios 02 and 06.

## 5. Tuple mapping (Postgres → SpiceDB)

Postgres is the source of truth. Triggers write outbox rows ("resync object X") in the same transaction. The relay reads the object's desired relationships from the `authz_relationships` view, diffs them against SpiceDB, and writes `TOUCH`/`DELETE` operations.

| Postgres event | Relationship writes |
|---|---|
| Tenant created | (none until users join) |
| User joins / leaves tenant | TOUCH / DELETE `tenant:T#member@user:U` (+ `admin` if applicable) |
| Canonical graph created | `graph:G#tenant@tenant:T`, `graph:G#browser@tenant:T#member`, `graph:G#structure_admin@tenant:T#admin` |
| Private graph created | `graph:G#tenant@tenant:T`, `graph:G#owner@user:U` |
| Private graph shared | `graph:G#member@user:V[expiration:…]` |
| Node created | `node:N#graph@graph:G`, `node:N#parent@node:P` (unless root) |
| Node moved (reorg) | DELETE old `parent`, TOUCH new `parent` in **one** write request (atomic) |
| Holder assigned / changed | DELETE old `holder`, TOUCH new `holder` |
| OOO delegation | `node:N#delegate@user:D[expiration:end]` |
| Consult link added | `node:TARGET#consultable_by@node:SOURCE` |
| Case created | `case:C#origin@node:N`, `case:C#asker@user:U` |
| Task created | `task:K#case@case:C`, `task:K#assignee@node:N` |
| Response submitted | `response:R#task@task:K`, `response:R#author@node:N` |
| Declassified copy | a new response's `task` + `author` (public node); audit event in Postgres |
| Private graph archived (owner left anchor node) | DELETE `graph:G#owner@user:U`; TOUCH `graph:G#member@user:U[expiration:now+retention]`; re-TOUCH shares with capped expiration |

Object IDs are UUIDs (globally unique), so ids from different tenants never collide.

## 6. Where the app calls SpiceDB

| Moment | Call | Consistency |
|---|---|---|
| User asks at a node (chat) | `CheckPermission(node, ask, user)` | `minimize_latency` |
| Each delegation hop | `CheckPermission(target, accept_task_from, node:caller)` | `minimize_latency` |
| Opening a case / task / response | `CheckPermission(…, view, user)` | `at_least_as_fresh(token)` if the object was just created or access just changed |
| Inbox / "my cases" lists | `LookupResources(case, view, user)` | `minimize_latency` |
| Graph editor | `CheckPermission(node, edit, user)` | `at_least_as_fresh(token)` |
| After reorg, offboarding, unsharing | store the returned **ZedToken**; subsequent checks use `at_least_as_fresh` | prevents the "new enemy" problem |
| Router candidate filtering | `CheckBulkPermissions` over shortlisted nodes | `minimize_latency` |

All calls go through the app's `Authorizer` interface. No SpiceDB types leak into domain code.

## 7. Schema evolution rules

SpiceDB refuses schema changes that would orphan existing relationships. To change a relation:
1. **Add** the new relation/permission (deploy schema).
2. **Backfill** relationships via the outbox (dual-write old + new).
3. **Switch** permissions to use the new relation.
4. **Delete** old relationships, then **remove** the old relation from the schema.

The app writes the schema at startup (`WriteSchema`) only if the stored schema differs, and logs a hash. Every schema change needs updated validation files in the same PR.

## 8. Testing layers

1. **Static scenarios (now):** `zed validate` over `validations/`. Fast, no running services.
2. **Integration (with the Java skeleton):** Testcontainers SpiceDB + Postgres. Covers what static files can't: **sequences** (reorg moves a subtree, then the old manager loses access with a fresh ZedToken), outbox relay correctness, expiration over time, and SpiceDB rebuilt from Postgres.
3. **Property tests (later):** generate random org trees and private graphs; assert global properties, e.g. "no user outside a private graph's owner/members ever has `view_content` on its nodes".

## 9. Open items

- **Reorg history (proposed):** access follows the *current* hierarchy, with no snapshots. After a reorg, the new manager of a subtree sees its past tasks and responses (they inherit accountability), and the old manager loses access. Case visibility itself doesn't depend on the hierarchy (ADR-0015), so askers keep their cases. To be confirmed when the reorg tooling is designed.
- **Not modeled yet:** `DOTTED_LINE` edges, auditor role, category restrictions (FR-D7, likely SpiceDB caveats), per-project routing permissions.

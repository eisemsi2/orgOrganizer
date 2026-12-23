# Authorization & privacy

Privacy is enforced in **three independent layers**. The LLM is never the component that enforces it.

| Layer | Question it answers | Mechanism |
|---|---|---|
| 1. Authorization (ReBAC) | Can user U view case C / ask node N / edit charter K? | SpiceDB relationship checks |
| 2. Information flow control | Can claim K (label, scope) be included in a response going to destination D? | Flow guard on every boundary crossing |
| 3. Context isolation | Which memory and knowledge is loaded into this agent invocation? | Agent context built per (node, graph scope), never mixed |

## 1. ReBAC primer

Permissions are computed from **relationships** stored as tuples `resource#relation@subject`:

```
node:vp_eng#parent@node:ceo
node:vp_eng#holder@user:priya
node:eng_mgr_1#parent@node:vp_eng
node:eng_mgr_1#holder@user:alice
node:eng_mgr_1#delegate@user:bob
```

A **schema** defines how permissions are derived from relationships. The app asks `check(resource, permission, subject)` and SpiceDB walks the graph. `lookupResources` lists everything a subject can access (inboxes, search).

Why ReBAC over RBAC/ABAC: our rules are recursive ("any ancestor of"), relational ("covering for", "shared with") and change with every reorg. In RBAC this needs a role per subtree; in ABAC it means writing tree walks inside policies. In ReBAC it's the native model. See [ADR-0008](adr/0008-spicedb-rebac.md).

## 2. Schema

The schema lives in [`authz/schema.zed`](../authz/schema.zed) and is validated in CI against scenario files in [`authz/validations/`](../authz/validations/). Design decisions, tuple mapping, invariants and the check catalogue are in [`authz/README.md`](../authz/README.md).

Summary of the model:
- **Private by a missing edge:** a private graph's root has no `parent` into the canonical graph, so ancestors can't reach it. Delegates and tenant admins get no access either.
- **Four node permissions:** `manage` (authority, recursive down the reporting line), `view_content` (read outputs), `view_structure` (existence + charter; all tenant members for canonical nodes), `edit` (admins may restructure the canonical graph without content access).
- **Node→node hop checks:** `accept_task_from` is checked on every delegation inside a case. Consult links are one-way, not inherited, not transitive.
- **Cases don't flow up automatically:** a case is visible to its asker, the origin node's operators and explicit shares. Managers see the tasks reaching their subtree and the responses produced in it.
- **Tenant membership gates every permission** as defense in depth, and **temporary access expires** (delegation, sharing).

## 3. Guarantees tested in CI

See the validation files for the full list (115 assertions + exhaustive "exactly these subjects" checks). Highlights:

| Scenario | Expected |
|---|---|
| CEO `manage` on a node 3 levels down in the canonical graph | ✅ |
| Alice's manager / CEO / Alice's delegate / tenant admin can see Alice's private graph | ❌ (not even its existence) |
| Shared member reads private graph content; expired share | ✅ / ❌ |
| Peer can `ask` a node only through a consult link; consulting grants no content access | ✅ / ❌ |
| A node that consults finance hands tasks *below* the finance head | ❌ |
| A manager's own question is visible to their manager | ❌ |
| Manager sees tasks/responses produced in their subtree | ✅ |
| Declassified copy visible upward; private original visible to anyone but owner | ✅ / ❌ |
| Removed or cross-tenant user with lingering relationships | ❌ everywhere |
| Archived private graph: former owner reads (in retention window) / manages; new anchor holder sees it | ✅ / ❌ / ❌ |
| After a reorg, old manager loses access (needs sequence test, Java integration) | ❌ (planned) |

## 4. Declassification flow

```mermaid
sequenceDiagram
    participant O as Orchestrator
    participant Pub as Alice's public-scope agent
    participant Priv as Alice's private-scope agent
    actor A as Alice
    participant FG as Flow guard
    O->>Pub: task from Priya's case (no private context loaded)
    Pub-->>A: draft answer + "include insight from private graph?"
    A->>Priv: yes, private scope query
    Priv-->>A: private response r_priv (scope = private graph)
    A->>A: edit / redact
    A->>FG: approve publish of edited copy
    FG->>FG: new response r_pub (author = Alice's public node), audit event declassified(r_priv → r_pub, by Alice)
    FG-->>O: r_pub
```

`r_priv` is never visible outside the private graph. `r_pub` is an independent object reached through the normal `author->manage` path.

## 5. Flow guard

Runs before any response is submitted to its destination:

1. For each claim: compare `claim.scope` with the destination scope. If they differ and there's no declassification record → **block**.
2. Compare `claim.label` and categories with destination policy (e.g. `COMPENSATION` requires an approval gate, FR-C7) → **gate** or **redact**.
3. Optionally verify with ReBAC: every principal who can `view` the destination can also view the claim's sources.
4. Record the decision and its reason (NFR-14).

Claims without labels inherit the most restrictive label among their sources.

## 6. Context isolation

- An agent invocation is assembled from `(node, scope)`: charter, memory, knowledge sources and tool credentials for **that scope only**.
- Memory (vector store rows, past cases) is partitioned by `graph_id`, and every retrieval query filters by it. RLS policies enforce it at the database level too.
- Long-lived agent sessions are never shared across scopes.
- **Agent tools** ([ADR-0025](adr/0025-agent-tools-over-mcp.md)) run with the node holder's own token, so the agent
  can't fetch anything the holder couldn't, and only the holder may switch them on (`grant_tools = holder &
  in_tenant`, not managers, admins or delegates). Calls must also fit the grant's tool and scope allowlists. What
  comes back is labelled at least as the grant says, and **nothing based on it goes up until that holder decides,
  claim by claim**. The text going up is rebuilt from the decided claims, never the agent's prose. Sources name the
  server, never the repository, issue or link. Evidence (the quoted passage) is shown only to the deciding holder.

## 7. Operational concerns

- **Dual writes:** Postgres is the source of truth. Graph changes write an `outbox` row in the same transaction; an outbox relay (Temporal activity) applies relationship changes to SpiceDB with retries. SpiceDB can be fully rebuilt from Postgres.
- **Consistency:** store the ZedToken returned by writes; sensitive checks (case views after reorgs, private-graph access) use `at_least_as_fresh` consistency.
- **Deployment:** SpiceDB uses its own database on the same Postgres server, so customers run no extra database engine.
- **Abstraction:** application code depends only on the `Authorizer` interface, never on SpiceDB types.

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

## 2. Schema (draft)

```zed
definition user {}

definition tenant {
    relation admin: user
    relation member: user
}

/* Canonical org graph or a private graph */
definition graph {
    relation tenant: tenant
    relation owner: user
    relation member: user                     // users a private graph is shared with
    permission access = owner + member
}

definition node {
    relation graph: graph
    relation parent: node                     // reporting line, ONLY within the same graph
    relation private_graph: graph             // set only on the root node of a private graph
    relation holder: user
    relation delegate: user                   // OOO cover: public node only
    relation consults: node

    permission operate = holder + delegate
    /* Recursive: operator of this node or of any ancestor.
       Private roots have no parent, so authority comes only from the private graph. */
    permission manage  = operate + parent->manage + private_graph->access
    permission ask     = manage + consults->operate
    permission edit    = manage
}

definition project {
    relation member_node: node
    permission view = member_node->manage
}

definition case {
    relation origin: node
    relation asker: user
    permission view = asker + origin->manage
}

definition response {
    relation case: case
    relation author: node
    relation shared_with: user
    permission view = author->manage + shared_with
}
```

Notes:
- **Privacy by a missing edge.** A private graph's root node has **no `parent`** into the canonical graph. Ancestors of the anchor node therefore can't reach it by recursion, so no deny rule is needed.
- **Delegates don't inherit private graphs.** Private-graph access flows only through `graph#owner/member`, never through `node#delegate`.
- Time-limited sharing (FR-D8) will use SpiceDB **caveats** (conditional relationships), e.g. `shared_with: user with not_expired`.
- Tenant admins intentionally have **no** implicit access to private graphs. Admin break-glass access, if ever needed, must be a separate, audited relation.

## 3. Assertions (must hold in CI)

| Scenario | Expected |
|---|---|
| CEO `manage` on a node 3 levels down in the canonical graph | ✅ |
| Alice `manage` on her private graph's nodes | ✅ |
| Priya (Alice's manager) `manage` on Alice's private graph nodes | ❌ |
| CEO `manage` on Alice's private graph nodes | ❌ |
| Bob (Alice's delegate) `manage` on Alice's public node | ✅ |
| Bob `manage` on Alice's private graph nodes | ❌ |
| Peer node holder `ask` a node they `consults` | ✅ |
| Peer node holder `view` a case originated at that node | ❌ |
| Descendant `view` a case originated at an ancestor node | ❌ |
| Tenant admin `manage` on a private graph node | ❌ |
| After a reorg moves a subtree, old manager `manage` on it | ❌ (with a fresh ZedToken) |
| Declassified copy `view` by Priya | ✅ |
| Original private response `view` by Priya | ❌ |

These will live as SpiceDB validation files (`schema + relationships + assertions`) under `authz/` and run in CI.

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

## 7. Operational concerns

- **Dual writes:** Postgres is the source of truth. Graph changes write an `outbox` row in the same transaction; an outbox relay (Temporal activity) applies relationship changes to SpiceDB with retries. SpiceDB can be fully rebuilt from Postgres.
- **Consistency:** store the ZedToken returned by writes; sensitive checks (case views after reorgs, private-graph access) use `at_least_as_fresh` consistency.
- **Deployment:** SpiceDB uses its own database on the same Postgres server, so customers run no extra database engine.
- **Abstraction:** application code depends only on the `Authorizer` interface, never on SpiceDB types.

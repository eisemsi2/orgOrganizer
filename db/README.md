# db: Postgres schema

```
db/
├── migration/                       # Flyway-style versioned migrations (V<n>__name.sql)
│   ├── V1__extensions_and_helpers.sql
│   ├── V2__tenants_and_users.sql
│   ├── V3__graphs_and_nodes.sql
│   ├── V4__cases_tasks_responses.sql
│   ├── V5__audit_and_authz_outbox.sql
│   ├── V6__authz_relationships_view.sql
│   ├── V7__row_level_security.sql
│   ├── V8__system_produced_responses.sql   # produced_by = 'system' for v0 aggregation
│   ├── V9__llm_router_model.sql            # llm_providers.router_model: at most one routing model per tenant (ADR-0019)
│   ├── V10__aggregation_holds.sql          # hold_policies, holds, review requests, tenant default case timeout (ADR-0022)
│   ├── V11__hybrid_drafts.sql              # a request's draft belongs to its own task (ADR-0023)
│   ├── V12__response_gaps.sql              # responses.gaps: what an answer doesn't cover (ADR-0024)
│   ├── V13__agent_tools.sql                # agent tools over MCP: grants, tool calls, tool-data holds (ADR-0025)
│   ├── V14__tool_review_sources_and_summaries.sql  # the scope each call ran under; suggested safe summaries (ADR-0025 §8)
│   ├── V15__active_node_has_active_parent.sql  # an active node's parent is active (I7)
│   ├── V16__case_status_unanswered.sql     # a case nobody could answer isn't a system error
│   ├── V17__binding_reasoning_effort.sql   # how long a node's agent thinks (ADR-0019)
│   ├── V18__claims_answer_the_question.sql # true, but about something else: shown below the answer
│   ├── V19__gap_not_asked.sql              # a gap for a part of the question that nobody was asked (ADR-0024 §3a)
│   ├── V20__charter_changes.sql            # the change each charter version came from; versions never change (ADR-0035)
│   └── V21__erase_charters.sql             # what an old version says can be erased, all of it and for good (ADR-0036)
└── tests/
    ├── 00_helpers.sql               # test schema: assertions, deterministic ids, fixture
    ├── 10_tenancy_and_rls.sql
    ├── 20_graph_invariants.sql
    ├── 30_cases_and_flow_control.sql
    ├── 40_archival_outbox_audit.sql
    ├── 50_llm_providers.sql         # one routing model per tenant, isolated by RLS
    ├── 60_aggregation_holds.sql     # hold policies, the hold state machine, review requests, tenant timeout
    ├── 70_hybrid_drafts.sql         # a request's draft (to approve, notes, review) is a response of its own task
    ├── 80_partial_answers.sql       # gaps are well-formed and agree with the kind (answer: none; partial: some)
    ├── 90_agent_tools.sql           # token references, node tool grants, tool calls, per-claim decisions, withheld gaps
    ├── 95_charter_versions.sql      # versions and changes never change, and stay in their own graph
    ├── 96_erased_charters.sql       # an old version can be emptied, never the one in use, and never only a part
    └── mapping/                     # Postgres state -> SpiceDB relationships, compared with authz/validations
```

**Run the tests:** `./scripts/test-db.sh` with libpq env vars (`PGHOST`, `PGPORT`, `PGUSER`, `PGPASSWORD`) pointing at a superuser. The script creates a fresh database owned by a **non-superuser** role, then runs migrations and tests as that role. Superusers bypass row-level security, so RLS tests would be meaningless as one. CI (`.github/workflows/db.yml`) runs everything on **Postgres 16 (minimum) and 18**.

Requirements: Postgres ≥ 16 with the `vector` (pgvector) and `btree_gist` extensions. Self-hosted installs: a DBA creates the extensions once if the app role may not.

Background: [docs/authorization-and-privacy.md](../docs/authorization-and-privacy.md), [authz/README.md](../authz/README.md), [ADR-0006](../docs/adr/0006-postgresql.md).

---

## 1. Entity overview

```mermaid
erDiagram
    tenants ||--o{ users : has
    tenants ||--|| graphs : "one canonical"
    tenants ||--o{ graphs : "private"
    graphs ||--o{ nodes : contains
    nodes ||--o{ nodes : parent
    graphs }o--|| nodes : "anchor (private)"
    graphs ||--o{ graph_shares : "shared with"
    nodes ||--o{ node_assignments : "holder / delegate"
    nodes ||--o{ consult_links : consultable_by
    nodes ||--o{ charter_versions : versions
    graphs ||--o{ charter_changes : "changed by"
    charter_changes |o--o{ charter_versions : made
    nodes ||--o| node_bindings : binding
    nodes ||--o{ node_tools : tools
    mcp_servers ||--o{ node_tools : provides
    llm_providers ||--o{ node_bindings : "BYO key"
    projects ||--o{ project_nodes : members
    graphs ||--o{ cases : scope
    nodes ||--o{ cases : origin
    cases ||--|{ tasks : contains
    tasks ||--o{ tasks : "parent / caller"
    tasks ||--o{ responses : produces
    responses ||--o{ claims : contains
    responses ||--o| declassifications : "copy of private response"
    tasks ||--o{ hitl_requests : "asks humans"
    nodes ||--o| hold_policies : "hold policy"
    tasks ||--o| holds : "held for review"
    responses ||--o{ holds : "draft / final"
```

Tables: `tenants`, `users`, `chat_identities`, `graphs`, `graph_shares`, `nodes`, `node_assignments`, `consult_links`, `charter_versions`, `charter_changes`, `llm_providers`, `mcp_servers`, `user_credentials`, `node_bindings`, `node_tools`, `projects`, `project_nodes`, `cases`, `case_shares`, `tasks`, `responses`, `response_shares`, `claims`, `declassifications`, `hitl_requests`, `hold_policies`, `holds`, `hold_claim_decisions`, `tool_calls`, `claim_evidence`, `audit_events`, `authz_outbox`. View: `authz_relationships`.

## 2. Conventions

| Convention | Why |
|---|---|
| **Plural table names** | `case` and `user` are reserved words. Plural avoids quoting everywhere. |
| **App-generated UUIDs** (UUIDv7 recommended), no DB defaults | Time-ordered ids keep indexes compact; the app knows ids before insert (useful for Temporal workflow ids and outbox payloads). Works on Postgres 16 (no `uuidv7()` needed). |
| **`text` + `CHECK` instead of enum types** | Enum values can't be removed or renamed easily; CHECK constraints change in a normal migration. |
| **`tenant_id` on every tenant-scoped row + `UNIQUE (tenant_id, id)`** | Enables composite foreign keys, so cross-tenant references are impossible. |
| **`timestamptz` everywhere** | Unambiguous instants. |
| **Soft delete for organizational data, hard delete for private data** | Canonical nodes and users are archived/deactivated (history, audit). Archived private graphs are hard-deleted after retention (privacy). |
| **Secrets never stored**, only `secret_ref` | Keys live in Vault / k8s secrets / an envelope-encrypted store (NFR-17). |

## 3. How the database enforces the rules

Most guarantees are **structural**: the database refuses invalid states regardless of application bugs.

### Tenant isolation (I6)
- Composite foreign keys `(tenant_id, x_id) → x (tenant_id, id)` make cross-tenant references impossible.
- **Row-level security** on every tenant-scoped table, `FORCE`d so it applies to the owner role too. The app runs `SET LOCAL app.tenant_id = '<uuid>'` at the start of each transaction. Without it, queries see nothing. The catch-all test fails if any table with a `tenant_id` column lacks forced RLS and a policy.
- `tenants` has no RLS: background workers iterate tenants and set the context per tenant.

### Graph structure (authz invariants I1–I5, I7)
| Invariant | Mechanism |
|---|---|
| I1 parent in the same graph | Composite FK `(tenant_id, graph_id, parent_id) → nodes (tenant_id, graph_id, id)` |
| I2 no cycles, depth ≤ 64 | `nodes_check_hierarchy` trigger walks ancestors under a per-graph advisory lock (two concurrent moves can't form a cycle together) |
| One root per graph | Partial unique index |
| I3 consult links in one graph | Composite FKs including `graph_id` |
| I4 canonical graphs have no owner/members | CHECK constraints + `graph_shares_check` trigger |
| I5 browser/structure_admin only on canonical | Emitted only for `kind = 'canonical'` in `authz_relationships` |
| I7 an active node's parent is active | `nodes_parent_active` constraint trigger (V15), deferred to commit so a subtree can be archived in one transaction; same per-graph advisory lock as I2 |
| One holder at a time, with history | `EXCLUDE USING gist (node_id WITH =, tstzrange(starts_at, ends_at) WITH &&)` |
| Delegation always expires; never inside private graphs | CHECK + trigger |
| Private graph anchored at a canonical node the owner holds | `graphs_check_private` trigger; owner/anchor/kind immutable |

### Charter versions (ADR-0035, ADR-0036)
| Rule | Mechanism |
|---|---|
| A stored version never changes, except its search index (`embedding`, `embedding_model`) | `charter_versions_immutable` trigger |
| What an old version says can be erased, but only all of it, search index included, and for good. Its number, position and change stay | `erased_at`, the `charter_versions_erased` constraint and the same trigger |
| The version in use can't be erased: the newest one of an active node | The same trigger |
| A version is deleted only together with its node, when a private graph is purged | The same trigger, and `charter_versions_no_truncate` |
| A change never changes. Its author's name and its reasons can be emptied, because a person can ask for that, and a run that goes on adds reasons, unless they were erased | `charter_changes_immutable` trigger, `reasons_erased_at` and the `charter_changes_reasons_erased` constraint |
| A version comes from a change of its own graph (FR-D2) | `charter_versions_same_graph` trigger |
| The same change is stored once; a history that was started anew has another change 1 | `unique (graph_id, number, made_at)` |

`tasks.routing_decision -> 'charters'` holds the version of each charter that the router saw, by node id. A report that authorization
refused isn't there, only in the audit log.

### Scope: content can't cross graphs
A case belongs to one graph. Every task, response and claim carries the same `graph_id`, enforced by composite FKs:

```
cases (tenant_id, graph_id, id)
  └─ tasks     FK (tenant_id, graph_id, case_id)          + assignee FK (tenant_id, graph_id, node)
       └─ responses FK (tenant_id, graph_id, task_id)     + author = assignee FK (tenant_id, task_id, author_node_id)
            └─ claims FK (tenant_id, graph_id, response_id)
```

So a canonical case can't assign work to a private node, and a private claim can't sit inside a public response. That holds even if the orchestrator has a bug. The same pattern ties a human request's draft (to approve, notes, or a held answer to review) and a hold's draft and final response to their own task: FK `(tenant_id, task_id, draft_response_id) → responses (tenant_id, task_id, id)`. Other chain rules: the root task is assigned to the case's origin; a child task's `caller_node_id` **is** its parent task's assignee (composite FK); one submitted response per task; a case's final answer comes from its own scope.

### Information-flow control at the data layer
`claims_check_derivation` checks every aggregated claim against the claims it was derived from (`derived_from_claim_ids`):
- all source claims are in the **same scope**
- the label is **at least as restrictive** as the strictest source (`public < internal < confidential < restricted`)
- **no sensitivity category is dropped** (`hr`, `compensation`, ...)

The flow guard in the app does the real-time work. This trigger guarantees that labels can only get stricter as content is aggregated.

### Declassification (ADR-0010)
The only legal way across scopes. `declassifications_check` requires:
- the source is a response in an **active private** graph
- the approver is that graph's **owner**
- the target is a response in the **canonical** graph authored by the private graph's **anchor node**

`source_graph_id` is recorded from the source row, not trusted from input. Records are immutable, and they survive the purge of the private graph (the source reference becomes NULL).

### Private-graph lifecycle (ADR-0016)
- `archive_orphaned_private_graphs()` archives active private graphs whose owner no longer holds the anchor node, or is deactivated. Retention comes from `tenants.settings.private_graph_retention_days`, default 30.
- Triggers call it when a holder assignment changes and when a user is deactivated. A scheduled workflow also calls it periodically, to catch hand-overs that were scheduled in advance.
- `purge_expired_private_graphs()` hard-deletes graphs past retention: cases first, then the graph cascade. Declassified copies and audit events remain.
- Archived graphs can't be reactivated.

### Aggregation holds (ADR-0022)
| Rule | Mechanism |
|---|---|
| One policy per node, one tenant default (`node_id` null) | Partial unique indexes |
| Only conditions the code can evaluate (`conflict` for now) | CHECK on `hold_policies.hold_when` and `holds.triggered`, widened by the migration that builds a condition |
| A hold's draft and final responses belong to its task | Composite FKs to `responses (tenant_id, task_id, id)` |
| One hold per task; it starts `held`, moves only as `HoldMachine` allows, ends exactly once, and never changes what it holds | `unique (task_id)` + `holds_check_transition` trigger |
| A resolved hold has a decision and a decider; a released one has neither | CHECK constraints |
| A review request names the draft it reviews | CHECK `hitl_requests_review_has_draft` |

`tasks.hold_policy` is the policy copied onto the task when it routed, so the reserved time and the hold decision use the same values. `tenants.default_case_timeout` (1 minute to 30 days, null = 3 days) applies to cases asked without a timeout.

### Partial answers (ADR-0024)
| Rule | Mechanism |
|---|---|
| `responses.gaps` is a list of `{node, reason, text}`: a known reason, a non-blank node, text ≤ 300 characters | CHECK `responses_gaps_valid` (function `response_gaps_valid`) |
| A full answer has no gaps; a partial answer has at least one | CHECK `responses_gaps_match_kind` |

Gaps restate the question, never the charter, and are visible wherever the answer is. Aggregation carries them up;
the answer text doesn't contain them. Partial rows from before V12 have one gap pointing at their text. Since V13 a
gap's reason can also be `withheld`: tool-based statements their reviewer didn't let go up (ADR-0025).

### Agent tools (ADR-0025)
| Rule | Mechanism |
|---|---|
| A token reference (`env:ORGASK_TOOL_<NAME>`, prefix checked in code) belongs to one user, in every tenant (it names one server variable) | EXCLUDE `user_credentials_one_user_per_secret` |
| Node tools list their tools explicitly: at least one, none blank (no "every tool") | NOT NULL + CHECK `node_tools_tools_named` |
| Scopes are objects naming the same arguments, with non-blank string values | CHECK `node_tools_scopes_valid` (function `node_tool_scopes_valid`) |
| Node tools record who granted them; tool data has a label (default `confidential`) | NOT NULL `granted_by`, CHECK on `label` |
| A tool call's number is unique in its task; output ≤ 16,000 characters, `truncated` exactly when cut | UNIQUE, CHECKs on `tool_calls` |
| A refused call reached no server: no credentials, no output | CHECKs on `tool_calls` |
| A hold can be triggered by `tool_data` and resolved `per_claim` | CHECKs `holds_triggered_check`, `holds_decision_check` |
| Only a held claim can be decided, once, with text exactly for a rewrite; decisions are final once the hold closes | PK, CHECKs, trigger `hold_claim_decisions_check` |
| Evidence quotes a call that ran for the claim's own task, and appears in its output (whitespace normalised); kept apart from `claims.sources` so it never goes up | trigger `claim_evidence_check`, CHECK (1–300 characters) |
| `tool_calls`, `claim_evidence` and `hold_claim_decisions` are tenant-isolated | FORCE RLS |
| A call's `scope` is a non-empty object of text values, never on a refused call (V14) | CHECK `tool_calls_scope_valid` |
| A claim's suggested `safe_summary` (1–300 characters) never quotes its own evidence, case and whitespace aside, whichever is written last (V14) | CHECK, triggers `claim_summary_check` and `claim_evidence_summary_check` |

Whether a grant is still valid (its `granted_by` still holds the node) is checked by code at each answer, because it
changes with time; V13 deleted `node_tools` rows written before it, which had no grantor.

### Audit log
`audit_events` is append-only: triggers reject UPDATE, DELETE and TRUNCATE. Object references are plain ids (no FKs), so purges never break it. `details` must contain ids, reasons and decisions only, **never private content**.

## 4. SpiceDB synchronization

```mermaid
sequenceDiagram
    participant App
    participant PG as Postgres
    participant Relay as Outbox relay (Temporal activity)
    participant SDB as SpiceDB
    App->>PG: INSERT/UPDATE nodes, assignments, cases...
    PG->>PG: trigger: INSERT authz_outbox (object_type, object_id)  [same transaction]
    Relay->>PG: SET app.tenant_id; claim pending rows (FOR UPDATE SKIP LOCKED, not_before <= now())
    Relay->>PG: SELECT * FROM authz_relationships WHERE resource_type=? AND resource_id=?
    Relay->>SDB: ReadRelationships(resource filter)
    Relay->>SDB: WriteRelationships(diff: TOUCH missing, DELETE extra)
    SDB-->>Relay: ZedToken
    Relay->>PG: mark processed, store zed_token
```

- **Syncs state, not events.** An outbox row only says "resync object X". The relay computes the desired relationships from the view at processing time. Out-of-order or duplicate rows are harmless, and a crash mid-way is fixed by the next run.
- **Full rebuild:** [`deploy/refill-permissions.sql`](../deploy/refill-permissions.sql) enqueues every object again, and the relay diffs each one. Useful after a restore. `./deploy/check.sh` says when it's needed.
- **Future-dated assignments** (e.g. OOO cover starting Monday) enqueue a second row with `not_before = starts_at`, because SpiceDB supports expiration but not "valid from".
- **Expiration** (delegation end, share expiry, archival retention) is passed through as SpiceDB relationship expiration.
- **Drafts** are not exposed to SpiceDB. Only submitted, superseded or retracted responses get relationships. Drafts are visible only through the related `hitl_requests`.
- The mapping is tested: `db/tests/mapping/*.sql` builds the orgs of `authz/validations/02` and `06` through normal inserts (and the real archival path), and the output of the view must equal the scenario's relationships **exactly**. The SpiceDB assertions and the Postgres mapping therefore can't drift apart silently.

## 5. Using it from the app (Java, later)

- Every transaction: `SET LOCAL app.tenant_id = ?` first. `SET LOCAL` resets at commit/rollback, so pooled connections don't leak tenant context. Never use plain `SET`.
- The app role must **not** be a superuser or have `BYPASSRLS`.
- Use Flyway with `locations = filesystem:db/migration` (or copy into the classpath at build time).
- Create the outbox row and the business change in the **same** transaction. Triggers already guarantee this.

## 6. Not yet modelled (later migrations)

- **Agent memory / institutional memory** (past answers with embeddings, scoped by graph): needs a decision on the embedding model per tenant and on indexing.
- **Knowledge sources** beyond MCP tools.
- **Feedback** (thumbs up/down, corrections) and **shadow-mode agreement metrics**.
- **Policies** table (limits, SLAs, label rules with tenant → subtree → node inheritance).
- **Audit log partitioning** (monthly) and a retention path that doesn't violate append-only, e.g. dropping whole old partitions.
- **GDPR erasure** procedure (anonymize users, purge their private data; what a stored charter says about a person is Q21 in the [open questions](../docs/open-questions.md)).
- Charter JSON Schema (validated in the app; stored in `charter_versions.spec`).

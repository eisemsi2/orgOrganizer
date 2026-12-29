# Architecture

> Status: proposal. Decisions are recorded in [adr/](adr/).

## 1. Overview

```mermaid
flowchart TB
    subgraph Channels
        SL[Slack app]
        TM[Teams bot]
        WEB[Web admin & trace UI]
        API[REST API]
    end

    subgraph App["OrgAsk (modular monolith, Java)"]
        GW[Channel adapters]
        subgraph Control["Control plane"]
            GS[Graph service<br/>nodes, edges, charters, projects]
            AZ[Authorizer<br/>SpiceDB client]
            ID[Identity<br/>OIDC / SCIM]
            POL[Policy service]
        end
        subgraph Exec["Execution plane"]
            ORCH[Case orchestrator<br/>Temporal workflows]
            RT[Router]
            DA[Decomposer / Aggregator]
            HITL[HITL task manager]
            FG[Flow guard]
            BA[Binding adapters<br/>configured agent, A2A, webhook, human, integration]
        end
        OB[Outbox relay]
    end

    subgraph Infra
        PG[(PostgreSQL<br/>+ pgvector)]
        TS[Temporal server]
        SDB[SpiceDB]
        LLM[LLM providers<br/>BYO keys / local]
        MCP[MCP servers<br/>Jira, GitHub, CRM, DBs...]
        EXT[External agents<br/>A2A / webhook]
    end

    SL & TM & WEB & API --> GW --> ORCH
    GW --> GS
    ORCH --> RT & DA & HITL & FG & BA
    GS --> PG
    GS --> OB --> SDB
    AZ --> SDB
    ORCH <--> TS
    BA --> LLM & MCP & EXT
    HITL --> GW
```

## 2. Planes

### Control plane
- **Graph service:** CRUD for graphs, nodes, edges, charters (versioned), bindings, projects. Source of truth in Postgres. Every change writes an **outbox** row in the same transaction.
- **Authorizer:** a thin interface over SpiceDB: `check`, `lookupResources`, `writeRelationships`. See [authorization-and-privacy.md](authorization-and-privacy.md).
- **Identity:** OIDC login, SCIM provisioning (P1), mapping chat user ids ↔ users.
- **Policy service:** limits, SLAs, autonomy levels, label rules, with inheritance tenant → subtree → node.

### Execution plane
- **Case orchestrator:** one Temporal workflow per case, one child workflow per task. Handles timers (SLAs), human waits (signals), retries and cancellation.
- **Router:** two-stage. (1) Shortlist candidates by pgvector similarity between the question and charters/projects, filtered to nodes the asking node may `ask`. (2) An LLM picks targets and explains why. Output: `ANSWER_LOCAL | DELEGATE(targets, subquestions) | ESCALATE_HUMAN | DECLINE(redirect)`.
- **Decomposer / Aggregator:** writes per-target sub-questions; merges structured child responses, detects contradictions, compresses hierarchically to avoid context explosion. Built: aggregation into cited claims with the tenant's routing model, falling back to deterministic lists ([ADR-0021](adr/0021-llm-aggregation.md)).
- **HITL task manager:** renders tasks into chat (drafts, approve/edit/reject, estimate confirmation), collects replies, sends Temporal signals.
- **Flow guard:** runs before any response leaves a task. Checks every claim's label/scope against the destination; blocks, redacts, or routes to the owner for declassification.
- **Binding adapters:** implement the Node Protocol for each binding type.

## 3. Case lifecycle

```mermaid
sequenceDiagram
    actor M as Manager (Slack)
    participant O as Orchestrator
    participant R as Router
    participant A as Node A (agent)
    participant B as Node B (hybrid)
    actor H as Human at B
    M->>O: "Who works on project X; ETA for milestone Y?"
    O->>R: route(origin=M's node)
    R-->>O: DELEGATE to A (staffing), B (estimate)
    par
        O->>A: task (subquestion)
        A-->>O: response (claims + sources)
    and
        O->>B: task (subquestion)
        B->>H: draft "~3 weeks based on 14 tickets. Confirm?"
        H-->>B: "4 weeks, QA is understaffed"
        B-->>O: response (approved by H)
    end
    O->>O: flow guard + aggregate
    O-->>M: answer + provenance
```

## 4. Task state machine

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> ROUTING
    ROUTING --> ANSWERING_LOCAL
    ROUTING --> DELEGATED
    ROUTING --> AWAITING_HUMAN
    ROUTING --> DECLINED
    DELEGATED --> AGGREGATING
    ANSWERING_LOCAL --> GUARD
    AGGREGATING --> GUARD
    AWAITING_HUMAN --> GUARD
    GUARD --> AWAITING_APPROVAL: gate required
    GUARD --> SUBMITTED
    AWAITING_APPROVAL --> SUBMITTED
    AWAITING_APPROVAL --> AWAITING_HUMAN: edit requested
    AWAITING_HUMAN --> ESCALATED: SLA breach
    ESCALATED --> AWAITING_HUMAN
    DELEGATED --> TIMED_OUT: deadline (partial)
    TIMED_OUT --> AGGREGATING
    SUBMITTED --> [*]
    DECLINED --> [*]
```

`CANCELLED` is reachable from any non-terminal state.

Hybrid nodes ([ADR-0023](adr/0023-hybrid-nodes-draft-and-approve.md)), as in the sequence in section 3: at L1 and
above, `ROUTING` goes to `ANSWERING_LOCAL` while the agent drafts, then to `AWAITING_HUMAN` with the draft attached.
From there the usual SLA, escalation and deadline apply.

Built so far for `AWAITING_APPROVAL`: **aggregation holds** ([ADR-0022](adr/0022-aggregation-holds.md)). A
delegating node's merged answer waits there when its hold policy says so (today: the children's answers
conflict). Its holder approves it or writes what goes up. If nobody decides, the timeout action applies at the
node's deadline. One hold's own lifecycle is the pure state machine `HoldMachine` (held → awaiting review →
escalated → resolved or released), mirrored by a trigger on the `holds` table.

## 5. Node Protocol

Every binding implements the same contract. External agents receive it as JSON over A2A or webhook. Internal bindings implement the Java interface.

```jsonc
// TaskRequest
{
  "protocolVersion": "0.1",
  "caseId": "c_...", "taskId": "t_...",
  "node": { "id": "n_...", "charterVersion": 7 },
  "question": "How long until milestone Y of project X?",
  "context": { "parentQuestion": "...", "project": "p_..." },
  "constraints": { "deadline": "2026-12-10T12:00:00Z", "budgetUsd": 0.50, "maxDepth": 2 },
  "caller": { "nodeId": "n_parent", "scope": "graph:canonical" }
}

// TaskResponse
{
  "status": "ANSWERED",            // ANSWERED | DELEGATE | NEEDS_HUMAN | DECLINED
  "answer": "About 4 weeks.",
  "confidence": 0.7,
  "claims": [
    { "text": "14 tickets open in milestone Y", "label": "INTERNAL",
      "sources": [{ "type": "mcp", "server": "jira", "ref": "PROJ-filter-123" }] }
  ],
  "delegations": [],
  "approvedBy": "u_...",           // null if autonomous
  "cost": { "inputTokens": 1200, "outputTokens": 300, "usd": 0.01 }
}
```

Rules: claims are the unit of labelling; the parent agent receives child responses only as structured data inside delimited sections (prompt-injection defense).

## 6. Data model

Implemented as versioned migrations in [`db/migration/`](../db/migration/) and tested in CI on Postgres 16 and 18. See [`db/README.md`](../db/README.md) for the entity diagram, conventions and how the database enforces tenant isolation, graph invariants, scope, label monotonicity, declassification and private-graph archival. The SpiceDB relationships are derived from it by the `authz_relationships` view.

## 7. Technology stack (Java)

See [ADR-0011](adr/0011-java-primary-language.md). Library choices are **candidates to verify** during the first spike.

| Concern | Choice |
|---|---|
| Language / runtime | Java 25 (LTS), virtual threads |
| Framework | Spring Boot (current major) |
| Build | Gradle (Kotlin DSL), multi-module, toolchains |
| DB access & migrations | jOOQ or Spring JDBC (recursive CTEs, jsonb, RLS need SQL-first access) + Flyway |
| Vector search | pgvector |
| Orchestration | Temporal Java SDK |
| Authorization | SpiceDB + `authzed-java` gRPC client |
| LLM access | Own thin `LlmClient` interface (`llm` module); OpenAI-compatible Chat Completions via the official `openai-java` SDK ([ADR-0019](adr/0019-llm-routing-and-agents.md)) |
| Tools | MCP Java SDK (client side) |
| External agents | A2A Java SDK + plain webhook |
| Slack | Slack Bolt for Java 1.59, Socket Mode ([ADR-0020](adr/0020-slack-channel.md)) |
| Teams | **Risk:** the Bot Framework Java SDK is no longer maintained. Plan to integrate with the Bot Connector / Teams REST APIs directly. Spike in P1. |
| Testing | JUnit 5, Testcontainers (Postgres, SpiceDB), Temporal testing framework, ArchUnit for module boundaries |
| Packaging | OCI image built by a Dockerfile, Docker Compose ([ADR-0026](adr/0026-docker-compose-installation.md)); Helm later |

## 8. Module layout

Current modules (see [ADR-0017](adr/0017-java-build-and-persistence-stack.md)):

```
orgask/
├── build-logic/         # convention plugin: Java 25 toolchain, -Werror, JUnit
├── platform-core/       # typed ids, UUIDv7, sensitivity labels (JDK only)
├── persistence/         # TenantTransactions (RLS context); packages db/migration for Flyway
├── authz/               # Authorizer API, SpiceDB client, outbox relay  (+ schema.zed, validations/)
├── graph/               # read model of the org graph: nodes, holders, bindings, charters
├── org-setup/           # the org from one YAML file: read, compare, apply (ADR-0027)
├── llm/                 # LlmClient, OpenAI-compatible Chat Completions client (openai-java), env: secret references
├── orchestration/       # case + task workflows (Temporal), router, aggregator, human tasks, agent seam, charter review
├── channel-slack/       # Slack over Socket Mode (Bolt): /orgask, answer DMs, answers to the asker (ADR-0020)
├── tools-mcp/           # ToolGateway over MCP Streamable HTTP (official Java SDK): agents' tools (ADR-0025)
├── test-support/        # Postgres/SpiceDB for integration tests (env vars or Testcontainers)
└── app/                 # Spring Boot application: config, REST API v0, Temporal workers, relay scheduler, ArchUnit rules
```

Planned modules, added when they get code:

```
├── graph (editing)      # graph service: CRUD, charters, projects
├── flow-guard           # label checks, redaction, declassification
├── bindings             # configured agent, human, integration, A2A, webhook adapters
├── web-api              # REST API + admin/trace UI backend
└── ee/                  # Enterprise edition modules (ADR-0013), never imported by core
    ├── license, channel-teams, identity-saml-scim, hris-import, policy-editor, analytics
```

Boundaries enforced by ArchUnit (`app/src/test/.../ArchitectureTest.java`):
- `platform-core` depends only on the JDK
- only `authz.spicedb` may use SpiceDB, gRPC or protobuf types
- only `orchestration` (and the app's wiring) may use Temporal; routing, aggregation, agents and notifiers don't touch Temporal at all
- `graph` depends on no other OrgAsk module except `platform-core`
- `org-setup` depends on `persistence` and `platform-core` only
- `orchestration.charters` (the charter review) can reach a model, but not the database, Temporal, permissions or a chat tool: it can't ask anyone ([ADR-0028](adr/0028-charter-review.md))
- only `llm` may use the OpenAI SDK (`com.openai`), and `llm` depends on no other OrgAsk module
- only `channel-slack` may use the Slack SDK (`com.slack.api`), and only `app` depends on channel modules
- only `tools-mcp` may use the MCP SDK (`io.modelcontextprotocol`); it uses only orchestration's agent seam (no
  persistence, authz, Temporal or workflows), and only `app` depends on it
- the `authz` API package doesn't depend on its implementations
- `persistence` doesn't depend on `authz`
- only `app` uses Spring Boot
- nothing outside `ee` depends on `ee`

Everything ships as one deployable ([ADR-0012](adr/0012-modular-monolith.md)); Temporal workers will scale out as separate replicas of the same image with a different profile.

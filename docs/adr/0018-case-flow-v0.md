# ADR-0018: Case flow v0 — workflows, deterministic routing and the first API

- **Status:** Accepted
- **Date:** 2026-12-10

## Context
The first end-to-end milestone: a manager asks a question at a node, it travels down the org graph as tasks, people and agents answer, and the answers roll back up with provenance. ADR-0007 chose Temporal; this ADR records how the first version uses it and which simplifications are deliberate.

## Decision

**Workflows.** One `CaseWorkflow` per case runs a child `TaskWorkflow` for the origin node. Each `TaskWorkflow` routes, then either delegates (one child `TaskWorkflow` per target, run in parallel), asks the node's human, lets the node's agent answer, or declines. Workflow ids are `case-<uuid>` / `task-<uuid>`, so signals reach a task by its database id. All I/O is in `CaseActivities`; every activity is idempotent (a retry returns what the first attempt stored).

**Routing (rule-based, replaced by the LLM router later).** A node with reports below the depth limit asks all of them (oldest first, capped by fan-out); otherwise an agent node answers, a human/hybrid node asks its holder, and anything else declines. The asker is never asked their own question. Every decision is stored on the task with its reason (NFR-14). Nodes already on the task's path are never candidates (FR-B7).

**Authorization.** Opening a case requires `ask` on the origin node. Every delegation hop requires `accept_task_from` (target ← delegating node), checked fully consistent; refused targets are dropped and the reason says so. Viewing a case requires `case#view`, except that the asker always sees their own case (read-your-writes before the outbox relay has synced it).

**Humans (FR-C3).** A human request has an SLA (the node binding's, else the case's). Missing it first re-notifies the same person, then asks the holder of the parent node; the earlier request stays answerable. After that the task waits until its deadline, then times out.

**Deadlines.** A case has a timeout; each level of delegation gets a deadline up to one minute earlier than its parent's (a pure function of the task input, so the workflow and the stored `tasks.deadline` agree), so children finish before their parent aggregates. Children still running at the parent's deadline are cancelled and recorded as timed out; the answer is then partial (FR-B8 partially).

**Aggregation (deterministic).** The parent's answer lists each answered child and names the ones that did not answer (timed out, declined with reason, failed). Every child claim is carried up unchanged with a provenance link, so labels and categories never weaken. Such responses are recorded as `produced_by = 'system'` (migration V8) until the LLM aggregator and human approval of aggregated answers exist.

**Agents.** `AgentAnswerer` is the seam; the application declines agent tasks until LLM support lands. LLM access will use the providers' **direct Java SDKs** behind our own interface (open question Q4, decided).

**API v0 and identity.** `POST /api/v0/cases`, `GET /api/v0/cases/{id}`, `GET /api/v0/inbox`, `POST /api/v0/inbox/{id}/answer`. Until OIDC (Phase 1), callers can only be identified by the development headers `X-OrgAsk-Tenant` / `X-OrgAsk-User`, enabled with `orgask.security.dev-identity.enabled` (default **off**; never on a reachable deployment).

**Workflow payloads** are records serialized by Temporal's Jackson converter; they must not declare `getX()`/`isX()` helpers, which Jackson writes as properties it cannot read back (a test round-trips every payload).

**Tests** run the real workflows on Temporal's test server: in-memory with time skipping for SLA and deadline scenarios, and bound to a port for the application test so the production client wiring is exercised.

## Consequences
- A full question → answer loop works without any LLM, which keeps the core mechanics testable and deterministic.
- Broadcasting the question unchanged to all reports is noisy for wide trees; the LLM router (charter similarity + choice) and tailored sub-questions (FR-B3) are the next step.
- Aggregated answers are not yet approved by the node's human (autonomy levels, FR-C2).
- The dev identity headers must be replaced by OIDC before any shared deployment.

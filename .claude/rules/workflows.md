---
paths:
  - "orchestration/**"
  - "app/src/main/java/com/orgask/app/OrchestrationConfiguration.java"
---

# Orchestration / Temporal rules (ADR-0007, ADR-0018)

Workflow code (`orchestration.workflow.*WorkflowImpl`) must be deterministic, because Temporal replays it from history:
- No I/O, DB, network, `System.currentTimeMillis()`, `UUID.randomUUID()`, `Random`, threads, or mutable statics in
  workflow code. Use `Workflow.currentTimeMillis()`, `Workflow.randomUUID()`, `Workflow.sleep`, and activities for
  anything with side effects.
- Changing the logic of a workflow that may have running executions requires `Workflow.getVersion` branching (or an
  explicit note that v0 has no live executions to preserve). Ask if unsure.
- Activities (`CaseActivitiesImpl`) must be idempotent: they can be retried. Use deterministic ids / upserts.
- Every type that crosses the workflow boundary (inputs, outputs, signals) is a record added to
  `PayloadSerializationTest`.
- Workflow ids come from `WorkflowIds`, never ad-hoc strings.

Business logic (routing, aggregation, agents, notifiers) stays in plain Java packages with unit tests and no Temporal.
Every delegation hop is authorized node→node with `accept_task_from`; flow limits (`CaseLimits`: depth, fan-out,
timeout, SLA) are enforced, never bypassed.

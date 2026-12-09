# ADR-0007: Temporal for case orchestration

- **Status:** Accepted
- **Date:** 2026-12-09

## Context
A case is a long-running, branching workflow: fan-out to many nodes, waits on humans for hours or days, SLA timers, escalation, retries on LLM failures, partial results, cancellation. Hand-rolling this on queues and cron is error-prone.

## Decision
Each case is a Temporal workflow; each node task is a child workflow. Human replies arrive as signals; SLAs are durable timers; LLM/tool calls are activities with retry policies. We use the Temporal Java SDK.

## Consequences
- Exactly-once state transitions and crash-safe waits come for free.
- Workflow code must be deterministic (no direct I/O, time or randomness in workflow code); team must learn these constraints.
- Workflow versioning is needed when changing running workflow logic.
- Temporal server is an extra component for self-hosters (can use Postgres as its persistence).

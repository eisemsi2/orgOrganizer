# ADR-0015: Case visibility does not flow up the hierarchy

- **Status:** Accepted
- **Date:** 2026-12-09

## Context
Any node owner can ask questions (ADR-0002). If every question were automatically visible to the asker's managers, managers would self-censor and the product would feel like a monitoring tool. At the same time, managers are accountable for the answers their teams give.

## Decision
- A **case** (the question and its final answer) is visible to the asker, the current operators of the origin node, and explicit (expiring) shares.
- A **task** is visible to everyone who manages the assignee node, plus case viewers.
- A **response** is visible to everyone with content access to the author node, plus case viewers.

Managers therefore see what their subtree was asked and what it answered, but not other branches of the case or the asker's original question context beyond the task itself.

## Consequences
- Implemented in `authz/schema.zed` (`case.view`, `task.view`, `response.view`) and tested in `authz/validations/04-cases-tasks-responses.yaml`.
- Reversible by a one-line schema change if a tenant wants upward visibility; a per-tenant policy toggle can be added later.
- Sub-question text sent to a node must be written so it makes sense on its own (the assignee doesn't see the full case).

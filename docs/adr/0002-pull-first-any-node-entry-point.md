# ADR-0002: Pull-first; any node is an entry point

- **Status:** Accepted
- **Date:** 2026-12-09

## Context
The system could be optimized for *pull* (someone asks a question that fans out) or *push* (information and alerts bubble up continuously). These lead to different engine designs.

## Decision
The primary value is **pull**. Any node owner, not only the CEO, can ask questions about their reachable graph. Example: an engineering manager asks "who is working on project X and how long until milestone Y?"

## Consequences
- The orchestrator is built around request → decompose → aggregate cases.
- Permissions are relative to the asking node (`ask`/`manage` in ReBAC), not global roles.
- Cross-cutting questions require **projects** as a first-class entity for routing.
- Judgment questions (estimates) make the hybrid binding (agent drafts, human confirms) a primary path.
- Push flows (scheduled reports, bubble-up signals) are later features built on the same case engine.

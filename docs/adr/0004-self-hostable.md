# ADR-0004: Self-hostable deployment

- **Status:** Accepted
- **Date:** 2026-12-09

## Context
Target customers are privacy-sensitive SMEs. Org data, HR-adjacent questions and private graphs are sensitive.

## Decision
The product must be deployable on customer infrastructure (Docker Compose and Helm). A managed offering may come later, but the architecture must never require one.

## Consequences
- Minimize moving parts: app + Postgres + Temporal + SpiceDB, with Temporal and SpiceDB able to use the same Postgres server.
- No telemetry by default; must run without outbound internet except configured LLM endpoints.
- Versioned migrations and tested upgrade paths become our responsibility.
- Licensing and updates must work offline.

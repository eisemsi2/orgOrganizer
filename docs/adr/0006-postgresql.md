# ADR-0006: PostgreSQL as the primary datastore

- **Status:** Accepted
- **Date:** 2026-12-09

## Context
The org graph is small (≤ 5k nodes) and mostly a tree. We need relational data, JSON (charters), vectors (routing, memory), row-level security and a single store that is easy to self-host.

## Decision
PostgreSQL is the source of truth. Graph traversals use recursive CTEs (optionally `ltree`). Vector search uses pgvector. Every table carries `tenant_id` with row-level security.

## Consequences
- No separate graph database or vector database to operate.
- SpiceDB's relationship store is derived from Postgres via an outbox.
- A dedicated vector store can be added later behind an interface if needed.

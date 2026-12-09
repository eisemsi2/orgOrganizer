# ADR-0008: SpiceDB (ReBAC) for authorization

- **Status:** Accepted
- **Date:** 2026-12-09

## Context
Access rules are recursive (ancestors manage descendants), relational (delegates, consults, shared-with) and change on every reorg. Private graphs must be provably invisible to ancestors. RBAC needs a role per subtree; ABAC needs tree walks in policies. Hand-rolled authorization is where privacy bugs happen.

## Decision
Use relationship-based access control with **SpiceDB** (Apache-2.0, Zanzibar-style), backed by its own database on the customer's Postgres server. Application code depends only on an internal `Authorizer` interface. The schema and its assertions are versioned in the repo and tested in CI.

Alternatives considered: OpenFGA (equally viable, similar model); custom Postgres implementation (fewer components, higher correctness risk).

## Consequences
- Private graphs are enforced by the absence of a `parent` edge, without deny rules. See `docs/authorization-and-privacy.md`.
- Dual-write between Postgres and SpiceDB is handled with a transactional outbox; SpiceDB is rebuildable from Postgres.
- Sensitive checks use ZedTokens for read-after-write consistency.
- ReBAC covers *who can access objects*, not *what content may flow where*; a separate flow guard is still required.

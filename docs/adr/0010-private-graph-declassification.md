# ADR-0010: Private data flows up only via owner declassification

- **Status:** Accepted
- **Date:** 2026-12-09

## Context
Managers want private analysis of their own teams without exposing it upward. However, LLM-based agents leak whatever is in their context.

## Decision
Content originating in a private graph can reach a public scope **only** when the private graph's owner explicitly approves an edited **copy**. Declassification creates a new response object plus an audit event; the original is never shared. Public-scope agents never load private-scope context.

## Consequences
- Requires per-claim labels and scopes, a flow guard, and context isolation by (node, scope).
- More friction for owners who want to share; that friction is intentional.
- Delegates covering a node don't get its private graphs.

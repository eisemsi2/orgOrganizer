# ADR-0016: Archive private graphs when the owner leaves the anchor node

- **Status:** Accepted
- **Date:** 2026-12-09

## Context
A private graph is owned by a user and anchored to a node they hold (usually analysis of their team). When the owner changes role or leaves, the graph's subject matter belongs to their *former* team. It shouldn't follow them indefinitely, and it must not pass to the new holder of the anchor node.

## Decision
When the owner stops holding the anchor node, the private graph is **archived**:
1. Its agents and scheduled cases stop; no new cases can be started in it.
2. Relationships are rewritten atomically:
   `DELETE graph:G#owner@user:U`, `TOUCH graph:G#member@user:U[expiration: now + retention]`, and every existing share is capped at the same expiration.
3. During the retention window (default **30 days**, tenant-configurable) the former owner has read-only access, e.g. to export their own notes.
4. After the window, the graph's data is deleted from Postgres by a scheduled Temporal workflow. Any declassified copies already published are independent objects and are not affected.

If the owner leaves the tenant entirely, tenant-membership gating removes access immediately; data is deleted after the same window.

## Consequences
- No schema change is needed; tested in `authz/validations/06-archived-private-graph.yaml`.
- The new anchor holder starts with no private graphs. That's intentional.
- Users should be told about upcoming deletion (chat notification at archival and before deletion).

# ADR-0013: Open-core business model

- **Status:** Accepted
- **Date:** 2026-12-09

## Context
The product is self-hostable (ADR-0004) with BYO LLM keys (ADR-0005), so we can't monetize hosting or model usage. Adoption can be bottom-up (a manager starts with a private graph for their team) or top-down (leadership/IT rolls it out org-wide). Open core supports both.

## Decision
Two editions built from the same codebase:

| Community (free, self-hosted) | Enterprise (paid) |
|---|---|
| Graph building, charters, charter assistant, projects | HRIS / directory import, reorg tooling |
| Routing, decomposition, aggregation, provenance | SSO (SAML) / SCIM |
| Slack channel | Microsoft Teams channel |
| Configured agents, MCP tools, BYO keys | Policy editor with inheritance; category restrictions (FR-D7) |
| HITL L0–L4, SLAs, shadow mode | Org gap analysis & cost attribution dashboards |
| **Private graphs, flow guard, declassification, ReBAC** | Audit export, retention/erasure workflows |
| Case trace, basic audit log | Charter Git sync, node templates |
| OIDC login | Support, upgrade assistance |

Guiding rules:
1. **Privacy and security correctness are never paywalled.** Private graphs, the flow guard, context isolation and authorization stay in Community. Users must be able to trust the free product.
2. Enterprise features target **organization-wide rollout and governance** needs (identity, compliance, analytics, scale of administration), which are the needs of the buyer.
3. Enterprise code lives in clearly separated modules that the core never depends on. Core exposes extension points (SPIs) that enterprise modules implement.

## Consequences
- The module layout gets an `ee/` area; ArchUnit enforces that no core module imports from `ee/`.
- Feature activation in self-hosted installs needs an **offline-verifiable license key** (signed file, checked at startup).
- Licensing is decided in [ADR-0014](0014-licensing.md).
- The split table will change; changes are recorded by updating this ADR's successor, not this one.

# ADR-0014: Licensing: Apache-2.0 core, commercial licence for ee/

- **Status:** Accepted
- **Date:** 2026-12-09

## Context
Open core is decided ([ADR-0013](0013-open-core-business-model.md)). We need a licence for the Community edition and a plan for the Enterprise code.

## Decision
- Everything in the repository **outside `ee/`** is licensed under **Apache-2.0** (root `LICENSE`).
- Code under **`ee/`** will be under a separate **commercial licence** (`ee/LICENSE`) and lives in the **same repository**.
- `ee/` doesn't exist yet. Enterprise features are mostly v1/v2 on the roadmap, so the commercial licence text is written when the first `ee/` module is created.

## Consequences
- Apache-2.0 is permissive and business-friendly. It includes a patent grant, and forks or competing hosted offerings of the core are allowed. That's the accepted trade-off for adoption.
- Single repo: one build, one CI, enterprise code visible but not usable without a licence key.
- Core must never import from `ee/` (enforced by ArchUnit); `ee/` implements core extension points (SPIs).
- Before accepting outside contributions we need a contribution policy (CLA or DCO) so contributed code can be used in both editions.
- Third-party dependencies must be Apache-2.0-compatible. Check each new dependency's licence, including jOOQ's editions (open-questions Q5).

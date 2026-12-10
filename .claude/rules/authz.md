---
paths:
  - "authz/**"
  - "scripts/validate-authz.sh"
  - "scripts/relationships-from-validation.py"
  - "db/migration/*authz*"
  - "db/tests/mapping/**"
---

# Authorization rules (SpiceDB / ReBAC, ADR-0008, `authz/README.md`)

- Change `authz/schema.zed` only together with scenario tests in `authz/validations/`: add `assertTrue` for the new
  access and `assertFalse` for the access that must stay denied (privacy is mostly about the false cases).
- Run `./scripts/validate-authz.sh` after every schema change and report the real output.
- Keep the design decisions D1–D9 in `authz/README.md`: privacy by missing edge (no exclusions), separate
  manage/view_content/view_structure/edit, node→node `accept_task_from` checks, case visibility does not flow up
  (ADR-0015), everything `& in_tenant`, expiring relationships for temporary access, delegates never inherit private
  graphs, declassification creates a new object.
- Consult links: one-way, not inherited by children, not transitive (D4). Recursion goes only through ancestors.
- Any new permission or relation: document it in the permission reference tables in `authz/README.md` and, if it
  changes who sees private data, in `docs/authorization-and-privacy.md`. Ask before loosening any rule.
- Postgres is the source of truth; SpiceDB is fed by the outbox (`authz_outbox` → `AuthzOutboxRelay`). Never write
  relationships to SpiceDB directly from feature code.

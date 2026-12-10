---
paths:
  - "db/**"
  - "persistence/**"
  - "scripts/test-db.sh"
---

# Database rules (Postgres ≥ 16, ADR-0006/0017)

Migrations (`db/migration/V<n>__snake_name.sql`, Flyway):
- Never edit a migration that is on `main`. Flyway checksums it; fix forward with a new `V<n+1>`.
- Start every migration with a header comment: what changes, why (link FR/ADR), and **how to reverse it**
  (the SQL or the reason it is irreversible, e.g. data loss). Flyway community has no down migrations, so the
  reversal plan must be written down.
- Prefer expand/contract for anything that renames or removes: add new → migrate code → drop old in a later migration.
- Must run on Postgres 16 and 18 (CI tests both). Don't use syntax newer than 16.

Tenancy and RLS (invariant I6):
- Every tenant-scoped table has `tenant_id`, composite keys/FKs that include `tenant_id`, and `force row level security`
  with a policy on `current_setting('app.tenant_id')`. Copy the pattern in `V7__row_level_security.sql`.
- Application code reaches tenant data only through `TenantTransactions` (new transaction, `app.tenant_id` set
  transaction-locally). Never join an outer transaction or set the tenant with session-level `SET`.
- The app role is never superuser or `BYPASSRLS`. Tests run as a non-superuser too; a superuser test proves nothing.

Invariants I1–I6 (see `db/README.md` table) are enforced in the schema (FKs, CHECKs, triggers). A new invariant gets a
DB mechanism + a test in `db/tests/` + a row in that table.

SQL access: Spring `JdbcClient` with hand-written SQL. Every query gets an integration test against real Postgres.

Authorization mapping: if a change affects who can see/do what, update the `authz_relationships` view, the outbox
triggers, and `db/tests/mapping/` so Postgres state still maps to the relationships asserted in `authz/validations/`.

Update `db/README.md` (file tree, tables, invariants) in the same change.

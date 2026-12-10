---
paths:
  - "**/src/test/**"
  - "test-support/**"
  - "db/tests/**"
  - "authz/validations/**"
---

# Testing rules

- Naming: `*Test.java` = unit test (no network, no DB, no Temporal server); `*IT.java` = integration test using
  `TestInfrastructure` (env vars `ORGASK_TEST_*` → Testcontainers → skip).
- Business logic (router, aggregator, domain types) is tested with unit tests that do not depend on network services.
- Workflows: test with Temporal's test environment (`TestWorkflowEnvironment`), not a real server, where possible.
- Write the test first and watch it fail for the right reason before implementing.
- Test invariants and denials, not only the happy path: cross-tenant access, private graph leaks, cycles, limits.
- Never `@Disabled`, delete, loosen assertions, or catch-and-ignore to get green. If a test is wrong, say why and fix it
  in a separate, explained change.
- When reporting, distinguish passed / failed / **skipped** (ITs skip silently without infrastructure).
- Deterministic tests: no sleeps for timing, fixed clocks and ids where it matters (`00_helpers.sql` has deterministic ids).

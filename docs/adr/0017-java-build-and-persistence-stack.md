# ADR-0017: Java build layout and persistence stack

- **Status:** Accepted
- **Date:** 2026-12-09

## Context
ADR-0011 chose Java with Spring Boot; ADR-0012 a modular monolith. The skeleton needs concrete choices for the build, database access, and how tests get Postgres and SpiceDB.

## Decision
- **Build:** Gradle 9 (wrapper committed) with a Kotlin-DSL convention plugin (`build-logic/`, `orgask.java-conventions`) applied by every module: Java 25 toolchain, `-Werror` with all lint warnings, JUnit platform. Versions live in `gradle/libs.versions.toml`; everything else is managed by the Spring Boot BOM.
- **Framework:** Spring Boot 4.2. Only the `app` module may depend on Spring Boot (ArchUnit); library modules use plain Spring JDBC at most.
- **Modules (initial):** `platform-core` (JDK only), `persistence` (tenant transactions, migrations packaged from `db/migration`), `authz` (Authorizer API, SpiceDB client, outbox relay; lives next to `authz/schema.zed`), `test-support`, `app`. Further modules from the architecture doc are added when they get code.
- **Database access:** Spring `JdbcClient` with hand-written SQL for now (resolves open question Q5 for the skeleton). The schema relies on recursive CTEs, RLS, triggers and composite keys, which are clearest as SQL. Revisit jOOQ if query volume makes type-safe generation worthwhile.
- **Tenant context:** all tenant-scoped work goes through `TenantTransactions`, which starts a new transaction and sets `app.tenant_id` transaction-locally.
- **Base package:** `com.orgask`, matching the product name (Q3) and the `orgask.com` domain, which also serves as the Maven Central `groupId` namespace (verified by DNS). Written `OrgAsk` in prose; lowercase only where identifiers require it. Configuration prefix `orgask.*`, environment variables `ORGASK_*`, database role `orgask_app`.
- **Integration tests:** `TestInfrastructure` uses servers named by `ORGASK_TEST_*` env vars, else Testcontainers, else skips; CI sets `ORGASK_REQUIRE_INTEGRATION=true` so missing infrastructure fails instead of silently skipping. Tests connect as a non-superuser role so row-level security is real.
- **Outbox relay scheduling:** a Spring `@Scheduled` loop for now; moves to Temporal with the orchestration work.

## Consequences
- Contributors without Docker can still run every test against local Postgres and SpiceDB binaries.
- Hand-written SQL needs integration tests for every query (already the pattern).
- The `authz/` directory serves both as the Gradle module and the home of the schema and its zed validations.

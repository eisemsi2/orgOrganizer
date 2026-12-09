# orgOrganizer

> Working name. An org-structure-native framework for adding AI agents and humans-in-the-loop to every level of an organization.

**Status:** early development. Design docs, the authorization schema (`authz/`), the Postgres schema (`db/`) and a Java skeleton (Spring Boot app, SpiceDB client, outbox relay) exist and are tested in CI. No product features yet.

## The idea

Every position in a company becomes a **node** in a graph that mirrors the org chart. Each node has:

- a **charter**: what it is responsible for and what it can answer
- a **binding**: who answers for it (a human, an agent, or a hybrid where an agent drafts and a human approves)

A question asked at any node (*"who is working on project X and how long until milestone Y?"*) is **routed, decomposed and delegated** down the graph. Each node answers from its own knowledge and tools or delegates further. Answers are **aggregated back up** with provenance and accountability attached.

We do **not** build agents. We provide the structure, routing, trust, privacy and human-in-the-loop plumbing that agents plug into.

Key properties:

- **Recursive setup:** each owner defines only their direct reports; the graph builds itself top-down.
- **Chat-first:** humans ask, answer and approve inside Slack / Microsoft Teams.
- **Private graphs:** any owner can build a private subgraph that ancestors cannot see. Data leaves it only through explicit owner approval.
- **Self-hostable**, with **bring-your-own LLM keys** (including local models).

## Documentation

Start at [docs/README.md](docs/README.md).

| Doc | What it covers |
|---|---|
| [Vision](docs/vision.md) | Problem, target users, positioning, differentiators |
| [Glossary & domain model](docs/glossary.md) | Nodes, charters, bindings, cases, graphs, labels |
| [Functional requirements](docs/requirements/functional.md) | What the system does |
| [Non-functional requirements](docs/requirements/non-functional.md) | Security, privacy, durability, latency, operability |
| [Architecture](docs/architecture.md) | Components, flows, Node Protocol, tech stack |
| [Authorization & privacy](docs/authorization-and-privacy.md) | SpiceDB schema, private graphs, declassification, flow guard |
| [Roadmap](docs/roadmap.md) | MVP → v1 → v2 |
| [Open questions](docs/open-questions.md) | Undecided items |
| [ADRs](docs/adr/) | Architecture decision records |

## Planned tech stack

Java 25 (LTS) · Spring Boot 4.2 · Gradle 9 · PostgreSQL · Temporal · SpiceDB · MCP (tools) · A2A / webhooks (external agents) · Slack & Teams. See [ADRs](docs/adr/).

## Development

Requirements: JDK 25, and either Docker (integration tests use Testcontainers) or local Postgres ≥ 16 with pgvector plus a SpiceDB binary.

```bash
./gradlew build                      # compile, unit + integration tests, ArchUnit rules
./scripts/validate-authz.sh          # SpiceDB schema scenarios (needs `zed` or Docker)
./scripts/test-db.sh                 # SQL migrations + database tests (needs psql and a Postgres superuser)
```

Without Docker, point the integration tests at running servers:

```bash
export ORGORG_TEST_PG_HOST=localhost ORGORG_TEST_PG_PORT=5432 \
       ORGORG_TEST_PG_ADMIN_USER=postgres ORGORG_TEST_PG_ADMIN_PASSWORD=... \
       ORGORG_TEST_SPICEDB_ENDPOINT=localhost:50051 ORGORG_TEST_SPICEDB_KEY=...
# e.g. spicedb serve --grpc-preshared-key <key> --datastore-engine memory
```

Run the app: `./gradlew :app:bootRun` with `ORGORG_DB_URL`, `ORGORG_DB_USER`, `ORGORG_DB_PASSWORD` (a non-superuser role), `ORGORG_SPICEDB_ENDPOINT`, `ORGORG_SPICEDB_KEY` and, for a local unencrypted SpiceDB, `ORGORG_SPICEDB_PLAINTEXT=true`.

| Workflow | Runs |
|---|---|
| `authz` | `zed validate` on every scenario in `authz/validations/` |
| `db` | migrations + SQL tests on Postgres 16 and 18 |
| `java` | `./gradlew build` with integration tests required |

## License

The Community edition (everything outside `ee/`) is licensed under [Apache-2.0](LICENSE). Enterprise-edition code under `ee/` (not yet created) will be under a separate commercial licence. See [ADR-0014](docs/adr/0014-licensing.md).

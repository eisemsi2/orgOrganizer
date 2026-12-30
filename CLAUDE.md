# OrgAsk

An org-chart-native framework for routing questions to AI agents and humans-in-the-loop. Every position is a
**node** with a **charter** (what it answers) and a **binding** (human, agent, or hybrid). A question asked at a
node is routed down the graph, answered, and rolled back up with provenance. We build the routing, trust, privacy
and HITL plumbing, **not** the agents.

Status: early development. Case flow v0 works end to end over REST (`/api/v0`), with LLM routing and agent answers
(ADR-0019, Meta Muse via OpenAI-compatible Chat Completions), LLM aggregation into cited claims (ADR-0021),
aggregation holds (ADR-0022), hybrid nodes whose agent drafts for the holder to approve (ADR-0023), partial answers with gaps carried up
(ADR-0024), agents with tools over MCP using the holder's own token, every tool-based statement held for that holder
(ADR-0025, `tools-mcp`), an org file (ADR-0027) that can start from a pasted list (ADR-0033), whose charters come from one line per position (ADR-0030), get missing facts from a person (ADR-0031) and are tested,
as are suggested edits (ADR-0028, ADR-0029) after a person decided who answers shared topics (ADR-0032), and in
Slack over Socket Mode (ADR-0020, `channel-slack`, off unless `orgask.slack.enabled`). Not built yet: login, graph
editor, Teams.

Product decisions that are settled (don't re-open without the user): pull-first (any manager can ask), chat-first
UI (Slack/Teams), self-hostable, bring-your-own LLM keys, private-graph data leaves only via explicit owner
approval (declassification), open core (Apache-2.0 core, `ee/` commercial). Rationale lives in `docs/adr/`.

## Where things are

| Path | What |
|---|---|
| `docs/` | Vision, glossary, requirements, architecture, roadmap, open questions. Start at `docs/README.md` |
| `docs/adr/` | Architecture Decision Records (template: `0000-template.md`) |
| `authz/schema.zed`, `authz/validations/` | SpiceDB (ReBAC) schema and its scenario tests |
| `db/migration/`, `db/tests/` | Postgres schema (Flyway `V<n>__name.sql`) and SQL tests |
| `build-logic/` | Gradle convention plugin `orgask.java-conventions` (Java 25, `-Werror`) |
| `gradle/libs.versions.toml` | All dependency versions |

Gradle modules (`com.orgask.*`): `platform-core` (JDK only: typed ids, UUIDv7, labels) → `persistence`
(`TenantTransactions`, RLS context) · `authz` (`Authorizer` API, SpiceDB client, outbox relay) · `graph` (org graph
read model) · `org-setup` (the org from one YAML file) · `orchestration` (Temporal workflows, router, aggregator, human tasks) · `test-support` → `app`
(Spring Boot, REST API, wiring, `ArchitectureTest`). Boundaries are enforced by ArchUnit; see
`.claude/rules/architecture.md`.

## Commands

```bash
./gradlew build                     # compile (-Werror), unit + integration tests, ArchUnit
./gradlew :orchestration:test --tests '*RuleBasedRouterTest'   # one test
./scripts/validate-authz.sh         # SpiceDB schema scenarios (needs zed or Docker)
./scripts/test-db.sh                # migrations + SQL tests (needs psql + Postgres superuser via PG* env vars)
./scripts/test-charters.sh          # what deploy/charters.sh asks and writes (needs nothing)
./scripts/test-compose.sh           # starts everything with Docker, asks, restarts, answers (needs Docker)
./gradlew :app:bootRun              # needs Postgres, SpiceDB, Temporal; see README "Running the app"
```

Integration tests (`*IT.java`) use servers from `ORGASK_TEST_*` env vars, else Testcontainers, else **skip**. A
skipped IT is not a passed IT: say so when reporting. CI sets `ORGASK_REQUIRE_INTEGRATION=true`.

CI (`.github/workflows/`): `java.yml` (gradle build), `db.yml` (Postgres 16 and 18), `authz.yml` (zed validations).

## Working agreements

- One feature branch + PR per feature. The user reviews and merges; Claude never merges. It pushes feature branches and
  opens PRs without asking (decided 2026-12-28), but asks before anything destructive or costly, or that uses a token.
- Docs are part of the change: update the relevant README/ADR/`docs/` page in the same PR.
- New decisions get an ADR (`docs/adr/NNNN-title.md`, next free number, status Proposed until the user accepts).
- Undecided items go in `docs/open-questions.md`, not into code as silent assumptions.
- Area-specific rules live in `.claude/rules/` and load when you touch matching files.
- Skills (`.claude/skills/`): `/feature` for any new behaviour (spec → failing test → code, unit by unit),
  `/verify` before saying anything works, `/explain` to teach a part of the system, `/try-it-review <guide>` to
  run a try-it guide live as a critical reviewer (UI, DB, Temporal, logs) when one is added or changed. The user is learning the
  codebase: explain the why, link the ADR or rule, and let them make design calls.

## Working as a team of sessions

Building, testing and reviewing are separate roles. Each one gets a fresh session: one that reviews its own work tends
to agree with itself.

- **Tester:** runs a try-it guide (`/try-it-review`) after a merge that touches it, and files each finding as an issue.
  Ask the user before a run: it costs money and uses their tokens.
- **Builder:** takes the top open issue labelled `now`, then `next`. First say who it's for and what goes wrong for them
  today. If there's no good answer, recommend `later` instead of building it.
- **Reviewer:** reviews the pull request. Advice only, at most three points, each with a quoted line and who it hurts.
  "Nothing to add" is a good result. Tests and `/code-review` stay mandatory.
- **At most two pull requests wait for the user,** counting every OrgAsk repository. With two open, don't open a third:
  test, review, or stop and say so.

Labels, highest first: `now` blocks a company trying OrgAsk, breaks the main use case, or says something false; `next`
has to be done before launch, or makes a trial clearly better; `later` is everything else.

If the folder `../orgask-company` exists (maintainers only), run these from there, with the model key loaded as in its
README:

```bash
./orgask ask "a question"    # before building: what is already decided. "Ask the founder" → put it in the PR's questions
./orgask review <PR number>  # before a merge: advice from each position
```

Their output can quote private charters. **Never paste it** into an issue, a pull request, a commit or a file here: write
your own conclusion instead.

# Engineering Principles

## General
- Optimize for correctness and maintainability, not coding speed.
- Do not implement ambiguous requirements. Ask questions.
- Never silently change approved specifications.
- Do not introduce dependencies without justification.
- Prefer simple, explicit abstractions over premature generalization.

## Architecture
- Respect established architectural boundaries.
- Keep business logic independent of UI and infrastructure.
- All important design decisions must have documented rationale.
- Identify invariants and enforce them through code and tests.
- Do not introduce a new architectural pattern without approval.

## Development Workflow
- Specification before implementation.
- Tests before implementation.
- Implement one independently verifiable unit at a time.
- Run relevant tests after every meaningful change.
- Never claim a test passed without executing it.

## Trust but Verify
- Treat generated code as untrusted until verified.
- Review your own diff before reporting completion.
- Do not suppress, skip, or weaken tests to achieve a green build.
- Report unverified assumptions and limitations.
- Never commit directly to main.

## Git
- Use feature branches.
- Keep commits small and focused.
- Never rewrite shared history.
- Never commit secrets or credentials.

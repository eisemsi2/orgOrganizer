# OrgAsk

> An org-structure-native framework for adding AI agents and humans-in-the-loop to every level of an organization.

**Status:** early development. Design docs, the authorization schema (`authz/`), the Postgres schema (`db/`) and the Java application exist and are tested in CI. The first end-to-end flow works over a REST API: ask a question at a node, it is routed down the org chart, people answer from their inbox (with SLA reminders and escalation), and answers roll up with provenance. With a model configured, an LLM router picks which reports to ask and writes each a tailored sub-question, and agent nodes answer from their charter ([ADR-0019](docs/adr/0019-llm-routing-and-agents.md)). The same model merges each node's answers into cited claims, flags disagreements and names who didn't answer ([ADR-0021](docs/adr/0021-llm-aggregation.md)). When answers disagree, the merged answer waits for the holder of the node where they meet, who approves it or writes what goes up ([ADR-0022](docs/adr/0022-aggregation-holds.md); [try it](docs/try-it/aggregation-holds.md)). On a hybrid node the agent drafts and the holder approves, edits or declines before anything goes up ([ADR-0023](docs/adr/0023-hybrid-nodes-draft-and-approve.md); [try it](docs/try-it/hybrid-nodes.md)). An agent answers the part of a question its charter covers and lists the rest as gaps, which travel up to the asker ([ADR-0024](docs/adr/0024-partial-answers-and-gaps.md); [try it](docs/try-it/partial-answers.md)). Agents can call tools on MCP servers (GitHub tested) with their node holder's own token, and every statement based on what they fetch waits for that holder to approve, rewrite or withhold it before going up ([ADR-0025](docs/adr/0025-agent-tools-over-mcp.md); [try it](docs/try-it/agent-tools.md)). With Slack turned on, people ask with `/orgask`, answer from a DM with buttons, and get the answer back in their DM thread ([ADR-0020](docs/adr/0020-slack-channel.md)). Not yet: login, a graph editor, Teams.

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
export ORGASK_TEST_PG_HOST=localhost ORGASK_TEST_PG_PORT=5432 \
       ORGASK_TEST_PG_ADMIN_USER=postgres ORGASK_TEST_PG_ADMIN_PASSWORD=... \
       ORGASK_TEST_SPICEDB_ENDPOINT=localhost:50051 ORGASK_TEST_SPICEDB_KEY=...
# e.g. spicedb serve --grpc-preshared-key <key> --datastore-engine memory --telemetry-endpoint=""
```

### Running it with Docker

For a machine that only has Docker ([ADR-0026](docs/adr/0026-docker-compose-installation.md)):

```bash
./deploy/init-env.sh               # once: writes random passwords into .env
docker compose up -d --build       # the first build takes a few minutes
docker compose ps                  # "orgask" is healthy when it's ready
./deploy/charters.sh org.yaml      # writes your org file from a list of your people, then the charters, and tests them; 1 to 30 cents
./deploy/org.sh org.yaml           # sets up your org: shows what will change, and asks first
./deploy/check.sh                  # says what's still missing, and how to fix it
```

**Does everything work?** `check.sh` ([ADR-0038](docs/adr/0038-setup-check.md)) prints one line for each item: database, permissions, questions, your org, model, Slack, people, the tools of agents, safety. It tries things out: it asks each model one tiny question, and looks up everybody who holds a position in Slack, because somebody with a wrong address would never hear about a question. It changes nothing and sends no message. It also works if OrgAsk doesn't start, and ends with an error if something is wrong. Try it: [guide](docs/try-it/setup-check.md).

**Your org is one file** ([ADR-0027](docs/adr/0027-org-from-one-file.md)): people, positions, charters and the model. Change it and run `org.sh` again. Whoever is missing from the file is removed, and the preview names them. Try it: [guide](docs/try-it/org-file.md). To write it by hand, start with `cp deploy/org.example.yaml org.yaml`.

**No file yet?** Paste a list of your people into `charters.sh`: a table, an outline or sentences ([ADR-0033](docs/adr/0033-org-from-a-list.md)). It shows the org it understood, and you correct it in your own words. Everything you paste goes to your model provider, except email addresses. Try it: [guide](docs/try-it/org-from-list.md).

**No charters yet?** Leave out `answers`. `charters.sh` asks what people come to each of these positions for, in one line, and writes the charters from your own words ([ADR-0030](docs/adr/0030-charters-from-one-line.md)). Managers' charters also name what the positions below answer, because questions get there only that way. You see everything before it's written. Try it: [guide](docs/try-it/first-charters.md).

**Charters decide who gets a question.** `charters.sh` ([ADR-0028](docs/adr/0028-charter-review.md)) writes test questions from your charters, sends them through the real router, and shows which positions overlap, which topics get stuck, and which facts contradict each other. If two charters claim the same topic, you decide who answers ([ADR-0032](docs/adr/0032-who-answers.md)). It then suggests small changes, tests each one on new questions ([ADR-0029](docs/adr/0029-charter-suggestions.md)), and writes the ones you pick into your file. The old file stays next to it. It asks nobody else in your company, and says what it costs first. Try it: [guide](docs/try-it/charter-review.md).

**Every change is kept.** `charters.sh` writes a line into `org.history.jsonl` next to your file for each run that changes something: what, why, who (your name from Git) and the test results, before and after ([ADR-0034](docs/adr/0034-charter-history.md)). What you edit by hand becomes a change of its own, and `charters.sh` compares it with the charters from before, so a topic that went missing by accident is noticed ([ADR-0037](docs/adr/0037-edits-by-hand-are-tested.md)). `./deploy/charters.sh org.yaml history` lists them, `history 3` shows everything about change 3, and `restore 2` brings back the charters as they were after change 2. None of these three asks a model. `org.sh` takes the history along, so the database knows which change each charter came from, and every routing decision records the charter versions it was made with ([ADR-0035](docs/adr/0035-charter-versions-in-the-database.md)). If a charter said something that must not be kept, such as a private phone number, take it out and load the file, and then `./deploy/org.sh org.yaml erase` empties every old charter that says it ([ADR-0036](docs/adr/0036-erasing-what-a-charter-says.md)). Try it: [guide](docs/try-it/charter-history.md).

**Where would this question go?** `./deploy/charters.sh org.yaml where "Who approves a refund?"` follows one question through the org five times and shows whom it would reach, and why. That takes a few seconds and less than a cent.

**An agent knows only its charter.** If a test question reaches an agent that has no answer, `charters.sh` asks you, and writes your answer below `knows` ([ADR-0031](docs/adr/0031-facts-for-agents.md)).

Add your own keys to `.env` under any name, for example `MODEL_API_KEY=…`, and refer to them as `env:MODEL_API_KEY`. For Slack, add the settings [below](#running-the-app). After a change, run `docker compose up -d` again.

- **No port is open**, and nobody can log in yet: people use Slack. To try the REST API on this machine, add `-f compose.yaml -f compose.dev.yaml` after `docker compose`. It trusts identity headers, so never use it for real data.
- **Stopping:** `docker compose down` keeps everything, also questions that wait for a person. `docker compose down -v` deletes everything.
- **If Postgres stays unhealthy on the very first start**, it couldn't run its setup. Either that start was interrupted, or Docker can't read this folder: Colima on a Mac, for example, shares only your home folder. In that case, move OrgAsk there. Then run `docker compose down -v`, which deletes the database, and start again.
- **`.env` holds the passwords.** Keep a copy with your backups.

### Running the app

Needs Postgres (≥ 16, with pgvector), SpiceDB and a Temporal server. For Temporal locally, the CLI's dev server is enough: `brew install temporal && temporal server start-dev`.

```bash
export ORGASK_DB_URL=jdbc:postgresql://localhost:5432/orgask ORGASK_DB_USER=orgask_app ORGASK_DB_PASSWORD=... \
       ORGASK_SPICEDB_ENDPOINT=localhost:50051 ORGASK_SPICEDB_KEY=... ORGASK_SPICEDB_PLAINTEXT=true \
       ORGASK_TEMPORAL_TARGET=localhost:7233 \
       ORGASK_DEV_IDENTITY=true   # DEVELOPMENT ONLY: trust identity headers (no login yet)
export MODEL_API_KEY=...          # only if a provider uses secret_ref 'env:MODEL_API_KEY' (LLM routing and agents)
./gradlew :app:bootRun
```

SpiceDB reports anonymous usage to authzed.com unless started with `--telemetry-endpoint=""`; OrgAsk's docs always pass it (NFR-16: no telemetry by default).

**LLM routing and agents** are configured per tenant in the database, not in the app: a row in `llm_providers` (`api_style = 'openai_compatible'`, `base_url`, `secret_ref = 'env:NAME'`, `default_model`, and `router_model` on at most one provider) and `node_bindings.kind = 'agent'` for agent nodes. The `router_model` also aggregates answers. Without one, routing and aggregation stay rule-based. Step-by-step: [Try it: LLM routing and agent answers](docs/try-it/llm-routing-and-agents.md). Client settings: `orgask.llm.timeout` (default 90s) and `orgask.llm.max-retries` (default 1).

**Slack** is off by default. To turn it on, create a Slack app from [`slack/manifest.yaml`](slack/manifest.yaml) (Socket Mode: OrgAsk connects out, so no public URL is needed), put its tokens in `SLACK_BOT_TOKEN` (`xoxb-…`) and `SLACK_APP_TOKEN` (`xapp-…`, scope `connections:write`), and set `ORGASK_SLACK_ENABLED=true`. OrgAsk finds the workspace from the token and uses the only company in the database; if there are several, startup stops and asks for `ORGASK_SLACK_TENANT_ID`. One installation serves one workspace and one company. Slack members are linked to OrgAsk users by email on first contact. Step-by-step: [Try it: OrgAsk in Slack](docs/try-it/slack.md).

The database role must not be a superuser or have `BYPASSRLS` (row-level security). There is no graph editor yet: the org comes from a file. Without Docker, `java -jar app/build/libs/app.jar org preview < org.yaml` shows what would change, and `org apply <code>` applies it.

### API v0 (ask, answer, follow a case)

```bash
H=(-H "X-OrgAsk-Tenant: $TENANT" -H "Content-Type: application/json")
# ask at a node you hold or manage
curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" localhost:8080/api/v0/cases \
     -d '{"originNodeId": "'$CEO_NODE'", "question": "Is the launch on track?", "humanSla": "PT4H"}'
# the people asked see it in their inbox, and answer
curl -s "${H[@]}" -H "X-OrgAsk-User: $SAM" localhost:8080/api/v0/inbox
curl -s "${H[@]}" -H "X-OrgAsk-User: $SAM" localhost:8080/api/v0/inbox/$REQUEST/answer -d '{"answer": "Yes, Friday."}'
# the case: status, final answer, and every node's task: its (tailored) question, router, model and routing reason
curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" localhost:8080/api/v0/cases/$CASE
```

**Reviews** ([ADR-0022](docs/adr/0022-aggregation-holds.md)): when a human-held node's merged answer has a conflict,
it waits for that node's holder. It appears in their inbox with `"kind": "review"` (questions have `"kind": "answer"`).

```bash
# the held answer: the question and the claims you may see, with the model's confidence on each conflict
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" localhost:8080/api/v0/inbox/$REQUEST/review
# send it up as is…
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" -X POST localhost:8080/api/v0/inbox/$REQUEST/approve
# …or write what goes up instead of the held claims
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" localhost:8080/api/v0/inbox/$REQUEST/rewrite -d '{"answer": "Backend needs a week."}'
```

Both return 202. A request that isn't yours is 404; one that already ended (decided, or released at its deadline) is
409. The review never shows the merged text, only the claims: a claim whose source answers you may not view is
counted in `unseenClaims`, not shown. It goes up unreviewed, with a note saying so.

**Gaps** ([ADR-0024](docs/adr/0024-partial-answers-and-gaps.md)): a case's `finalAnswer` is the answer body only. What
it doesn't cover is in `gaps`, next to it: a list of `{"node", "reason", "text"}`, where `reason` is `not_covered` (an
agent answered only part, or a node has more reports than one question may go to), `declined`, `timed_out`, `failed`,
`withheld` (statements from tool data their holder didn't release, or nobody reviewed before the deadline, ADR-0025)
or `not_asked` (a part of the question the router asked nobody about, copied from the question). Any gap anywhere
below makes the case `partially_answered`. A draft (below) shows its own `gaps` too. A case with nothing to send (the
node declined, every statement was withheld, or time ran out) is `unanswered`; `failed` means a system error.

**Drafts** ([ADR-0023](docs/adr/0023-hybrid-nodes-draft-and-approve.md)): on a hybrid node at L2, the node's agent
drafts first and the holder's inbox shows `"kind": "approve_draft"`. At L1 the draft is notes for a question
(`"kind": "answer"`, `"hasNotes": true`). If the agent couldn't draft any of it, `agentCouldNotDraft` says why.

```bash
# the draft (or notes), with every claim and its label
curl -s "${H[@]}" -H "X-OrgAsk-User: $CAROL" localhost:8080/api/v0/inbox/$REQUEST/draft
# send the draft up as is (L2 only; notes can't be approved: 409)…
curl -s "${H[@]}" -H "X-OrgAsk-User: $CAROL" -X POST localhost:8080/api/v0/inbox/$REQUEST/approve
# …or edit it: your text goes up, as sensitive as the strictest draft claim
curl -s "${H[@]}" -H "X-OrgAsk-User: $CAROL" localhost:8080/api/v0/inbox/$REQUEST/answer -d '{"answer": "Ready, pending the accessibility review."}'
```

An L2 draft nobody approves by the node's deadline goes up marked as not reviewed; L1 notes never go up.

**Hold policies** say when a node's answer waits for review. They're set by the node's holder or a manager above it.
The tenant default is set by a tenant admin. Each call returns the policy that applies afterwards (`source`: `node`,
`tenant` or `built_in`, which holds on conflicts and keeps back 4 hours). A change applies to cases that route after
it.

```bash
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" -X PUT localhost:8080/api/v0/nodes/$VP_ENG_NODE/hold-policy \
     -d '{"holdWhen": ["conflict"], "onTimeout": "withhold_held", "reserve": "PT2H"}'
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" -X DELETE localhost:8080/api/v0/nodes/$VP_ENG_NODE/hold-policy  # follow the default
curl -s "${H[@]}" -H "X-OrgAsk-User: $ADMIN" -X PUT localhost:8080/api/v0/tenant/hold-policy -d '{"holdWhen": ["conflict"]}'
```

A tenant admin can also change how long a case asked without a `timeout` runs (default 3 days, 1 minute to 30
days). Asks from Slack use it too. When the timeout is shorter than the default human SLA (4 hours), the SLA
shrinks to fit.

```bash
curl -s "${H[@]}" -H "X-OrgAsk-User: $ADMIN" -X PUT localhost:8080/api/v0/tenant/case-timeout -d '{"timeout": "P7D"}'
```

`holdWhen` is required (`[]` means never hold); only `conflict` exists so far. `onTimeout` is `release_marked`,
`withhold_held` or `withhold_all` (omit it for each condition's default), and `reserve` runs from 1 minute to 30
days (default `PT4H`).

**Agent tools** ([ADR-0025](docs/adr/0025-agent-tools-over-mcp.md); step by step: [try it](docs/try-it/agent-tools.md)).
A tenant admin registers a server and binds each user's token **reference** (`env:ORGASK_TOOL_<NAME>`, never a token: other variables are refused, so a server secret can't be sent to a tool server). A node's
holder, and only the holder, switches tools on for its agent; the holder and the managers above can see and remove
them. Anyone else gets 404. Nothing returned ever contains a secret.

```bash
curl -s "${H[@]}" -H "X-OrgAsk-User: $ADMIN" localhost:8080/api/v0/mcp-servers \
     -d '{"name": "GitHub", "endpoint": "https://api.githubcopilot.com/mcp/", "headers": {"X-MCP-Readonly": "true"}}'
curl -s "${H[@]}" -H "X-OrgAsk-User: $ADMIN" -X PUT localhost:8080/api/v0/mcp-servers/$SERVER/credentials/$PRIYA \
     -d '{"secretRef": "env:ORGASK_TOOL_GITHUB_TOKEN"}'                                   # 204
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" -X PUT localhost:8080/api/v0/nodes/$BOT/tools/$SERVER \
     -d '{"allowedTools": ["list_issues"], "allowedScopes": [{"owner": "acme", "repo": "payments-api"}], "label": "confidential"}'
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" localhost:8080/api/v0/nodes/$BOT/tools   # active, holderHasCredential
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" -X DELETE localhost:8080/api/v0/nodes/$BOT/tools/$SERVER
```

Endpoints must be `https` (or `http` on loopback) without credentials in the URL. Header names that look like
secrets (`Authorization`, `*token*`, `*key*`, `*cookie*`, …) are refused. A reference already bound to someone else
is 409.

Statements an agent based on tool data are held for the holder whose token fetched them. The review has
`"perClaim": true` and shows each held claim's `evidence` (`server`, `tool`, `arguments`, `quote`). It is decided
statement by statement; held statements left out are withheld:

```bash
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" localhost:8080/api/v0/inbox/$REQUEST/claims -d '{"claims": [
  {"claimId": "'$A'", "action": "approve"},
  {"claimId": "'$B'", "action": "rewrite", "text": "One issue needs attention this week."},
  {"claimId": "'$C'", "action": "withhold"}]}'                                   # 202
```

`approve` and `rewrite` on such a review are 409, and so is `/claims` on any other review. Once any tool call returned
data, every claim of the answer is held, cited or not (Q18), and the model's decline reason and gap texts are
replaced with fixed wording. A hybrid draft's claims carry their `evidence` too. Withheld statements reach the asker as a gap with reason `withheld`.

The review also groups held statements by where their data came from (`groups`: `id`, `label` such as
`GitHub · acme/payments-api`, `claimIds`, `withSummary`). It offers each statement the agent's suggested safe
`summary`, and says where the answer goes (`goesUpTo`: positions up to the origin, and the asker). Decide whole
groups and override single statements; `summary` sends the suggested text in place of the statement:

```bash
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" localhost:8080/api/v0/inbox/$REQUEST/claims -d '{
  "groups": {"g1": "summary", "g2": "withhold"},
  "claims": [{"claimId": "'$A'", "action": "approve"}]}'                         # 202
```

A group takes `approve`, `summary` (a statement without a summary is withheld) or `withhold`. An unknown group, a
group `rewrite`, or `summary` on a statement without one is 400.

How a case runs (routing rules, escalation, deadlines, aggregation) is described in [ADR-0018](docs/adr/0018-case-flow-v0.md).

| Workflow | Runs |
|---|---|
| `authz` | `zed validate` on every scenario in `authz/validations/` |
| `db` | migrations + SQL tests on Postgres 16 and 18 |
| `java` | `./gradlew build` with integration tests required |

## License

The Community edition (everything outside `ee/`) is licensed under [Apache-2.0](LICENSE). Enterprise-edition code under `ee/` (not yet created) will be under a separate commercial licence. See [ADR-0014](docs/adr/0014-licensing.md).

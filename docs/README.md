# Documentation index

Suggested reading order:

1. [vision.md](vision.md): why this exists and for whom
2. [glossary.md](glossary.md): the vocabulary used everywhere else
3. [requirements/functional.md](requirements/functional.md)
4. [requirements/non-functional.md](requirements/non-functional.md)
5. [architecture.md](architecture.md)
6. [authorization-and-privacy.md](authorization-and-privacy.md)
7. [roadmap.md](roadmap.md)
8. [open-questions.md](open-questions.md)

Hands-on guides, one per milestone: [your org in one file](try-it/org-file.md), [LLM routing and agents](try-it/llm-routing-and-agents.md), [OrgAsk in Slack](try-it/slack.md), [Aggregation holds](try-it/aggregation-holds.md), [Hybrid nodes](try-it/hybrid-nodes.md), [Partial answers](try-it/partial-answers.md), [Agents with tools](try-it/agent-tools.md).

## Architecture Decision Records

Decisions are recorded as ADRs in [adr/](adr/) using [the template](adr/0000-template.md). An ADR is never edited after it's accepted. To change a decision, write a new ADR that supersedes the old one.

| # | Decision | Status |
|---|---|---|
| [0001](adr/0001-record-architecture-decisions.md) | Record architecture decisions | Accepted |
| [0002](adr/0002-pull-first-any-node-entry-point.md) | Pull-first; any node is an entry point | Accepted |
| [0003](adr/0003-chat-first-ui.md) | Slack/Teams as the primary UI | Accepted |
| [0004](adr/0004-self-hostable.md) | Self-hostable deployment | Accepted |
| [0005](adr/0005-bring-your-own-llm-keys.md) | Bring-your-own LLM keys | Accepted |
| [0006](adr/0006-postgresql.md) | PostgreSQL as the primary datastore | Accepted |
| [0007](adr/0007-temporal-durable-execution.md) | Temporal for case orchestration | Accepted |
| [0008](adr/0008-spicedb-rebac.md) | SpiceDB (ReBAC) for authorization | Accepted |
| [0009](adr/0009-mcp-and-a2a.md) | MCP for tools, A2A/webhooks for external agents | Accepted |
| [0010](adr/0010-private-graph-declassification.md) | Private data flows up only via owner declassification | Accepted |
| [0011](adr/0011-java-primary-language.md) | Java as the primary language | Accepted |
| [0012](adr/0012-modular-monolith.md) | Modular monolith deployment | Proposed |
| [0013](adr/0013-open-core-business-model.md) | Open-core business model (Community / Enterprise) | Accepted |
| [0014](adr/0014-licensing.md) | Apache-2.0 core, commercial licence for `ee/` | Accepted |
| [0015](adr/0015-case-visibility.md) | Case visibility does not flow up the hierarchy | Accepted |
| [0016](adr/0016-private-graph-archival.md) | Archive private graphs when the owner leaves the anchor node | Accepted |
| [0017](adr/0017-java-build-and-persistence-stack.md) | Java build layout and persistence stack | Accepted |
| [0018](adr/0018-case-flow-v0.md) | Case flow v0: workflows, deterministic routing, first API | Accepted |
| [0019](adr/0019-llm-routing-and-agents.md) | LLM routing and agent answers via OpenAI-compatible Chat Completions | Accepted |
| [0020](adr/0020-slack-channel.md) | Slack channel over Socket Mode | Accepted |
| [0021](adr/0021-llm-aggregation.md) | LLM aggregation with cited claims | Accepted |
| [0022](adr/0022-aggregation-holds.md) | Aggregation holds: review before an answer goes up | Accepted |
| [0023](adr/0023-hybrid-nodes-draft-and-approve.md) | Hybrid nodes: the agent drafts, the holder approves (L1/L2) | Accepted |
| [0024](adr/0024-partial-answers-and-gaps.md) | Partial answers: agents answer what they can and report gaps | Accepted |
| [0025](adr/0025-agent-tools-over-mcp.md) | Agents with tools over MCP; tool data held for its holder | Accepted |
| [0026](adr/0026-docker-compose-installation.md) | Docker Compose for a small installation | Accepted |
| [0027](adr/0027-org-from-one-file.md) | The org comes from one YAML file | Accepted |
| [0028](adr/0028-charter-review.md) | The charter review asks the real router, and nobody else | Accepted |
| [0029](adr/0029-charter-suggestions.md) | Suggested charter changes are tested before a person picks them | Accepted |
| [0030](adr/0030-charters-from-one-line.md) | One line per position becomes its charter | Accepted |
| [0031](adr/0031-facts-for-agents.md) | A person answers what an agent can't, once, in its charter | Accepted |
| [0032](adr/0032-who-answers.md) | When two positions get the same question, a person decides who answers | Accepted |
| [0033](adr/0033-org-from-a-list.md) | A pasted list becomes the org file | Accepted |
| [0034](adr/0034-charter-history.md) | A history file next to the org file | Accepted |
| [0035](adr/0035-charter-versions-in-the-database.md) | Every loaded charter knows its change, and every decision its charters | Accepted |
| [0036](adr/0036-erasing-what-a-charter-says.md) | What an old charter says can be erased | Accepted |
| [0037](adr/0037-edits-by-hand-are-tested.md) | What you edit by hand is compared with the charters before it | Accepted |
| [0038](adr/0038-setup-check.md) | One command says what an installation is missing | Proposed |

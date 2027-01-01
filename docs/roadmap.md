# Roadmap

## Phase 0: Foundations (now)
- [x] Brainstorm, requirements, initial ADRs
- [x] SpiceDB schema + assertion tests (`authz/`), validated in CI
- [x] Postgres schema for the core model (`db/`), tested in CI on Postgres 16 and 18
- [x] Gradle multi-module skeleton (Java 25, Spring Boot 4.2), CI, Testcontainers setup, SpiceDB client + outbox relay
- [x] Case flow v0 on Temporal: routing, delegation, human waits with SLA escalation, deadlines, aggregation with provenance, REST API ([ADR-0018](adr/0018-case-flow-v0.md))
- [x] LLM routing (tailored sub-questions) and agent answers over OpenAI-compatible Chat Completions, Meta Muse models ([ADR-0019](adr/0019-llm-routing-and-agents.md)); try it: [guide](try-it/llm-routing-and-agents.md)
- [x] Slack channel v0 ([ADR-0020](adr/0020-slack-channel.md)): `/orgask`, answer DMs with buttons, answers back to the asker
- [x] LLM aggregation ([ADR-0021](adr/0021-llm-aggregation.md)): merged answers as cited claims, conflicts and gaps; rules as fallback
- [x] Aggregation holds ([ADR-0022](adr/0022-aggregation-holds.md)): a conflict waits for the holder of the node where it appears; approve or rewrite over REST and Slack, reserved review time, timeout actions, per-node policies; try it: [guide](try-it/aggregation-holds.md)
- [x] Hybrid nodes, L1/L2 ([ADR-0023](adr/0023-hybrid-nodes-draft-and-approve.md)): the agent drafts, the holder approves, edits or declines over REST and Slack; escalation keeps the draft; an unapproved L2 draft goes up marked; try it: [guide](try-it/hybrid-nodes.md)
- [x] Partial answers ([ADR-0024](adr/0024-partial-answers-and-gaps.md)): agents answer what their charter covers and list the rest as gaps; gaps are stored, carried up every level and shown next to the answer; try it: [guide](try-it/partial-answers.md)
- [x] Agents with tools over MCP, first PR ([ADR-0025](adr/0025-agent-tools-over-mcp.md)): the agent uses its holder's own token (GitHub's MCP server tested), within tool and scope allowlists; every statement based on tool data waits at the agent's node for its holder, who approves, rewrites or withholds it, with the quoted evidence checked by the database; never escalated, withheld at the deadline; setup and per-claim review over REST, Approve all / Withhold all in Slack; try it: [guide](try-it/agent-tools.md)
- [x] Agent tools, second PR ([ADR-0025 §8](adr/0025-agent-tools-over-mcp.md)): held statements grouped by source with group decisions, suggested safe summaries sent as rewrites, the "goes up to" path, a per-statement review modal in Slack
- [x] Docker Compose for a small installation ([ADR-0026](adr/0026-docker-compose-installation.md))
- [x] The org from one YAML file ([ADR-0027](adr/0027-org-from-one-file.md)); try it: [guide](try-it/org-file.md)
- [x] Charter review: finds overlapping, vague and contradicting charters before anyone asks ([ADR-0028](adr/0028-charter-review.md)); try it: [guide](try-it/charter-review.md)
- [x] Charter changes: suggests small edits, tests each one, and writes what you pick into the org file ([ADR-0029](adr/0029-charter-suggestions.md))
- [x] First charters: asks for one line per position and writes the charters from it ([ADR-0030](adr/0030-charters-from-one-line.md)); try it: [guide](try-it/first-charters.md)
- [x] Facts for agents: asks for the answers that an agent's charter lacks ([ADR-0031](adr/0031-facts-for-agents.md))
- [x] Who answers: asks when several positions get the same questions ([ADR-0032](adr/0032-who-answers.md))
- [x] A new org file from a pasted list of people ([ADR-0033](adr/0033-org-from-a-list.md)); try it: [guide](try-it/org-from-list.md)
- [x] Where one question would go: `charters.sh org.yaml where "question"` (FR-B11); try it: [guide](try-it/charter-review.md)
- [x] A history of all charter changes next to the org file, with reasons, test results and a way back ([ADR-0034](adr/0034-charter-history.md)); try it: [guide](try-it/charter-history.md)
- [x] The history in the database: which change each charter came from, and which charters each routing decision was made with ([ADR-0035](adr/0035-charter-versions-in-the-database.md)); try it: [guide](try-it/charter-history.md#4-in-the-running-orgask)
- [x] What an old charter says can be erased, for example a private phone number ([ADR-0036](adr/0036-erasing-what-a-charter-says.md)); try it: [guide](try-it/charter-history.md#5-something-that-must-go)
- [x] Edits by hand are compared with the charters before them ([ADR-0037](adr/0037-edits-by-hand-are-tested.md)); try it: [guide](try-it/charter-history.md#2-a-change-by-hand)
- [x] One command says what an installation is missing ([ADR-0038](adr/0038-setup-check.md)); try it: [guide](try-it/setup-check.md)
- [x] The setup check also asks the agents' tools ([ADR-0038](adr/0038-setup-check.md), 9); try it: [experiment 8](try-it/agent-tools.md#experiments)
- [ ] The running org points out a change that goes wrong with real questions (#51)
- [ ] Spikes: Slack Bolt interactive approval (L1/L2 draft-and-approve)

## Phase 1: MVP (P0 requirements)
Goal: a manager asks a project question in Slack and gets a sourced answer from a mix of agent and human nodes.

- Graph building: manual + CSV, invitations, charter assistant, versioned charters, projects
- Bindings: human (Slack), configured agent (BYO key, MCP tools), hybrid (draft & approve, estimate confirmation)
- Router, decomposer, aggregator with provenance; limits; cycle detection
- HITL: L0–L2, SLAs with escalation
- Private graphs with context isolation, flow guard, declassification
- ReBAC with SpiceDB; outbox relay
- Case trace (web) + audit log
- Docker Compose packaging; OIDC login

## Phase 2: v1 (P1)
Most Enterprise-edition (`ee/`) work starts here. Until then we only define the core extension points (SPIs) that `ee/` modules will implement.

- Teams channel, HRIS/directory import, reorg tooling
- External agents via A2A/webhook
- L3–L4 autonomy, shadow mode with agreement metrics
- Institutional memory (answer reuse), route preview, partial answers
- Standing questions, cost attribution, org gap analysis
- Charter Git sync, SSO/SCIM, policy editor, retention, erasing answers
- Helm chart, upgrade tooling

## Phase 3: v2 (P2)
- Node templates, bubble-up signals, directive cascade
- Cross-org edges (external partners)
- Compliance work (SOC 2 controls, residency)

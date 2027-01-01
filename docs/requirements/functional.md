# Functional requirements

Priority: **P0** = MVP, **P1** = v1, **P2** = later. IDs are stable; don't renumber.

## FR-A: Graph construction

| ID | Requirement | Pri |
|---|---|---|
| FR-A1 | An admin creates the root node and its direct reports, each with a charter. *First version:* with one YAML file and a command on the server ([ADR-0027](../adr/0027-org-from-one-file.md)). | P0 |
| FR-A2 | Node owners are invited (via chat/email), claim their node, refine their charter and create their own child nodes. Graph construction is recursive and distributed. | P0 |
| FR-A3 | Bootstrap the graph from one YAML file with people, positions, charters and the model. The command shows every change before it applies it, and lists all mistakes with their lines ([ADR-0027](../adr/0027-org-from-one-file.md)). *Decided 2026-12-28: YAML instead of CSV; CSV can come later.* | P0 |
| FR-A3b | Bootstrap from directory/HR systems (Google Workspace, Microsoft Entra, BambooHR, Rippling, HiBob). | P1 |
| FR-A4 | **Charter assistant:** for every position without a charter, it asks what people come to it for, in one line (until December 2026: an interview of about 5 minutes). It writes the charter from the person's own words, optionally from their documents, and invents nothing. Managers' charters name everything the positions below answer. It asks who should answer, instead of having wording approved. For questions that an agent can't answer from its charter, it asks for the answer and adds it. *First version:* a command on the org file ([ADR-0030](../adr/0030-charters-from-one-line.md), [ADR-0031](../adr/0031-facts-for-agents.md), [ADR-0032](../adr/0032-who-answers.md)); it also writes a whole new org file from a pasted list ([ADR-0033](../adr/0033-org-from-a-list.md)). Documents are still open. | P0 |
| FR-A4b | **Charter review:** finds overlapping, vague and contradicting charters before anyone asks, with test questions through the real router. It asks nobody. *First version:* a command on the org file ([ADR-0028](../adr/0028-charter-review.md)). It suggests small edits, tests each as better, worse or can't tell, and writes only what the person picks ([ADR-0029](../adr/0029-charter-suggestions.md)). | P0 |
| FR-A5 | Charters are versioned and diffable (**charter-as-code**: YAML/JSON, optional Git sync). *First version:* a history file next to the org file, with who, why, test results and a way back ([ADR-0034](../adr/0034-charter-history.md)). Edits by hand are tested, too ([ADR-0037](../adr/0037-edits-by-hand-are-tested.md)). Loading the file takes the history along, and every routing decision records the versions it was made with ([ADR-0035](../adr/0035-charter-versions-in-the-database.md)). Parents can view and comment on children's charters; approval of changes is configurable. | P0 (versioning) / P1 (Git sync) |
| FR-A6 | Reorgs: move subtrees, merge/split nodes, reassign holders. History is kept so old cases still resolve. | P1 |
| FR-A7 | Vacant nodes escalate to their parent or a configured fallback. A node whose holder is deactivated is vacant, even if the assignment wasn't ended (#21). | P0 |
| FR-A8 | One user may hold multiple nodes. | P0 |
| FR-A9 | **Projects** are first-class: link nodes and tool sources to a project so cross-cutting questions route correctly. | P0 |
| FR-A10 | Node templates (charter + tool bindings + evaluation questions) for common roles. | P2 |

## FR-B: Query routing, decomposition and aggregation

| ID | Requirement | Pri |
|---|---|---|
| FR-B1 | Any node owner can ask a question at their node via Slack/Teams (primary), web or API. | P0 |
| FR-B2 | At each node the router decides: **answer locally**, **decompose & delegate** (children / consulted nodes / project members), **escalate to human**, or **decline & redirect**. Every decision records a reason. | P0 |
| FR-B3 | Sub-questions are tailored to each recipient's charter, not broadcast verbatim. | P0 |
| FR-B4 | Aggregation merges child responses, detects contradictions and reports gaps (non-responders). Every statement in a merged answer cites the child answers it comes from, and no child answer is silently dropped ([ADR-0021](../adr/0021-llm-aggregation.md)). Gaps are structured and carried up every level; any gap below makes the answer partial ([ADR-0024](../adr/0024-partial-answers-and-gaps.md)). | P0 |
| FR-B5 | **Provenance:** every claim in a final answer traces to node → source → approver; drill-down available from chat. | P0 |
| FR-B6 | Per-case limits: max depth, fan-out, wall-clock time, cost. The wall-clock time can be chosen per case (API, Slack) and defaults to a tenant setting, else 3 days ([ADR-0022](../adr/0022-aggregation-holds.md)). | P0 |
| FR-B7 | Cycle detection across `CONSULTS` edges. | P0 |
| FR-B8 | Partial answers by deadline; the answer updates as late responses arrive. | P1 |
| FR-B9 | **Institutional memory:** reuse previous answers subject to freshness rules and the asker's permissions. | P1 |
| FR-B10 | Follow-up questions keep case context (chat thread = case). | P0 |
| FR-B11 | **Route preview / dry-run:** show which nodes a question would reach before sending. Built for an org file: `charters.sh org.yaml where "question"` follows one question five times and shows the way, what is left out on it, and the router's reasons (#47). For askers in the running org it's still open. | P1 |
| FR-B12 | **Graceful degradation:** if the routing model is unavailable, misconfigured or returns an invalid choice, routing falls back to deterministic rules and records why; a model never widens what authorization allows. | P0 |
| FR-B13 | **Answer delivery:** the asker receives the outcome and final answer where they asked; from Slack, as a reply in their DM thread with the bot. Case content is never posted to shared channels. | P0 |
| FR-B14 | **Aggregation holds:** a node's aggregated answer can be held for review by its owner before it goes up, by a per-node hold policy (tenant default). Conflicts always hold at human-owned nodes other than the origin; the owner approves or writes the answer that goes up; without a decision, a timeout action releases or withholds it ([ADR-0022](../adr/0022-aggregation-holds.md)). | P0 |
| FR-B15 | **No part of a question is lost silently:** a part that no node was asked about is listed with the answer, in the asker's own words, and so is that a node left reports out because of the fan-out limit ([ADR-0024 §3a, §3b](../adr/0024-partial-answers-and-gaps.md)). | P0 |

## FR-C: Human-in-the-loop

| ID | Requirement | Pri |
|---|---|---|
| FR-C1 | Human tasks arrive in Slack/Teams DMs with one-click actions; email and web inbox are fallbacks. | P0 |
| FR-C2 | **Autonomy ladder** per node: **L0** human only · **L1** agent prepares context, human answers · **L2** agent drafts, human approves/edits · **L3** agent answers above a confidence threshold / for allowed question classes, otherwise asks · **L4** autonomous, human gets a digest and can retract. L1–L2 on hybrid nodes: [ADR-0023](../adr/0023-hybrid-nodes-draft-and-approve.md). | P0 (L0–L2) / P1 (L3–L4) |
| FR-C3 | SLAs with escalation: reminder → delegate → parent. The parent is the nearest holder above who isn't the asker; vacant nodes are passed over, and with nobody left the task stays with its holder until the deadline (#22). | P0 |
| FR-C4 | Out-of-office delegation to a backup user or to the agent. | P1 |
| FR-C5 | Human edits to drafts are captured as feedback: the draft is kept next to the submitted answer, and the outcome (approved, edited, declined, released) is audited ([ADR-0023](../adr/0023-hybrid-nodes-draft-and-approve.md)). Metrics come with FR-C6. | P0 |
| FR-C6 | **Shadow mode:** agent drafts silently; agreement metrics are shown to the owner and used to suggest raising autonomy. | P1 |
| FR-C7 | Outbound approval gates triggered by sensitivity labels (e.g. compensation data needs confirmation before going up). Planned as the `sensitive` hold condition (FR-B14, [ADR-0022](../adr/0022-aggregation-holds.md)). | P1 |
| FR-C8 | Pre-filled estimate drafts for judgment questions (e.g. "Based on 14 open tickets and recent velocity: ~3 weeks. Confirm/adjust?"). | P0 |

## FR-D: Privacy and private graphs

| ID | Requirement | Pri |
|---|---|---|
| FR-D1 | Any node owner can create **private graphs** anchored at their node. | P0 |
| FR-D2 | Private graphs (nodes, cases, data, existence) are invisible to ancestors and to the anchor node's delegates. | P0 |
| FR-D3 | **Information flow control:** labelled claims cannot cross a scope boundary without passing the flow guard. | P0 |
| FR-D4 | **Context isolation:** an agent invocation is built for exactly one (node, graph scope). Public-scope agents never load private-scope memory or knowledge. | P0 |
| FR-D5 | **Declassification:** private content reaches a public scope only when the owner approves an edited copy. Creates a new response + audit event. | P0 |
| FR-D6 | Default visibility: ancestors can view/ask descendants; descendants cannot see ancestors' cases; peers only via `CONSULTS`; skip-level configurable. | P0 |
| FR-D7 | Category restrictions (performance, health, compensation) that apply even to ancestors, by tenant policy. | P1 |
| FR-D8 | Time-limited sharing of a private graph or single response with named users. | P1 |

## FR-E: Agent and tool integration

| ID | Requirement | Pri |
|---|---|---|
| FR-E1 | **Configured agent** binding: model + generated system prompt (from charter) + MCP tools + knowledge sources. No code. | P0 |
| FR-E2 | **External agent** binding via A2A or webhook implementing the Node Protocol. | P1 |
| FR-E3 | Tools and data via **MCP** servers. Agents call only allowlisted tools on allowlisted resources, and record every call as evidence ([ADR-0025](../adr/0025-agent-tools-over-mcp.md)). | P0 |
| FR-E4 | **On-behalf-of access:** a node's agent never has broader scopes than its holder. It uses the holder's own credentials; a node without a holder has no tools ([ADR-0025](../adr/0025-agent-tools-over-mcp.md)). | P0 |
| FR-E5 | **Bring-your-own keys**; per-node model choice; OpenAI-compatible endpoints including local models. | P0 |
| FR-E6 | Agent evaluation: run a node's agent against sample questions before enabling. | P1 |
| FR-E7 | **Partial agent answers:** an agent answers the part of a question its charter supports and lists the rest as gaps, instead of declining the whole question ([ADR-0024](../adr/0024-partial-answers-and-gaps.md)). | P1 |
| FR-E8 | **Tool data is held for its holder:** every claim built on tool data waits at its node for the holder whose credentials fetched it, who approves, rewrites or withholds it; without a decision it is withheld, and the asker sees a gap ([ADR-0025](../adr/0025-agent-tools-over-mcp.md)). | P0 |
| FR-E9 | **Reviewing tool data is quick:** held statements are grouped by source with one decision per group that can be overridden per statement, each offers an agent-written safe summary to send instead, the review shows who the answer goes up to, and it can be done in Slack ([ADR-0025 §8](../adr/0025-agent-tools-over-mcp.md)). | P1 |

## FR-F: Scheduled flows

| ID | Requirement | Pri |
|---|---|---|
| FR-F1 | Standing questions on a schedule (e.g. weekly summary), compiled into scheduled cases. | P1 |
| FR-F2 | Bubble-up signals with per-level filtering. | P2 |
| FR-F3 | Directive cascade (goals translated per node scope). | P2 |

## FR-G: Observability, audit, analytics

| ID | Requirement | Pri |
|---|---|---|
| FR-G1 | Full case trace: task tree, timings, cost, model calls, human actions (web view; summary in chat). | P0 |
| FR-G2 | Immutable audit log: views, approvals, declassifications, boundary crossings. | P0 |
| FR-G3 | Cost attribution per node, subtree, case. | P1 |
| FR-G4 | **Org gap analysis:** unanswerable questions, bottleneck nodes, over-routed nodes, human vs agent share. | P1 |
| FR-G5 | Answer feedback attributed to the responsible node. | P1 |

## FR-H: Administration

| ID | Requirement | Pri |
|---|---|---|
| FR-H1 | SSO (OIDC/SAML) and SCIM. | P1 (OIDC in P0) |
| FR-H2 | Roles: tenant admin, node owner, delegate, auditor. | P0 |
| FR-H3 | Policy editor with tenant → subtree → node inheritance. | P1 |
| FR-H4 | Retention settings and right-to-erasure workflow. *First part:* `org.sh erase` empties what old charters say ([ADR-0036](../adr/0036-erasing-what-a-charter-says.md)); answers that were given are open (Q22). | P1 |
| FR-H5 | Guided setup for per-installation Slack app and Teams bot registration (self-hosted). | P0 (Slack) / P1 (Teams) |
| FR-H6 | **Setup check:** one command says in plain words what an installation is missing, and how to fix it: servers, model, Slack, people who can't be reached, tools that an agent doesn't get, unsafe settings ([ADR-0038](../adr/0038-setup-check.md)). | P0 |

# Open questions

| # | Question | Notes / current leaning |
|---|---|---|
| Q1 | ~~Business model~~ | **Decided: open core**, see [ADR-0013](adr/0013-open-core-business-model.md). |
| Q2 | ~~License~~ | **Decided:** Apache-2.0 core, commercial licence for `ee/` in the same repo, see [ADR-0014](adr/0014-licensing.md). |
| Q11 | Contribution policy: CLA or DCO? | Needed before accepting external contributions (ADR-0014). |
| Q12 | Commercial licence text for `ee/` | Write when the first `ee/` module is created. |
| Q3 | ~~Product name~~ | **Decided: OrgAsk** (2026-12-10). Java package and Maven groupId `com.orgask`; domain `orgask.com` (to register). Trademark search still to do. |
| Q4 | ~~Spring AI vs LangChain4j vs direct SDKs behind `LlmClient`~~ | **Decided: direct provider SDKs** behind our own interface ([ADR-0018](adr/0018-case-flow-v0.md)). |
| Q5 | ~~jOOQ vs Spring JDBC~~ | **Spring `JdbcClient` for now** ([ADR-0017](adr/0017-java-build-and-persistence-stack.md)); revisit jOOQ if query volume grows. |
| Q6 | Teams integration approach given the Java Bot Framework SDK status | Spike in P1. |
| Q7 | Should `DOTTED_LINE` edges grant `ask` or only visibility? | Default: `ask` only. |
| Q8 | Skip-level default (can a grand-manager ask a leaf node directly?) | Default: allowed, configurable. |
| Q9 | How are estimates aggregated across nodes (sum, critical path, human judgment)? | Probably human judgment at the aggregating node, assisted by an agent draft. |
| Q10 | ~~Minimum supported Postgres version~~ | **Decided: 16+** with pgvector and btree_gist; CI tests 16 and 18. |
| Q13 | Should providers' "contributor" models (e.g. Meta `*-contributor`, where the provider trains on prompts and responses) be blocked, or allowed as an explicit tenant opt-in? | Not handled yet (user decision 2026-12-10); see [ADR-0019](adr/0019-llm-routing-and-agents.md). |
| Q14 | Per-case cost limit (FR-B6): budget unit, who sets it, what happens when it is reached | Token usage is recorded per response from ADR-0019; limits come later. |
| Q15 | One company with several Slack workspaces (Enterprise Grid), or one installation serving several companies: how is a workspace mapped to a tenant? | Config (one workspace = one tenant) until needed; then a lookup table behind `WorkspaceTenants` ([ADR-0020](adr/0020-slack-channel.md)). |
| Q16 | Should errors that can never succeed on retry (a database constraint violation) fail an activity at once instead of being retried for about 10 minutes (`Retries.DEFAULT`)? | Found with the agent-categories bug: the task failed only after retries ran out. Today only `IllegalArgumentException` / `IllegalStateException` are not retried. |
| Q19 | Letting tool data go up without a review each time (ADR-0025): a **standing approval** by the holder (per source and tool, for askers inside a part of the org, perhaps only up to a label, audited, revocable, with a digest), as the L3/L4 rungs of the autonomy ladder (FR-C2); or the agent using the **asker's own credentials** (after login and OAuth), so nobody sees more than they could at the source. | Not built: every statement after tool data waits for its holder (Q18). Trade-offs: retracting can't undo what the asker already read, and nobody screens a prompt injection before it goes up, so a standing approval should cover only sources the holder trusts. Needs an ADR, ideally after login. User decision pending. |
| Q18 | ~~Should every claim of an answer be held whenever any tool call returned data?~~ | **Decided (2026-12-26): yes**, cited or not, including hybrid drafts; the model's decline reason and gap texts are replaced with fixed wording ([ADR-0025 §4](adr/0025-agent-tools-over-mcp.md)). A model choosing what to cite isn't a control. |
| Q17 | Per-node aggregation preferences: may a node owner add style instructions ("lead with risks", "group by team", "estimates as ranges"), e.g. as `spec.answer_style` in the charter? Whose apply: the aggregating node's or the asker's? | Not built (user decision 2026-12-12). If added: preferences only, as delimited data ranked below the fixed rules; the guarantees (cite every claim, labels never weaken, gaps from task data) stay enforced in code after the model answers ([ADR-0021](adr/0021-llm-aggregation.md)). Revisit with the charter assistant (FR-A4) or graph editor. |
| Q20 | Should the asker be told when a chosen report was refused by authorization? | Today only the routing reason and the audit log say so, and the answer can count as complete. Telling the asker would reveal that the report exists. In practice it happens when a new node hasn't reached SpiceDB yet. Leaning: don't tell the asker, but alert whoever runs OrgAsk ([ADR-0024 §3b](adr/0024-partial-answers-and-gaps.md)). |

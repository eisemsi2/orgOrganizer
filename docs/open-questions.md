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

# ADR-0011: Java as the primary language

- **Status:** Accepted
- **Date:** 2026-12-09

## Context
We need a language with a mature ecosystem for long-running backend services, strong typing for a complex domain model, and good SDK support for our chosen infrastructure. The team prefers Java.

## Decision
Java is the primary language, targeting **Java 25 (LTS)** via Gradle toolchains, on **Spring Boot**. Virtual threads are used for I/O-heavy work (LLM, MCP and chat API calls).

SDK fit (to be verified in Phase 0 spikes):
| Need | Java support |
|---|---|
| Temporal | Official Java SDK, first-class |
| SpiceDB | Official `authzed-java` gRPC client |
| MCP | Official MCP Java SDK |
| A2A | A2A Java SDK |
| Slack | Slack Bolt for Java (official) |
| Teams | **Gap:** the Bot Framework Java SDK is no longer maintained. Use the Bot Connector / Teams REST APIs directly |
| LLMs | Spring AI, LangChain4j, or vendor SDKs behind our own `LlmClient` interface |

## Consequences
- Strong fit for Temporal, SpiceDB and Slack.
- Teams needs extra integration work.
- Much of the agent-ecosystem tooling and examples are Python/TypeScript-first. External agents in any language still plug in via A2A/webhook, so this affects only our internal configured-agent runtime.
- The web admin UI will be a separate frontend (TypeScript), decided later.

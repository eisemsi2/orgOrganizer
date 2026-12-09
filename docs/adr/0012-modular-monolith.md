# ADR-0012: Modular monolith deployment

- **Status:** Proposed
- **Date:** 2026-12-09

## Context
Self-hosters need few moving parts (ADR-0004). The domain still has clear internal boundaries (graph, authz, orchestration, flow guard, bindings, channels).

## Decision
Ship one deployable Spring Boot application made of Gradle modules with boundaries enforced by ArchUnit. The same image can run in different profiles (API/channels vs Temporal workers) to scale independently.

## Consequences
- Simple operations; one version to upgrade.
- Discipline needed to keep module boundaries clean so modules can be extracted later if ever necessary.

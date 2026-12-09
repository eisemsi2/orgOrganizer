# ADR-0005: Bring-your-own LLM keys

- **Status:** Accepted
- **Date:** 2026-12-09

## Context
Paying for and reselling model usage adds cost risk and data-processing obligations, and conflicts with self-hosting.

## Decision
Customers supply their own LLM credentials (per tenant, optionally per node). Any OpenAI-compatible endpoint is supported, including local models (vLLM, Ollama), plus native providers.

## Consequences
- Provider abstraction (`LlmClient`) with capability flags (tool calling, structured output, context size).
- Secrets live in a pluggable secret store and are never logged.
- Budgets and cost attribution remain important features, because the customer's money is at stake.
- Quality varies by chosen model; routing prompts must degrade gracefully on weaker models.

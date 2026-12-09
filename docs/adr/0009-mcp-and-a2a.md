# ADR-0009: MCP for tools, A2A/webhooks for external agents

- **Status:** Accepted
- **Date:** 2026-12-09

## Context
We don't build agents or write bespoke integrations. We need an ecosystem of tools/data connectors and a way to plug in agents built elsewhere.

## Decision
- Tools and data sources are consumed via **MCP** servers.
- External agents bind to nodes via **A2A** or a plain **webhook** implementing our Node Protocol.
- Configured (no-code) agents are our own thin runtime: charter-derived prompt + MCP tools + BYO model.

## Consequences
- The integration catalogue grows with the MCP ecosystem.
- MCP credentials must be scoped on behalf of the node holder (least privilege, NFR-18).
- The Node Protocol must be versioned and stable (NFR-11).

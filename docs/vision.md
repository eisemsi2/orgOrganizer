# Vision

## Problem

Small and mid-sized enterprises (roughly 20–2,000 employees) want to "agentify" their organization but run into the same walls:

- **Agents are islands.** A sales agent, a finance agent and an engineering agent each work alone. Nobody coordinates them, and nobody knows which one to ask.
- **Multi-agent frameworks ignore the organization.** They make you design agent topologies from scratch, even though the company already has one: the org chart. It already encodes responsibility, access rights and accountability.
- **Humans can't be removed, and shouldn't be.** Many answers (estimates, judgments, commitments) need a person. Existing tools treat human-in-the-loop as an afterthought.
- **Privacy is all-or-nothing.** A manager who wants AI analysis of their own team can't get it without exposing that data to everyone above them.

## Core insight

**The org chart is already a good routing table.** If every position is a node with a declared charter, then "who can answer this?" becomes a graph traversal, and "who is accountable for this answer?" becomes a property of the path.

## What we build

A framework, not agents:

- the **graph** (positions, charters, reporting and consulting edges)
- the **routing, decomposition and aggregation** engine
- **human-in-the-loop** plumbing that lives in Slack/Teams
- **pluggable bindings**: configured agents, external agents (A2A/webhook), deterministic integrations, humans
- **privacy**: private graphs, sensitivity labels, information-flow control, audit

## Primary use: pull

Any node owner, not just the CEO, asks questions that fan out through their subtree:

- *CEO:* "Why did Q3 gross margin drop?"
- *Engineering manager:* "Who is working on project X, and how long until milestone Y?"
- *Head of Sales:* "Which deals over $50k are at risk this month and why?"

Push flows (alerts bubbling up) and scheduled reports are secondary and come later.

## Target users

| Persona | Needs |
|---|---|
| CEO / founder | Fast, sourced answers across the company without chasing people |
| Middle manager | Answers about their subtree; private analysis of their own team |
| Individual contributor | Answer questions in seconds without leaving chat; agent drafts help |
| IT / platform admin | Self-hosted, SSO, BYO keys, audit, predictable operations |

## Differentiators

1. **Org-native routing.** Questions follow responsibility, not keyword search.
2. **Autonomy ladder with shadow mode.** Each node moves from human-only to autonomous based on *measured* agreement between agent drafts and human answers.
3. **Charter-as-code.** Charters are structured, versioned and diffable.
4. **Org gap analysis.** Unanswerable questions reveal missing ownership.
5. **Institutional memory.** Every answered case becomes scoped, searchable knowledge that outlives employee turnover.
6. **Private graph as an on-ramp.** A single manager can start privately with their team before company-wide adoption.
7. **Privacy you can verify.** Authorization by relationships (SpiceDB) plus information-flow control, so the LLM is never the component enforcing privacy.

## Business model

**Open core** ([ADR-0013](adr/0013-open-core-business-model.md)): a free, self-hosted Community edition that a single manager can start with, and a paid Enterprise edition for org-wide rollout and governance (SSO/SCIM, Teams, HRIS import, policy editor, analytics, audit export, support). Privacy and security features are never paywalled.

## Non-goals (for now)

- Building or selling our own domain agents
- Replacing HR systems, project trackers or BI tools (we integrate with them)
- Push-first monitoring / alerting products

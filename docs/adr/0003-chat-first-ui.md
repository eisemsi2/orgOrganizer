# ADR-0003: Slack/Teams as the primary UI

- **Status:** Accepted
- **Date:** 2026-12-09

## Context
Adoption depends on human-in-the-loop being nearly frictionless. People already live in Slack or Microsoft Teams.

## Decision
Asking, answering, approving, editing drafts, delegating and short trace views all happen in chat. A web app exists only for admin, the graph editor, full case traces and policies. Channels are implemented behind a `ChannelAdapter` abstraction. Slack ships first, Teams second.

## Consequences
- Interaction design is constrained by Block Kit / Adaptive Cards.
- Each self-hosted installation must register its own Slack app (from a shipped manifest) and its own Teams bot. A guided setup is required (FR-H5).
- Chat thread ↔ case mapping is a core concept.

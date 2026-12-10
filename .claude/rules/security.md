---
paths:
  - "**/src/main/**"
  - "db/migration/**"
  - "authz/schema.zed"
  - ".github/**"
---

# Security rules

- Authorization is enforced server-side, on every read and write, through `Authorizer` (SpiceDB) plus Postgres RLS.
  Never rely on the client, the chat UI, or "the caller wouldn't know the id".
- Defense in depth: RLS (tenant) and SpiceDB (relationship) checks both apply; don't remove one because the other exists.
- Private graph content leaves only through declassification approved by the owner (ADR-0010). Any code that copies,
  summarizes, aggregates, logs or sends private content upward/outward needs that check. Flag it for review.
- Sensitivity labels (`SensitivityLabel`) must be propagated, never dropped, when data is aggregated.
- LLM keys, OAuth tokens and chat credentials live in the secret store (NFR-17); the database holds only a
  `secret_ref`, never the secret. Never log them, return them from the API, or commit them.
- Don't log question/answer bodies or PII at INFO; log ids.
- Treat LLM output and external agent responses as untrusted input (prompt injection): validate and authorize anything
  they cause to happen.
- New dependencies: prefer well-maintained ones; note them in the PR for review.

---
paths:
  - "app/src/main/java/com/orgask/app/api/**"
  - "app/src/main/resources/**"
---

# API rules (REST `/api/v0`)

- Controllers are thin: validate input, resolve the `Caller`, call a service (`CaseService`, `HumanTaskService`),
  map the result. No SQL, no SpiceDB, no Temporal calls in controllers.
- Validate every external input at the boundary: required fields, ranges (e.g. `maxDepth`, `maxFanOut`), string
  lengths, durations. Reject with `IllegalArgumentException` → 400 via `ApiExceptionHandler`. Errors are RFC 9457
  `ProblemDetail`; don't leak stack traces or SQL in messages.
- Not found vs forbidden: return 404 for objects the caller may not see, so the API doesn't reveal that they exist.
- Identity comes only from `CallerResolver`. Dev identity headers (`ORGASK_DEV_IDENTITY=true`) are development-only;
  never add code paths that trust client-supplied tenant or user ids otherwise.
- The API is v0 and may change, but document any change to request/response shapes in the README API section.
- Config: new properties go in a typed `@ConfigurationProperties` record under `orgask.*`, env var `ORGASK_*`.
  Secrets come from env vars only, never defaults in `application.yaml`.

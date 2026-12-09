# Non-functional requirements

| ID | Category | Requirement | Verification |
|---|---|---|---|
| NFR-1 | Tenant isolation | Strict isolation between tenants: tenant id on every row, Postgres row-level security, per-tenant encryption keys for sensitive columns. Self-hosted installs are typically single-tenant, but the code assumes multi-tenancy. | Automated cross-tenant access tests |
| NFR-2 | Privacy correctness | No claim with a private scope may appear outside that scope without a recorded declassification event. | SpiceDB schema assertions in CI; flow-guard property tests; adversarial prompt-injection suite |
| NFR-3 | Prompt-injection resistance | Child responses, documents and tool output are **data, never instructions**. Responses use structured schemas; parent prompts embed them in delimited data sections. | Red-team test corpus |
| NFR-4 | Durability | Cases survive restarts/deploys and may wait weeks on humans. Task state transitions are exactly-once (Temporal). | Chaos tests: kill workers mid-case |
| NFR-5 | Latency | Routing decision < 3 s p90. All-agent case over 3 levels < 60 s p90 (excluding provider outages). Chat acknowledgement < 2 s. Partial results streamed. | Load tests with stubbed LLMs |
| NFR-6 | Scalability | ≤ 5k nodes per tenant; ≥ 1k concurrent cases per tenant; workers scale horizontally. | Load tests |
| NFR-7 | Cost control | Hard per-case and per-tenant monthly budget caps; cheap models for routing; answer reuse. | Budget enforcement tests |
| NFR-8 | Availability | 99.9% control plane (for managed deployments). LLM provider failure → fallback model or queued retry, never a lost case. | Fault injection |
| NFR-9 | Auditability | Append-only audit log, exportable. Every answer reproducible: prompts, model id, sources and charter versions recorded. | Audit completeness tests |
| NFR-10 | Usability | Node setup < 10 min; answering a task in chat < 30 s; first useful answer for a new tenant within one day. | Usability sessions |
| NFR-11 | Extensibility | Versioned Node Protocol and plugin SPI; new binding types, channels and policies without core changes. | Contract tests |
| NFR-12 | Compliance | Designed toward SOC 2 Type II and GDPR (DPA, residency, retention, erasure). | Control mapping |
| NFR-13 | Model agnosticism | No hard dependency on any one LLM vendor; BYO keys; local models supported. | Provider conformance tests |
| NFR-14 | Explainability | Every routing decision and every gate (approval, flow guard block) stores a human-readable reason. | Trace inspection |
| NFR-15 | i18n | Questions and answers in any language; UI strings externalized. | |
| NFR-16 | **Self-host operability** | Docker Compose and Helm. Minimal moving parts: app + Postgres + Temporal + SpiceDB (Temporal and SpiceDB may share the Postgres server). Works without outbound internet except to configured LLM endpoints. No telemetry by default. Documented, tested upgrades. | Upgrade tests from N-1, N-2 |
| NFR-17 | Secrets | LLM keys, OAuth tokens and chat credentials stored in a pluggable secret store (Vault, Kubernetes secrets, or envelope-encrypted in Postgres). Never logged. | Secret-scanning of logs |
| NFR-18 | Least privilege | Agents act on behalf of the node holder with scopes ≤ the holder's own. | Integration tests per connector |

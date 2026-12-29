---
paths:
  - "**/src/main/java/**"
  - "**/build.gradle.kts"
  - "settings.gradle.kts"
  - "build-logic/**"
  - "gradle/libs.versions.toml"
---

# Architecture rules

Modular monolith (ADR-0012): one deployable, Gradle modules with boundaries enforced by
`app/src/test/java/com/orgask/app/ArchitectureTest.java`. Never weaken or delete an ArchUnit rule to make code compile; if a
boundary seems wrong, stop and propose an ADR.

Boundaries:
- `platform-core` depends only on the JDK.
- Only `authz.spicedb` touches SpiceDB, gRPC or protobuf types. Everything else uses the `Authorizer` interface (ADR-0008).
- The `com.orgask.authz` API package does not depend on `authz.sync` or `authz.spicedb`.
- Only `tools-mcp` touches the MCP SDK (`io.modelcontextprotocol`), behind the `ToolGateway` seam in
  `orchestration.agents` (ADR-0025).
- Only `orchestration` (and wiring in `app`) uses Temporal. `orchestration.routing`, `.aggregation`, `.agents`,
  `.notify`, `.hold`, `.draft`, `.charters` are plain Java with no Temporal and no `orchestration.workflow` imports (testable
  without Temporal).
- `orchestration.charters` reaches a model and nothing else: no persistence, authz, notifiers or agents (ADR-0028).
- `graph` depends on no other OrgAsk module except `platform-core`.
- `org-setup` depends only on `persistence` and `platform-core` (ADR-0027).
- `persistence` does not depend on `authz`.
- Only `app` uses Spring Boot. Library modules may use plain Spring JDBC at most.
- Nothing outside `com.orgask.ee` depends on `ee` (ADR-0013/0014: core must build without it).

Adding things:
- New module: only when it gets real code; add to `settings.gradle.kts`, apply `orgask.java-conventions`, update
  `docs/architecture.md` section 8, and add an ArchUnit rule for its boundary.
- New dependency: version in `gradle/libs.versions.toml` (or the Spring Boot BOM), justify it in the PR, and an ADR if
  it is a framework or changes the stack. LLM access is via direct provider SDKs behind our own `LlmClient`, not Spring
  AI/LangChain4j.
- Seams (`Router`, `AgentAnswerer`, `HumanTaskNotifier`, `Authorizer`) are interfaces with a simple default impl. Add a
  new impl behind the existing seam rather than a parallel path.
- The build uses `-Werror` with all lint warnings: fix warnings, don't suppress them without a comment explaining why.

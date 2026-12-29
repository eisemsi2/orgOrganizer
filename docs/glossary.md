# Glossary & domain model

| Term | Definition |
|---|---|
| **Tenant** | An isolated customer organization. Hard isolation boundary. |
| **Graph** | A set of nodes and edges. Each tenant has exactly one **canonical graph** (the org chart) and any number of **private graphs**. |
| **Private graph** | A graph owned by a user and anchored to one of their nodes. Invisible to the anchor node's ancestors. Data leaves it only through [declassification](#declassification). |
| **Node** | A *position* or responsibility unit ("VP Sales", "EMEA Sales Ops"). **Not a person:** people move, nodes persist. |
| **Charter** | Structured, versioned description of a node: responsibilities, answerable question types, data domains, projects, KPIs, out-of-scope items. Used for routing. Stored as code (YAML/JSON). |
| **Binding** | What fulfils a node: `HUMAN`, `AGENT`, `HYBRID` (agent drafts, human approves), `INTEGRATION` (deterministic API/SQL), or `VACANT`. |
| **Holder** | The user currently occupying a node. One user may hold several nodes. |
| **Hold** | A node's merged answer kept as a draft until its holder approves it or writes what goes up, or until the timeout action applies ([ADR-0022](adr/0022-aggregation-holds.md)). Only human or hybrid nodes below the origin hold. |
| **Hold policy** | Per node, or the tenant default: when a node holds (`hold_when`, today `conflict`), what happens if nobody decides (`on_timeout`), and how much of the case it keeps back for the review (`reserve`). Set by those who may `configure` the node. |
| **Delegate** | A user temporarily operating a node (e.g. out-of-office cover). Gets the public node, **not** its private graphs. |
| **Edge** | `PARENT` (reporting line, allows delegation), `CONSULTS` (cross-functional link, allows questions), `DOTTED_LINE` (matrix orgs, visibility only, configurable). |
| **Project** | A first-class entity linking the nodes and tool sources involved in a cross-cutting effort. Helps route project questions. |
| **Case** | A question that entered the graph at an *origin node*. A durable workflow containing a tree of tasks. |
| **Task** | One node's unit of work inside a case. Has a state machine (see [architecture](architecture.md#task-state-machine)). |
| **Response** | A node's output for a task: answer, confidence, structured claims, sources, approver. Immutable once submitted; revisions create new versions. |
| **Claim** | One atomic statement inside a response, with its sources and **sensitivity label**. The unit of information-flow control. |
| **Sensitivity label** | `PUBLIC`, `INTERNAL`, `CONFIDENTIAL`, `RESTRICTED` + optional categories, the kinds of sensitive data a claim contains (`pii`, `hr`, `compensation`, `health`, `financial`, `legal`; a fixed list, used by category restrictions, FR-D7) + a **scope** (which graph it originated in). |
| <a id="declassification"></a>**Declassification** | The owner-approved act of publishing an edited **copy** of private-graph content into a public scope. Always creates a new object and an audit event. |
| **Autonomy level** | Per-node setting from L0 (human only) to L4 (autonomous with audit). See [functional requirements](requirements/functional.md#fr-c-human-in-the-loop). Built for hybrid nodes: L1 (the agent's draft is notes for the holder) and L2 (the holder approves, edits or declines the draft); L3/L4 behave as L2 for now ([ADR-0023](adr/0023-hybrid-nodes-draft-and-approve.md)). |
| **Gap** | A part of a question an answer doesn't cover: an agent's charter didn't say or a node has more reports than may be asked (`not_covered`), a node declined, timed out or failed, or nobody was asked about it (`not_asked`). Stored with the response, carried up every level, shown next to the answer; any gap makes the answer partial ([ADR-0024](adr/0024-partial-answers-and-gaps.md)). |
| **Draft** | A hybrid node's answer written by its agent and stored unsubmitted until its holder approves it, edits it or declines. Kept next to what went up, as feedback (FR-C5). |
| **Shadow mode** | The agent drafts silently while the human answers. Agreement is measured to justify raising autonomy. |
| **Knowledge source** | Documents, databases or SaaS data attached to a node, accessed with the node owner's scopes. |
| **Tool** | An action or data access exposed to an agent, normally via an MCP server. |
| **Tool grant** | What a node's **holder** switches on for its agent on one server: the allowed tools, the allowed argument scopes (e.g. one repository) and a sensitivity label. The agent calls tools with that holder's own token, so a grant by a former holder does nothing ([ADR-0025](adr/0025-agent-tools-over-mcp.md)). |
| **Tool-data hold** | Every statement an agent based on tool data waits at the agent's node until the holder whose token fetched it approves, rewrites or withholds it, claim by claim. Never escalated; undecided statements are withheld at the deadline and show up as a `withheld` gap ([ADR-0025](adr/0025-agent-tools-over-mcp.md)). |
| **Source** (of tool data) | A server and the grant scope a call ran under, e.g. `GitHub · acme/payments-api`. A tool review groups held statements by source ([ADR-0025 §8](adr/0025-agent-tools-over-mcp.md)). |
| **Safe summary** | The agent's suggested version of a tool-based statement without names, numbers, quotes or links. It is offered to the holder as "Send summary" and never sent unless chosen. |
| **Evidence** | The tool call and the quoted passage of its output a tool-derived claim rests on. Checked by the database to appear in that output; shown only to the holder who decides on the claim. |
| **Node Protocol** | The request/response contract every binding implements. See [architecture](architecture.md#node-protocol). |
| **Flow guard** | Component that checks every claim's label against the destination before a response crosses a scope boundary. |

## Entity relationships

```mermaid
erDiagram
    TENANT ||--o{ GRAPH : has
    TENANT ||--o{ USER : has
    GRAPH ||--o{ NODE : contains
    NODE ||--o{ NODE : "parent of"
    NODE }o--o{ NODE : consults
    NODE ||--|{ CHARTER_VERSION : "described by"
    NODE ||--|| BINDING : "fulfilled by"
    NODE }o--o| USER : holder
    NODE }o--o{ USER : delegate
    NODE ||--o{ KNOWLEDGE_SOURCE : uses
    PROJECT }o--o{ NODE : involves
    GRAPH }o--o| NODE : "private graph anchored at"
    CASE }o--|| NODE : "origin"
    CASE ||--|{ TASK : contains
    TASK }o--|| NODE : "assigned to"
    TASK ||--o{ RESPONSE : produces
    RESPONSE ||--|{ CLAIM : contains
    RESPONSE }o--o| RESPONSE : "declassified from"
```

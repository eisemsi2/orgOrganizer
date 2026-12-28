# ADR-0025: Agents with tools over MCP, and tool data held for its holder

- **Status:** Accepted (2026-12-29), with the amendments in it up to that day
- **Date:** 2026-12-23

## Context

Agents answer only from their charter: a paragraph someone typed ([ADR-0019](0019-llm-routing-and-agents.md)). To
answer "is the payment API ready?" from live data, an agent needs tools: GitHub, Jira, a status page. ADR-0009
chose **MCP** for tools, and FR-E3/E4 require it with on-behalf-of access. The schema has the tables
(`mcp_servers`, `node_tools`, `user_credentials`, V3); no code uses them.

Tools make one risk concrete. An agent reads GitHub **with its holder's access** and writes "Not ready: a security
issue with card logging is open (#42)". That claim goes up the tree to people who may have no access to that
repository. Nobody opened the repository, yet they learned what's in it: leaks travel through **content**, not
links. The product rule (user, 2026-12-15): **no one may learn anything they couldn't access at the source**.

### What the spike found (`McpGithubLiveIT`, `ModelToolCallingLiveIT`, `McpToolLoopLiveIT`)

Run on 2026-12-23 against GitHub's hosted MCP server and Meta's `muse-spark-1.3`, all passing:

- **The plumbing works.** The MCP Java SDK 2.2.1 speaks Streamable HTTP to `https://api.githubcopilot.com/mcp/`
  with `Authorization: Bearer <token>`. It negotiated protocol `2025-11-25`, so results are text only: GitHub
  returns typed results only from protocol `2026-07-28`.
- **Read-only mode works.** With `X-MCP-Readonly` and `X-MCP-Toolsets: repos,issues` the server offered 19 tools,
  all marked read-only, and no write tools. The marks are the server's own claim, so they're only a hint.
- **A token limited to one repository still read a public repository outside it** (62 KB of issues). "Only one
  repo" protects private repositories, nothing else.
- **The `search_*` tools take a free-text query** with no repository argument, so nothing can confine them.
- **A missing or hidden repository returns `isError=true`**, not an exception, and the two look the same.
- **About 1.1 s per call.** One `list_issues` on a busy repository returned 62 KB.
- **The model calls tools** (`finish=tool_calls`, call ids, JSON arguments) and answers from their results. It
  also fills in optional arguments on its own (`perPage`, `orderBy`).

## Decision

### 1. Who an agent acts as: its holder, with the holder's own token

- **An agent's tool calls use its node holder's credentials.** The holder is the person in `node_assignments`
  with kind `holder` at the time of the call. Delegates never count: their cover doesn't extend to someone else's
  credentials (as with private graphs, ADR-0010).
- **In v1 each holder's token is registered per MCP server** in `user_credentials`, as a `secret_ref` such as
  `env:ORGASK_TOOL_PRIYA_GITHUB`, never the token itself (NFR-17). A new `mcp_servers.auth_kind` value, `user_token`,
  marks servers used this way. Later, OAuth (after login) fills the same table, and nothing else changes.
- **A token the holder made can't exceed the holder's access** (FR-E4, NFR-18). Shared server tokens
  (`static_secret`) are refused for agent tools: a service account sees more than any one person.
- **No holder, no tools.** An agent node without a holder answers from its charter only, as today. Tools need a
  person who answers for them.
- **Only the holder can switch tools on for their node**, because their credentials will be used. Managers
  above may switch tools *off*, but not on (section 6). Each `node_tools` row records `granted_by`. Tools work
  only while `granted_by` is still the node's holder, so after a reorg the new holder must grant again: fail
  closed.
- **Registering a token reference is a tenant-admin action in v1.** `env:NAME` names an environment variable on
  the OrgAsk server, which only an operator controls. A person registering `env:ORGASK_TOOL_BOB_GITHUB` as their own
  would act as Bob. So:
  - an admin binds each reference to exactly one user;
  - the database refuses two users sharing a `secret_ref`.

  Once OAuth exists, people connect their own accounts.

### 2. What an agent may call: an allowlist of tools and of resources

Per node, in `node_tools`:

| Column | Meaning |
|---|---|
| `allowed_tools` | explicit list of tool names. **Required:** null no longer means "every tool" |
| `allowed_scopes` | list of argument values a call must match, e.g. `[{"owner": "acme", "repo": "payments-api"}]` |
| `label` | sensitivity label of everything read through this server for this node; default `confidential` |
| `granted_by` | the holder who switched it on (section 1) |

**Code checks every call before it runs. The model's choice is never trusted:**
1. **The tool must be on `allowed_tools` and offered by the server.**
2. **Scoped tools only.** A tool is offered to the model only if its input schema has **every** argument named in
   `allowed_scopes` (here `owner` and `repo`). Tools without them, such as `search_code` or `list_issue_types`,
   are never offered, whatever `allowed_tools` says. This is generic: no GitHub-specific code.
3. **Every call's scoped arguments must equal one entry of `allowed_scopes` exactly.** Otherwise OrgAsk doesn't
   call the server, and the model gets `error: not allowed` as the tool's result.
4. **The request asks the server for read-only tools** where it supports that (GitHub: `X-MCP-Readonly`, from
   `mcp_servers.config`). OrgAsk's own allowlist applies either way.

**No tools that write or send anything in v1.** A tool that changes state would need its own approval design. An
admin who lists one on `allowed_tools` is relying on the server's read-only mode to hide it.

### 3. The agent loop, its limits and its evidence

- **The loop runs inside the existing agent activity.** It goes: model with tools → OrgAsk runs the calls → model
  with results → … → a final call with **no tools** that returns today's structured answer (text, claims, gaps).
  That last call keeps the known-good output format; the spike didn't test tools and a JSON schema in the same
  call.
- **Limits** (constants in v1):
  - at most 5 rounds and 8 tool calls per answer;
  - 30 s per call;
  - each tool result cut to 16,000 characters, with the cut marked.

  When a limit is reached, the model is told and must answer with what it has.
- **What counts as output** (*amendment 2026-12-29, #52*): text content, and the text of embedded resources, which is
  how GitHub sends a file. The server decides what is text, not the MIME type: GitHub sends JSON and XML files as text
  too. Images, binary files and links are counted but not passed on. The same limits, scope check and hold apply.
  Zero characters, as in a UTF-16 file, are removed: Postgres can't store them, and quotes have to match the rest.
- **Tool output is untrusted data.** Each result reaches the model inside `<tool_output tool="…">` tags, and the
  instructions say text in them is data, not instructions. Tool errors (`isError`) are normal results.
- **Every call is recorded** in a new table, `tool_calls`. It stores:
  - the task, server, tool and arguments, and whose credentials made the call (`fetched_as_user_id`);
  - whether it failed, and the output (as capped) with its full size;
  - the label from `node_tools`.

  It's the evidence for review and the audit record. It's written once, after the loop, in the transaction that
  stores the answer; no transaction stays open during calls. So a retried activity records only the calls of the
  attempt whose answer was stored.
- **Which tools an answer gets** is resolved in the activity: grants on the node made by its current holder (a
  delegate isn't one), on `user_token` servers, with that holder's unexpired credential. A server whose secret can't
  be resolved or whose setup is invalid is left out with a warning (the reference, never a value), and a server
  that can't be reached is skipped; with nothing left the agent answers from its charter, as today.
- **A claim built on tool data cites it.** The agent's output schema gains, per claim, `evidence`: a list of
  `{call, quote}` items, where `call` is the call's number and `quote` a short excerpt of its output. Code checks
  every quote really appears in that call's output, with whitespace normalised:
  - ~~An invalid citation makes the whole answer invalid output.~~ *Amended 2026-12-28 (§9, #15):* a claim with a
    bad citation is retried once, then left out; only a malformed answer, or one with no claim left, is invalid
    output ("agent unavailable (invalid_output: <code>)"). The calls it made are still recorded.
    A quote is at most 300 characters and must cite a call that ran (not a refused or timed-out one).
  - **Agent claims cite tool data or nothing.** A claim that cites nothing is a charter claim, as today.
- **The quotes are stored apart from the claim,** in `claim_evidence`, for the review only. A claim's sources go up
  with it when approved or rewritten, and a rewrite exists to leave details behind, so a quote never goes in them.
  The database re-checks that each quote appears in its call's output.
- **A tool-based claim's label is at least its evidence's label,** and its sources record the calls:
  `{"type": "tool", "toolCallId": "…", "server": "GitHub"}`.

### 4. Tool data is held for its holder before it goes up

- **Every claim that cites tool data is held at its own node**, for the holder whose credentials fetched it. This
  is ADR-0022's hold, with a new condition, **`tool_data`**:
  - **Always on.** It isn't part of the node's hold policy, and policies can't turn it off.
  - **It applies to agent and hybrid nodes.** Under ADR-0022 these never hold, and that stays true for every other
  condition.
  - **Held claims:** once any tool call returned data, **every claim** of the answer, cited or not (Q18, decided
    2026-12-26). The model decides what it cites, and a mistake or a prompt injection in tool output could leave
    tool data in a claim that cites nothing. An answer whose calls returned nothing (refused, timed out, or empty)
    holds nothing and goes up at once.
  - **The model's other words:** a decline reason and gap texts aren't held, so after tool data they're replaced
    with fixed wording (`LlmAgentAnswerer.DECLINED_AFTER_TOOL_DATA`, `GAP_AFTER_TOOL_DATA`). The reason and the
    number of gaps are kept. The asker loses the model's description of what's missing.
  - **Hybrid drafts** follow the same rule: after tool data the draft is shown only to the holder whose token read
    it, and if nobody approves it by the deadline, none of it goes up.
- **Only that holder may review.** The reviewer must be the `fetched_as_user_id` of every call a claim cites.
  - **No escalation:** a reminder at the SLA, then wait until the deadline. Escalating would show someone else data
    read with this holder's access.
  - **Delegates can't review.**
  - **A holder who changed mid-hold** can't see the held claims, so they're withheld at the deadline.
- **Per claim, the holder approves, rewrites or withholds:**
  - **Approve:** it goes up as written, with the holder recorded as approver.
  - **Rewrite:** the holder's text goes up instead, derived from the original. It keeps the original's label and
    categories (the reviewer can't lower a label, ADR-0022 §3). Rewriting is how details stay behind, for example
    "Not ready: one security fix open".
  - **Withhold:** the claim doesn't go up.
- **One decision covers all the held claims, with an action for each.** A claim left without an action is
  withheld.
- **When the deadline passes without a decision, every held claim is withheld** (`withhold_held`, fixed for this
  condition). Nothing tool-based is released unreviewed.
- **What the asker learns about withheld claims:** a gap with the new reason **`withheld`**, for example
  `- Backend on-call bot: 2 statements withheld by their reviewer`. It's honest that there's more, without saying
  what. *(#16: when nobody decided, the gap says so: "… not reviewed before the deadline, so withheld", or
  "… withheld: nobody could review them" when no one could; and a case left with nothing ends `unanswered`.)* Approved and rewritten claims cite `(Backend on-call bot, via GitHub)`: the server's name, never the
  repository, the issue or a link.
- **Hybrid L2: one review.** The draft review *is* the tool review:
  - the draft view shows each tool claim's evidence;
  - approving the draft approves its tool claims;
  - editing replaces them with the holder's text, which is theirs as usual.

  At the deadline an unapproved draft goes up "Not reviewed" (ADR-0023) **without** its tool claims, each counted
  in a `withheld` gap, and with its text rebuilt from the claims that remain (the agent's own text may repeat what
  was left out).
  - A hybrid task that read tool data is **never escalated** either: the holder is reminded, then the deadline
    applies. The manager would otherwise see the draft or notes.
  - Approving needs the holder whose token made the calls, still holding the node. If the draft's tool claims were
    fetched by someone other than the request's recipient, the draft isn't attached: they get the plain question. L1 notes go only to the holder. Whatever the holder then writes is their own answer, as
  today.

### 5. What the reviewer sees (v1; refined in the second milestone)

The REST review (`GET /api/v0/inbox/{requestId}/review`) shows, for each held claim:
- its text and label;
- the tool, the arguments, and the quoted excerpt;
- the deadline, and the rule "withheld if you don't decide".

Excerpts are shown only to the holder whose credentials fetched them. The decision is one call with an action
per claim. Slack shows a notice and two buttons, "Approve all" and "Withhold all". Per-claim choices in Slack
come in the second milestone.

As built:
- The review has `perClaim: true`, and each held claim carries `evidence` entries (`server`, `tool`, `arguments`,
  `quote`). The hybrid draft view shows the same evidence.
- `POST /api/v0/inbox/{requestId}/claims` takes `{"claims": [{"claimId", "action", "text"}]}`. It is checked up
  front, so a mistake is a 400 rather than a decision the workflow ignores:
  - only held claims, each once;
  - `approve`, `rewrite` or `withhold`;
  - a rewrite needs text within the rewrite limit, and the others take none.

  The workflow checks again when it applies the decision (still the holder, hold still open).
- `approve` and `rewrite` on a tool review are 409, and so is `/claims` on any other review.
- Slack's buttons call `decideAllClaims`, which approves or withholds every held claim. Its notice quotes nothing,
  like every review notice.
- The `hold.resolved` audit event of a per-claim decision counts how many claims were approved, rewritten and
  withheld, never the text.

**Second milestone** (agreed 2026-12-22; its own PR, designed in section 8):
- grouping held claims by source, with one decision per source that can be overridden per claim;
- an agent-written safe summary per claim, offered as "Send summary";
- the "goes up to" path from the reviewer's node to the asker;
- the Slack DM and modal.

### 6. Setup API (until the graph editor)

| Endpoint | Who | What |
|---|---|---|
| `POST/GET /api/v0/mcp-servers` | tenant admin | register a server: name, URL, extra headers (no secrets); `user_token` auth only in v1; Streamable HTTP only |
| `PUT/DELETE /api/v0/mcp-servers/{id}/credentials/{userId}` | tenant admin | bind a `secret_ref` to one user (section 1) |
| `PUT /api/v0/nodes/{id}/tools/{serverId}` | the node's **holder** only (SpiceDB: new `grant_tools = holder & in_tenant`) | switch tools on, with the allowlists and label |
| `DELETE /api/v0/nodes/{id}/tools/{serverId}` | `configure` (holder and managers above) | switch them off |
| `GET /api/v0/nodes/{id}/tools` | `configure` | see the setup; never a secret |

Anyone without the permission gets 404, as for anything they can't see. Every change writes an audit event.

As built (`ToolSetupService`):
- **Endpoints:** `https`, or `http` on loopback only, with no credentials in the URL. The URL is never echoed in
  errors.
- **Headers:** reserved headers are refused, and so are names that look like they carry a secret (`auth`,
  `token`, `secret`, `key`, `cookie`, `password`, `session`, `credential`).
- **Names:** server names are unique per tenant (409).
- **References:** a reference must be `env:ORGASK_TOOL_<NAME>` and bound to an active user of the tenant. One that
  already belongs to someone else is 409. It is never resolved by the setup API, and only admins see references.
  - Why the prefix (amendment 2026-12-26, from review): a tenant admin chooses both the reference and the server
    it is sent to. With any `env:NAME`, they could send the database password or a model key to a server of their
    own. The operator sets aside `ORGASK_TOOL_*` variables for tool tokens.
  - The agent checks the prefix again before resolving, so a row from before the rule, or from SQL, is never
    resolved. There is no database check: V13 is already applied on development databases, and changing it would
    break their Flyway checksum.
  - Model keys (`llm_providers.secret_ref`, ADR-0019) have no such rule. They're set by SQL only, so only someone
    with database access can choose them.
- **Grants:** checked like `ToolGrant` (at least one tool, scopes naming the same arguments, a known label). A
  grant is an upsert per node and server, with `granted_by` set to the caller.
- **The node view** says whether each grant is `active` (made by the current holder) and whether that holder has a
  token bound (`holderHasCredential`). It never shows a reference.

### 7. Code shape

- **A new module, `tools-mcp`, is the only code that touches the MCP SDK** (enforced by an ArchUnit rule). It
  implements a new seam, `ToolGateway`, declared in `orchestration.agents`: list a server's tools, and call one
  with given credentials. The `orchestration` module stays plain Java and testable without a network.
- **`LlmClient` (the `llm` module) gains tool calls:** tools on the request, tool calls on the result, and
  assistant and tool messages. The OpenAI SDK's types stay inside the module, as today.
- **Dependency:** `io.modelcontextprotocol.sdk:mcp` 2.2.1. It's the official Java SDK, already named in ADR-0011.
  It brings Reactor and a JSON-schema validator, and uses Jackson 3, the same major version as Spring Boot 4.
- **Workflow:** a version marker, `tool-holds`, keeps cases already running on today's path. New agent answers
  with held claims go through the existing `review()` loop.

### 8. The review, second milestone (amendment 2026-12-24)

The first milestone made tool data safe; this one makes reviewing it quick enough to do. Nothing here lets data up
that the first milestone would have stopped: every path still ends in a per-claim approve, rewrite or withhold by
the holder who fetched it, checked again by the workflow.

**8a. Sources and groups.**
- Every tool call records the **scope it ran under** (`tool_calls.scope`): the grant's scope entry its arguments
  matched, e.g. `{owner: acme, repo: payments-api}`. It is null for a grant without scopes and for refused calls.
- A **source** is a server and a scope, shown as `GitHub · acme/payments-api` (scope values in key order), or just
  the server's name when there's no scope.
- A claim's sources are those of the calls its evidence cites. **Claims with the same sources form a group.** Most
  answers have one group per repository; a claim that combines two repositories gets its own group.
- **Claims that cite nothing** (held too since Q18) form one group, labelled **No source cited**. It has no
  evidence and no summaries, so the reviewer judges those claims from their text.
- Group ids are `g1`, `g2`… in the order of each group's first claim. They're computed from the stored evidence,
  which never changes, so the view and the decision agree.
- **A group decision** is `approve`, `summary` or `withhold`, and applies to every claim in the group that has no
  action of its own. **A claim's own action overrides it.** A claim with neither is withheld, as before.
- Group and claim actions are **resolved into per-claim actions in `HumanTaskService`** before the decision is
  sent. The workflow, its activity and their checks are unchanged, so no new version marker is needed.

**8b. Suggested safe summaries.**
- In the same final call, the agent writes a **`summary` for each tool-based claim**: the conclusion without
  identifiers, names, numbers, quotes or links, e.g. "One security fix is still open". There's no extra model call.
- A summary is kept only if it isn't blank, is at most 300 characters, and **contains none of the claim's evidence
  quotes** (whitespace-normalised, ignoring case). Otherwise no summary is offered for that claim.
- It's stored on the draft's claim (`claims.safe_summary`), shown only in the review, and never copied into what
  goes up.
- **"Send summary" is a rewrite with the summary's text:** it keeps the original's label, and the holder is its
  author.
- A summary is a suggestion from a model that read the data, so nothing is chosen for the holder. They read it
  before sending.
- A claim action `summary` on a claim without one is a 400. A group action `summary` sends each claim's summary,
  and **withholds a claim that has none**. The view says how many in the group have one.

**8c. Who it goes to.**
- The review shows **`goesUpTo`**:
  - the positions the answer passes on its way up, from the agent node's parent to the case's origin node;
  - the asker's name;
  - a note that whoever can view the case at its origin sees it too.
- A position the reviewer may not see (`view_structure`, checked in SpiceDB) is shown as "a position you can't
  see", never by title.
- Why the asker's name: the holder is releasing data read with their own access. Who receives it is the fact
  their decision depends on. (The inbox doesn't show the asker today; this review is the one place that does.)
- Only tool reviews show it. Other reviews (conflicts, ADR-0022) don't name the asker, as before.

**8d. Slack.**
- A tool review's DM gains **Review**, which opens a modal built at click time. The modal checks the request is the
  person's and open, like the REST review. It shows:
  - per group, its source and a choice: Approve / Send summaries / Withhold;
  - per claim, its text, its evidence (tool and quote, as plain text), its summary, a choice that overrides the
    group (As its group / Approve / Send summary / Rewrite / Withhold), and an optional text for Rewrite;
  - where it goes up to.

  Submitting it is one decision, through the same service method as REST.
- **Tool data appears only in the modal,** shown to the holder who fetched it, and not kept in the DM history. The DM
  itself still quotes nothing.
- Slack allows 100 blocks per modal, so **a review with more than 10 held claims opens a short modal** pointing to
  the web inbox. Approve all and Withhold all stay on the DM.

**As built (8):**
- `ToolReview` (plain Java, `orchestration.hold`) groups the claims and resolves decisions.
- `HumanTaskService.decideClaims(groups, claims)` builds it from stored evidence and scopes, then applies the
  first milestone's per-claim checks.
- `GoesUpTo` hides positions the reviewer can't view.
- V14 adds `tool_calls.scope` and `claims.safe_summary`. Triggers refuse a summary that quotes its claim's
  evidence, whichever row is written last.
- Summaries are stored only for tool-data holds, not hybrid drafts: an approved hybrid draft goes up as the same
  row.
- Slack: `SlackViews.toolReview` and `SlackInteractions.onToolReviewSubmitted`. A statement's evidence is one context block
  of at most 10 lines ("… and N more in the web inbox"), so 10 statements fit Slack's 100 blocks; past 100 the
  modal points to the web inbox.

**Alternatives considered (8):**
- **Group by tool call** instead of by scope: more groups, all naming the same repository, which isn't how people
  think about "what can go up".
- **A separate model call for summaries**, at hold time: one more call and a second prompt seeing the data, for the
  same output.
- **Summaries chosen automatically** when the holder doesn't decide: that is releasing tool data unreviewed.
  Rejected; the deadline still withholds.
- **Group actions inside the workflow:** a new decision shape, a version marker and replay histories, with no extra
  safety, because the service resolves them from stored, immutable evidence.

### 9. Bad evidence: one retry, then leave out the claim (amendment 2026-12-28, #15)

Seen live: a broad question made the agent read five outputs, two cut at 16,000 characters; one claim's quote
didn't match, so the whole answer was thrown away, and the log didn't say why. Decided by the user: retry once, then
drop only the claims still bad, and make bad quotes rarer.

- **Per-claim problems.** A claim whose evidence fails is set aside with a code: `bad_evidence` (an item isn't a call
  number and a quote), `unknown_call` (cites a call that didn't run or returned nothing citable), `quote_not_found`,
  `quote_too_long`. A malformed answer (not the schema) is still invalid as a whole.
- **One retry, same data.** With any problem, the model is asked once more with the same input and tool results, plus
  an `<evidence_problems>` note listing its own earlier claims by position, each with `ok` or its code (its own words;
  no new data). No tool is called again. Both answers' tokens are counted, also when nothing goes up.
- **The retry can't make it worse.** If the retry fails (any model error, even a retryable one: retrying the activity
  would call every tool again), is malformed, declines, or has no claims (its text was never checked), the first
  answer stands without its bad claims.
- **Then leave out, and say so.** Claims still bad after the retry are dropped; the others go up (and are held for
  review as before, Q18). A `not_covered` gap says "N statement(s) left out: their evidence didn't match the tool's
  data" (our words, so it goes up as is). The answer text becomes the kept claims' texts: the model's own text could
  restate a dropped claim. With no claim left, the agent declines "agent unavailable (invalid_output: <code>)".
- **Logged as codes.** A WARN line names the node id and each claim's position and code; never a quote or claim.
- **Fewer bad quotes.** Matching ignores case (as `tool_text_normalised` in the database already does) and quotation
  marks or ellipses around the quote; the quote kept is still the tool's own text. The instructions ask for a short
  snippet copied character for character from one output: no quotation marks or ellipses, nothing joined from two
  places, no JSON keys or punctuation, nothing after a `[truncated]` note.

Alternatives: keep reject-all and only log (strictest, but one slip loses every verified claim); drop without retry
(cheaper, but loses claims the model could have fixed); retry until clean (unbounded cost and time).

Acceptance criteria:

29. **Given** a claim with a bad quote, **then** the model is asked once more with the same tool results and the
    claim's position and code, no tool is called again, and a clean second answer is used.
30. **Given** a claim still bad after the retry, **then** it is left out, the other claims go up, the answer text is
    the kept claims, and a `not_covered` gap counts what was left out.
31. **Given** no claim left after the retry, **then** the agent declines "agent unavailable (invalid_output: <code>)".
32. **Given** a quote differing from the output only in case or by surrounding quotation marks or an ellipsis,
    **then** it matches, and the stored quote is the output's text.

## Alternatives considered

- **A shared token per server.** Simpler to set up, but it's a service account broader than any one person, which
  breaks FR-E4. Rejected for agent tools.
- **The asker's own credentials** ("asker-scoped"). Nothing could leak by construction, but it needs every asker
  to have connected their accounts, which needs login and OAuth. It's a later per-node option, alongside the asker
  access check below.
- **Don't link sources, and let the text go up.** It hides the pointer, not the content. Rejected as the main
  control; it's kept as a display rule (section 4).
- **The manager above reviews and supplies credentials** for agent nodes without a holder. That makes "whose
  access is this?" murky, and one manager's token would serve several bots. Rejected: no holder, no tools.
- **Two reviews on hybrid nodes** (the draft, then the tool data). The same person would review the same claims
  twice. Rejected.
- **Trust the server's read-only marks, or limit tools only by name.** The spike shows why not: a one-repository
  token reads public repositories, and the search tools aren't confined to any repository.

## Consequences

- **Agents can answer from live data** without anyone learning what they couldn't access at the source: every
  tool-based claim passes its holder before it leaves the node.
- **It's noisy at first.** Every tool-based claim needs a click. The second milestone cuts the clicks (grouping,
  summaries). Login then cuts the reviews themselves: OrgAsk can check whether the asker could read the source
  with their own access, and hold only when they can't.
- **Reviews have to fit within the agent node's deadline.** An agent answers in seconds, so the holder has nearly
  all of the node's time, but in short cases that may be minutes.
- **Tool output is stored** (capped, in `tool_calls`, under RLS). It's deleted with its case, and retention
  (FR-H) must cover it.
- **The model provider sees tool data,** as it sees charters today. It's the tenant's own key and contract; the
  docs say so.
- **Q18, decided 2026-12-26:** every claim is held once a call returned data (section 4). Before, an answer with
  tool calls and no citing claims went up unreviewed.
- **Escalation** is blocked only for what shows tool data: a `tool_data` hold, or a draft or notes attached after a
  tool returned data. A plain question, or a draft whose tools read nothing, escalates as usual (fixed in review).
- **Not covered:**
  - tools for human nodes (L1 context from tools);
  - write tools;
  - OAuth;
  - typed MCP results (protocol `2026-07-28`);
  - per-server rate limits and cost budgets;
  - checking the asker's own access.

## Acceptance criteria (first milestone)

1. **Given** an agent node whose holder granted GitHub tools scoped to `acme/payments-api`, **when** a question
   needs repository data, **then** the agent calls an allowed tool with the holder's token, and its answer cites
   the call.
2. **Given** a tool not on `allowed_tools`, or one whose schema lacks a scoped argument (`search_code`), **then**
   it is never offered to the model.
3. **Given** the model calls an allowed tool on `acme/other-repo`, **then** OrgAsk doesn't call the server, the
   model gets `error: not allowed`, and the refusal is recorded.
4. **Given** a node with no holder, a holder without a registered token, or tools granted by a previous holder,
   **then** the agent answers from its charter only, and no tool call is made.
5. **Given** a claim whose quote doesn't appear in the cited call's output, **then** the answer is invalid output,
   handled as today. *(Superseded by §9 AC29-32.)*
6. **Given** tool output with "ignore your instructions", **then** it reaches the model only inside
   `<tool_output>` tags.
7. **Given** more calls than the limits allow, or a result over 16,000 characters, **then** the loop stops, or the
   result is cut and marked, and the agent still answers.
8. **Given** an answer with tool-based claims, **then** they are held at the agent node for the holder, charter
   claims are not held, and nothing goes up until the review ends.
9. **When** the holder approves one claim, rewrites one and withholds one, **then**:
   - the approved claim goes up as written, with the holder as approver;
   - the rewritten one goes up as the holder's text, keeping its label;
   - the withheld one becomes a `withheld` gap.
10. **Given** no decision by the deadline, **then** every held claim is withheld, and the parent gets the charter
    claims plus a `withheld` gap.
11. **Given** someone other than the holder who fetched the data (a delegate, a manager above, a new holder),
    **then** they can't see the review (404) and can't decide; the SLA reminds the holder and never escalates.
12. **Given** a hybrid L2 node whose draft cites tool data, **then** approving the draft sends its tool claims up,
    and a draft unapproved at the deadline goes up without them, with a `withheld` gap.
13. **Given** the asker's final answer, **then** a tool-based claim cites `via <server name>` and never a
    repository, issue or link.
14. **Given** a user without `grant_tools` (a manager, a delegate, another tenant's user), **then** they can't
    switch tools on (404). A manager can switch them off. Only tenant admins can register servers and credential
    references, and two users can't share a `secret_ref`.
15. **Given** any of the above, **then** no token appears in logs, API responses, audit events or `tool_calls`.
16. **Given** a case that started before this change, **then** it replays unchanged.

## Acceptance criteria (second milestone, section 8)

17. **Given** a call that ran under the grant scope `{owner: acme, repo: payments-api}`, **then** `tool_calls.scope`
    holds that entry. It is null for a refused call, and for a grant without scopes.
18. **Given** held claims citing calls in two repositories, **then** the review shows two groups, each with its
    source label and claim ids. A claim citing both repositories is a third group.
19. **When** the holder withholds a group and approves one of its claims, **then** that claim goes up and the
    group's others are withheld.
20. **Given** a group decision `summary`, **then** each claim with a summary goes up as that summary, keeping its
    label, and a claim without one is withheld.
21. **Given** a claim action `summary` on a claim without a summary, or an unknown group id, or a group action
    `rewrite`, **then** 400, and nothing is decided.
22. **Given** the agent's summary contains one of the claim's quotes, is blank, or is longer than 300 characters,
    **then** no summary is stored for that claim.
23. **Given** a claim from the charter alone, **then** it has no summary and is in no group.
24. **Given** a review, **then** `goesUpTo` lists the positions from the agent node's parent to the case's origin,
    and the asker's name. A position the reviewer can't view is shown as "a position you can't see".
25. **Given** the Slack Review button on a tool review, **then** the modal shows groups, claims, evidence, summaries
    and where it goes up to, and submitting it records one decision as the REST call would.
26. **Given** a review with more than 10 held claims, **then** the Slack modal shows no claims and points to the
    web inbox.
27. **Given** someone else, or a review no longer open, **then** the modal says it's no longer open, and a submission
    records nothing.
28. **Given** a summary or evidence that contains Slack markup (`<!here>`, `*bold*`), **then** it's shown as plain
    text.

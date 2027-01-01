# ADR-0020: Slack channel over Socket Mode

- **Status:** Accepted (2026-12-12, after a manual run in a real Slack workspace)
- **Date:** 2026-12-11

## Context

ADR-0003 makes chat the primary interface, with Slack first. Today people ask and answer through the dev REST API
(`/api/v0`, identity from headers), and notifications only go to the log (`LoggingHumanTaskNotifier`). Nothing
tells the person who asked when their case closes.

The requirements this covers: FR-B1 (ask via Slack), FR-C1 (human tasks arrive as DMs with one-click actions),
the new FR-B13 (the asker gets the answer in Slack), part of FR-H5 (setup from a shipped manifest), NFR-5 (chat
acknowledgement < 2 s), and NFR-17 (chat credentials in the secret store).

Constraints from earlier decisions:
- **Self-hosted (ADR-0004).** Each company runs OrgAsk and registers its own Slack app. We host nothing. OrgAsk
  must work with no inbound internet access and only outbound access to configured endpoints.
- **Seams (architecture rules).** Notifying a person is already its own activity behind `HumanTaskNotifier`,
  outside any database transaction. A Slack implementation goes behind that seam, not a parallel path.
- **Untrusted text.** Questions, answers and model output are user- or model-written. Slack's `mrkdwn` turns
  `<!channel>`, `<@U123>` and `<https://x|y>` into mentions and links.

## Decision

### Connection and library

- **Socket Mode.** OrgAsk opens an outbound WebSocket to Slack, so no public URL is needed. This works on a laptop and
  behind a firewall, which fits ADR-0004. HTTP mode (the Events API) can be added later behind the same handlers.
- **Slack Bolt for Java 1.59.0**, artifact `com.slack.api:bolt-jakarta-socket-mode` (Spring Boot 4 is on Jakarta
  EE), with the WebSocket client `org.glassfish.tyrus.bundles:tyrus-standalone-client` 2.2.x, which Slack declares as
  `provided`. Bolt brings `slack-api-client` (OkHttp 4.12, which we already have through `openai-java`), Gson and
  commons-text.
- **A new module, `channel-slack`.** `architecture.md` already plans it. It is the only module that uses
  `com.slack.api` (ArchUnit). It depends on `orchestration` (services and notify seams), `graph` and `persistence`,
  and nothing depends on it except `app`. Spring stays in `app`.
- Slack calls go through our own small port, `SlackApi` (post, update, open a DM, open a modal, look up a user). Bolt's
  client implements it in production, and a fake implements it in tests. CI never talks to Slack.

### One installation = one tenant, behind a function

Settings: `orgask.slack.enabled` (default `false`), `workspace-id` (Slack team id `T…`), `tenant-id`,
`bot-token-ref` and `app-token-ref` (`env:NAME`, resolved like LLM keys and never stored or logged).

Every inbound payload is checked against `workspace-id`. Anything from another workspace is ignored, including
external users in Slack Connect channels. Finding the tenant from a workspace goes through a
`WorkspaceTenants` function. Its first implementation reads the config. A lookup table replaces it when one
company runs several workspaces (Slack Enterprise Grid) or one installation serves several companies (see open
question Q15).

*Amendment 2026-12-29 (#43, Proposed): both ids are found, and nobody has to look them up.*
- **Workspace:** at startup, OrgAsk asks Slack which workspace the bot token belongs to (`auth.test`). `workspace-id` is
  optional. If it's set and names another workspace, startup stops, because one of the two is a mistake.
- **Company:** without `tenant-id`, it's the only company in the database. It's read at every request, so Slack works as soon
  as the org file is applied, without a restart. Until then OrgAsk runs, the log says what to do, and `/orgask` answers that
  it doesn't know the company yet.
- **Several companies:** startup stops and asks for `ORGASK_SLACK_TENANT_ID`, listing the companies with their ids in the log.
  If a second company appears while OrgAsk runs, Slack requests fail until the id is set. It's never guessed: the wrong
  company would mean the wrong people reading answers.
- **An id in the settings has to exist.** One left over from a deleted database stops startup, instead of telling everyone
  that they aren't set up.
- **Only that company's questions are sent to the workspace.** Questions of any other company in the database go to the log and
  the web inbox. Before, they were sent as DMs to people who work for both.
- **Startup now needs Slack to answer one more call.** It already needed Slack before, to open the Socket Mode connection.

Slack app permissions, from the manifest we ship (`slack/manifest.yaml`): `chat:write`, `commands`, `im:write`,
`users:read`, `users:read.email`. The App Home messages tab is on and read-only: the bot's DMs show there, and people
can't type replies that would go nowhere.

### Identity: link by email on first contact

- **Slack user → OrgAsk user.** Look up `chat_identities (slack, workspace, Slack user id)`. If there's no link, ask
  Slack for the user's profile. Link them only if the profile is a full member: not a bot, not deleted, not a guest
  (`is_restricted` / `is_ultra_restricted`), with an email. The email must match exactly one **active** OrgAsk user in
  the tenant, case-insensitively. Otherwise the reply is "you are not set up in OrgAsk", and nothing is stored.
- Every request checks that the linked user is still active. A deactivated user's link stops working without being
  deleted.
- *Amendment (#86, accepted 2027-01-01): a link moves on when its owner has left OrgAsk.* Somebody can get a new address in the org
  file as if they were a new person. Their Slack account was still linked to the old entry, so the new one got no messages, and nobody
  was told. Now a link whose owner is **deactivated** no longer counts: if the account passes the check above for an active user, it is
  linked to that one, and the audit log says so (`chat_identity.moved`). The trust is the same as at the first link: Slack vouches for
  the address. A link whose owner is **active** never moves by itself. Then two people claim one account, and somebody has to look at it:
  `./deploy/check.sh` names both.
- **OrgAsk user → Slack user,** for notifications. Use the stored link, or `users.lookupByEmail` and then link.
- **Trust assumption:** Slack workspace admins can change members' emails, so they are trusted. That's already
  true, because they install the app.

### Asking: `/orgask <question>`

1. Empty text gets a short help reply. A question longer than **3000 characters** is refused: that's Slack's input
   limit, and the API allows 4000.
2. The asker's nodes are the ones they currently hold (`node_assignments.kind = 'holder'`).
   - **One node:** ask there. *Since [ADR-0022](0022-aggregation-holds.md) §6, a modal opens first, naming the
     node, so the asker can choose "Answer within".*
   - **Several:** open a modal with a node picker and the question pre-filled. The modal has to open within 3 s of
     the command, because that's when its `trigger_id` expires. On submit, the server checks again that the chosen
     node is one the person holds.
   - **None:** explain, and create no case.
3. OrgAsk first posts the question to the asker's **DM with the bot** ("You asked at *VP Engineering*: …"). That
   message's `ts` (Slack's message id) starts the case thread. Then `CaseService.ask` runs with
   `channel_ref = {provider: slack, team, channel, ts}`. The ref is stored when the case is created, so even an
   all-agent case that closes in a second knows where to reply. If `ask` fails, the DM is edited to say why.
4. In the channel where the command was typed, the only reply is ephemeral, visible only to the asker: "Asked at
   *CEO*. I'll DM you the answer."

### Answering: DMs with buttons

- `SlackHumanTaskNotifier` implements `HumanTaskNotifier`. It DMs the recipient the node, the question, the due time
  and two buttons, **Answer** and **Decline**, whose value is the request id. Reminders say they are reminders.
- After posting, it stores `hitl_requests.channel = 'slack'` and `channel_ref = {channel, ts}`. A retried notice for a
  request that already has a `channel_ref` doesn't post again. A post that succeeds but whose store fails can still
  produce a duplicate. That's the "at least once" the seam already documents.
- A recipient with no Slack account found falls back to the log, as today, and the web inbox still works.
- **Answer** opens a modal with a multi-line input of at most 3000 characters. **Decline** opens one with a reason.
- *Held answers* ([ADR-0022](0022-aggregation-holds.md) §8) arrive as a review DM with **Review** and **Approve**
  buttons, and are handled the same way: a modal for the text, then the DM is edited to say what happened.
- *Hybrid nodes' drafts* ([ADR-0023](0023-hybrid-nodes-draft-and-approve.md) §5) arrive with the draft quoted and
  **Approve** (confirmed first), **Edit** (the answer modal prefilled with the draft) and **Decline**. L1 notes are
  shown on the question, marked as not going up.
  Submitting calls `HumanTaskService.answer(tenant, user, requestId, text, declined)`, which already checks that the
  caller is the recipient and that the request is still pending. The DM is then edited: the buttons are replaced by
  "Answered" or "Declined". A request that is no longer open shows "This question is no longer open", and nothing
  is recorded.

- *Amendment 2026-12-28 (#17, Proposed):* a request that closes **without** its recipient is edited too, after the
  change commits (`HumanTaskNotifier.closed`, best effort): past its deadline ("Closed: the deadline passed"),
  answered or decided by someone else, or its part of the case stopped. Escalation doesn't close it: the original
  recipient can still answer until someone does. A reminder edits the earlier DM to point to the new one, so only
  one has buttons. A request that reached someone by escalation starts with "*Escalated to you:* <name> didn't reply
  by <time>": the manager above sees who it lapsed with; nobody else does.

### The answer goes back to the asker

- A new seam, `CaseResultNotifier` (`orchestration.notify`), and a new activity, `notifyAsker(tenantId, caseId)`.
  `CaseWorkflowImpl` calls it after `closeCase` and after `failCase`, behind `Workflow.getVersion("notify-asker", …)`,
  so cases already running replay unchanged.
- It reads the case's status, final answer and `channel_ref`. For a Slack case, it replies in the question's DM
  thread. Cases asked through REST post nothing.
- Long answers are split into sections of at most 3000 characters, with at most 45 blocks. Beyond that the text is
  cut, with a note of how much was left out.
- Notifications must not break cases. If `notifyHuman` or `notifyAsker` still fails after its retries, the workflow
  logs it and goes on: the human wait continues, and the case stays answered. Only transient Slack errors (timeouts,
  5xx, rate limits) are retried. Permanent ones (invalid token, user or channel not found) fall back to the log at
  once rather than retrying for ten minutes. Catching the failure in `TaskWorkflowImpl` changes no recorded steps
  when nothing fails, so it needs no version check. Only histories where a notice already failed would differ, and
  those workflows have ended.

### Invariants

| Invariant | Enforced by |
|---|---|
| Case content (questions, answers) is posted only in DMs to the asker or the request's recipient, never in a channel. | `SlackApi` callers post only to DM channels from `conversations.open`; handler tests |
| All user- and model-written text is escaped for `mrkdwn` (`&`, `<`, `>`). | `SlackText.escape`, used by every message builder; tests with `<!channel>`, `<@U…>` and links |
| Only payloads from the configured workspace are acted on. | The check in the Bolt middleware; test |
| Only linked, active, full members act. Answers are accepted only from the request's recipient. | `SlackIdentities`; `HumanTaskService.answer` (already enforced); tests |
| Slack tokens are never stored, logged or returned. | `env:` references; a token type whose `toString` is masked |
| Nothing calls Slack inside a database transaction. | Activities read, call Slack, then write; same as ADR-0019 |

### Alternatives considered

- **HTTP Events API now:** needs a public HTTPS URL and request-signature checks. That's harder to self-host and
  to test locally. Rejected for now, not forever.
- **Posting answers in the channel where `/orgask` was typed:** convenient, but it would show confidential claims to
  everyone in the channel. Rejected. Answers go only to the asker's DM.
- **A new `ChannelAdapter` interface, as ADR-0003 named it:** the existing `HumanTaskNotifier` plus the new
  `CaseResultNotifier` are that adapter's outbound half, and the Slack handlers are its inbound half. A separate
  interface would duplicate the existing seams.
- **Linking accounts manually, or by self-linking:** more setup for every person, or it needs a web page we don't
  have. Email linking matches how the admin already loads users.

## Acceptance criteria

Setup and trust
1. **Given** `orgask.slack.enabled` is not set, **then** the app starts without any Slack settings and behaves as
   today: notices go to the log, and no case posts anything.
2. **Given** Slack is enabled and a token's environment variable is missing, **then** startup fails with a message
   naming the variable, never a token value. *(#43)* A token that Slack refuses stops startup too, and so does a
   `workspace-id` that isn't the token's.
   - **Given** no `workspace-id` and no `tenant-id`, **then** Slack works with the token's workspace and the only company.
     **Given** no company yet, **then** `/orgask` says so, and works once the org is loaded, without a restart. **Given**
     several companies, **then** startup stops and asks for the id. **Given** a question from a company other than the
     workspace's, **then** nothing is sent to Slack.
3. **Given** a payload whose team id is not the installation's workspace, **then** it is ignored: no lookup, no case, no
   reply.
4. **Given** a Slack user's first request, a full member whose email matches one active OrgAsk user, **then** a
   `chat_identities` row links them, and their next request uses the link without asking Slack again.
5. **Given** a guest, a bot, a deleted user, an email that matches no one, or a linked OrgAsk user who has been
   deactivated, **then** they get "you are not set up in OrgAsk". Nothing is stored and no case is created.
   - *(#86)* **Given** a Slack account that is linked to a deactivated user, and its address is now an active user's, **then** the link
     moves to that one, when they ask as well as when they are asked. **Given** the linked user is active, or belongs to another
     company, **then** it doesn't move.

Asking
6. **Given** a linked user who holds one node, **when** they run `/orgask <question>`, **then** a DM "You asked at
   <node>: <question>" is posted, and a case is created at that node with
   `channel_ref = {provider: slack, team, channel, ts}` of that DM.
7. **Given** a user who holds several nodes, **then** a modal offers those nodes, with the question pre-filled.
   Submitting asks at the chosen node. A submitted node id the user doesn't hold is refused.
8. **Given** a user who holds no node, an empty question, or one over 3000 characters, **then** they get an
   explanation visible only to them, and no case is created.
9. **Given** `/orgask` run in a shared channel, **then** the only thing posted in that channel is the ephemeral
   acknowledgement. The question and the answer go to the asker's DM.

Answering
10. **Given** a human task for a linked user, **then** they get a DM with the node, the question, the due time, and
    **Answer** / **Decline** buttons. The request stores `channel = 'slack'` and `channel_ref = {channel, ts}`. A
    retried notice for that request doesn't post a second DM.
11. **Given** a recipient who can't be found in Slack, **then** the notice goes to the log, and the request can still
    be answered through the web inbox API.
12. **When** the recipient presses **Answer** and submits, **then** the answer reaches the task, as through the API,
    and the DM is edited to show "Answered" without buttons. **Decline** works the same way, with a reason.
13. **Given** a request that is no longer open, **when** someone presses a button, **then** they see "This
    question is no longer open", and nothing is recorded.

The answer
14. **When** a case asked from Slack closes (answered, partial, declined or failed), **then** the asker gets the
    outcome and the final answer as a reply in the question's DM thread. A case asked through REST posts nothing.
    Answers over 3000 characters are split into sections, and the whole message stays within Slack's limits.
15. **Given** Slack fails on every retry of `notifyHuman` or `notifyAsker`, **then** the case isn't affected: the
    human wait continues, or the case stays answered.
16. **Given** a question, answer or model output containing `<!channel>`, `<@U123>` or `<https://x|y>`, **then**
    it is shown literally in Slack and doesn't mention or link anyone.

## Consequences

- A manager can ask and answer without the REST API. The REST API stays for tests and scripts.
- **Dependencies:** Bolt, the Slack API client and model, Tyrus, Gson and commons-text. All are confined to
  `channel-slack` by ArchUnit.
- Slack's limits shape the product: 3000-character inputs and sections, 3 s to open a modal or acknowledge, and
  roughly one message per second per channel.
- Testing with real Slack is manual: the try-it guide uses your own workspace. Automated tests use the fake `SlackApi`.
- **Follow-ups:** thread follow-up questions (FR-B10), provenance drill-down from chat (FR-B5), the workspace →
  tenant table (Q15), HTTP mode, Teams (ADR-0003), and a guided setup UI (FR-H5).

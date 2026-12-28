---
name: try-it-review
description: Run a try-it guide (docs/try-it/*.md) end to end as a critical reviewer - real servers, real model, real Slack in the user's Chrome profiles - and check every step four ways (what people see, the database, Temporal workflow history, application logs). Reports deviations, bugs and doc errors with evidence. Use when a new or changed try-it guide comes out, or when the user asks to run, walk through or verify a guide.
argument-hint: "<docs/try-it/guide.md> [parts, e.g. 1-3]"
---

# Try-it review

Guide: $ARGUMENTS (if none is given, ask which guide; the newest under `docs/try-it/` is the default suggestion).

**You are the reviewer, not the developer.** The guide and its ADRs are the claim; the running system is the
evidence. Your job is to find where they disagree and what a buyer, an attacker or a confused user would notice.
Don't explain away a surprise as "the model varies" until you've checked what actually happened. Don't fix product
code during the run: record findings, and let the user decide (they go through `/feature` later). Fixing the guide
itself (wrong steps, wording that doesn't match the UI) is allowed, as separate local commits, each one reported.

## 0. Read before running (no side effects)

1. Read the guide fully, plus every ADR and rule it links. Turn each "Expect", "Prediction" and "What happened"
   line into a numbered **check**: what should be seen, where (Slack, REST, DB, Temporal, log), and the exact text
   or value. Also add checks the guide doesn't state but the ADRs imply (labels, authz denials, audit rows, nothing
   sensitive in logs or DMs).
2. Read the code behind each user-visible string you'll check (`SlackMessages`, `SlackViews`, controllers): know
   the real wording, so a deviation is a finding, not a guess.
3. List what the run will touch outside the machine and get one confirmation for all of it, naming each:
   - **destructive local steps**: dropping/recreating the `orgask` database (always `pg_dump` to
     `~/orgask-backup-<date>.sql` first), deleting Temporal state, stopping processes. Stop only processes you
     started; ask the user to stop theirs.
   - **paid or external calls**: model calls (real provider, real cost), tool servers (e.g. GitHub with the
     holder's token: which repository, which tools), Slack invitations.
   - Pause again before any part that uses a third-party token (e.g. GitHub), even if the run was approved.

## 1. Environment

- **Secrets:** they live in the repo's `.env` (git-ignored). Load with `set -a; source .env; set +a` in the same
  command that needs them. Never `cat`, `grep` or print `.env`; check presence only (`[ -n "${(P)v}" ]` in zsh)
  and print `set`/`MISSING`. Never ask for a token in chat. Non-secret ids (e.g. the Slack team id from
  `auth.test`) may be printed.
- **Servers:** Postgres (brew service, :5432), SpiceDB (:50051, memory: restart it with any DB reset), Temporal
  (`temporal server start-dev --db-filename ~/.temporal/orgask.db`). Start missing ones in the background and say
  that they belong to this session.
- **Schema:** a fresh DB is migrated by the app's own Flyway: start the app once (Slack off is fine), wait for
  `Started OrgAskApplication`, stop it. Never apply migrations by hand (Flyway history would be wrong).
- **Seed:** extract the guide's SQL blocks programmatically (don't retype them) and run them as `orgask_app`
  (not the superuser: RLS must apply, as it will for the reader). Substitute only the documented placeholders.
  After each block, check the outbox drained: `select count(*) filter (where processed_at is null),
  count(*) filter (where last_error is not null) from authz_outbox` must be `0|0`.
- **App:** `./gradlew :app:bootRun` with `.env` loaded, output to a log in the scratchpad. Ready when the log has
  `Started OrgAskApplication` and, with Slack on, `SocketModeClient … New session is open`.
- **Browsers:** each person is a separate Chrome profile with the Claude extension. Map profile → person once
  (`list_connected_browsers`, then a neutral page such as the Slack client, not mail) and record the device ids.
  Never type passwords or verification codes; leave sign-ins to the user. Reaching a person's DM: the app DM is
  under **Apps** in the sidebar; or open `https://app.slack.com/client/<enterprise-or-team>/<D…>` using
  `hitl_requests.channel_ref ->> 'channel'`.

## 2. For every step: act, then check four ways

Do the step the way the guide's reader would (Slack where the guide says Slack, REST where it says REST). Then,
before moving on:

1. **What people see.** Screenshot or `get_page_text` the DM, modal or thread. Compare with the expected text
   word for word: titles, buttons offered, deadlines (in the viewer's time zone), what is *not* shown (no quoted
   claims in review DMs, no repository or links in tool citations, no hidden node titles). Check stale messages
   from earlier runs aren't mistaken for new ones.
2. **Database.** Query the rows the step should have created or changed: `cases.status`, `tasks.state` and
   `deadline`, `responses` (version, status, kind, produced_by, approved_by, gaps), `claims` labels,
   `holds` (triggered, state, decision, decided_by), `hitl_requests` (kind, status, channel), `tool_calls`
   (tool, owner/repo, outcome, sizes, truncated, fetched_as_user_id), `audit_events` (counts only, never bodies),
   `chat_identities`. As superuser for reading; never write as superuser.
3. **Temporal.** `temporal workflow list` and `temporal workflow show -w task-<id>` / `case-<id>` (ids from
   `WorkflowIds`): the activities, timers, child workflows and signals the ADR says should happen, in order, and
   none it says shouldn't (e.g. no escalation activity for a tool hold).
4. **Logs.** Grep the app log since the step: `WARN|ERROR|Exception`, notifier fallbacks ("New question for user"
   means no Slack delivery), reminders. Check that no question, answer, claim, tool output or secret appears at
   INFO (ids only, `.claude/rules/security.md`).

Record each check as **PASS**, **DEVIATION** (the system did something else; say what, with evidence), **BUG**
(a deviation that's wrong whatever the guide says), **DOC** (the guide is wrong or unclear; the system is fine) or
**NOT RUN** (and why). A model-dependent difference is a DEVIATION until you've shown from the data why it happened
(e.g. the router's `routing_decision ->> 'reason'`).

## 3. The critical lenses (apply at every step)

- **Access:** could anyone see something they shouldn't? Try the denials the guide names (other users get 404),
  and look for leaks: DM text, modal text, citations, gaps, logs, audit details.
- **Who is asked:** for every request (answer, review, escalation), check the recipient isn't the asker and is the
  person the ADR names. A PASS on "the manager got it" is wrong if the manager asked the question (#22).
- **Trust in the answer:** is what reached the asker exactly what the reviewer decided? Compare the final answer
  with the decisions, claim by claim.
- **Failure behaviour:** when something fails (invalid model output, refused tool call, timeout), is it visible,
  explained, and safe? Is the reason recorded somewhere an operator can find without reading content?
- **Robustness of the guide:** would a reader following it literally get the stated result? Wording that pulls in
  unintended nodes, steps that depend on luck, missing waits.
- **UX:** wording a non-developer would misread, buttons that do surprising things, messages that look the same
  but mean different things.

## 4. Report

After each part: a short table (step → what happened → verdict) with the evidence for anything not PASS, then ask
before the next part if it's long, costs money, or uses a token. At the end:

- **Findings**, most serious first: BUG and DEVIATION with evidence (query output, screenshot, log line,
  Temporal events), and what you'd want decided. Don't propose code changes as done; offer `/feature`.
- **DOC fixes** made to the guide (commit ids), and any you didn't make.
- **NOT RUN** checks and why. A skipped step is not verified.
- **State left behind:** processes you started (and how to stop them), open browser tabs, the DB backup path,
  data the run created (servers registered, grants), and the clean-up the guide asks for (e.g. remove a tool
  grant, revoke a token).

## Pitfalls seen before

- A question that mentions something in another node's charter pulls that node in (e.g. "design partners" → Go-to-
  market); a node outside Slack then blocks the case until someone answers over REST.
- A hybrid "partial draft" needs both halves of the question to belong to that node, or the parent routes the
  second half elsewhere and the draft comes out complete.
- Broad tool questions make the agent read a lot; truncated outputs make exact-quote evidence fail, and one bad
  quote rejects the whole answer (`invalid_output`) with no logged reason.
- Slack's shortest "Answer within" is 1 hour, and the reminder time is min(4 h, timeout): timing parts need REST
  asks with `timeout` and `humanSla`; their final answer isn't posted to Slack.
- Once an agent has tools, any question that makes it read data adds a `tool_data` hold before the parent's own
  hold: approve it first or the parent's step never starts.
- zsh: `${!var}` doesn't work; use `${(P)var}`. macOS has no `timeout`; poll in a loop with a bounded count.

# Try it: hybrid nodes (the agent drafts, the holder approves)

Hands-on check of [ADR-0023](../adr/0023-hybrid-nodes-draft-and-approve.md). By the end, Frontend lead's agent
drafts the answer to Maya's question, and Carol approves it, edits it or declines it before anything reaches Maya.
You'll also see:
- the L1 variant, where the draft is only notes for Carol;
- what Carol sees when the agent can't draft;
- how the draft escalates to Priya;
- what goes up when nobody acts.

Time: about 25 minutes, plus about 8 minutes of waiting in experiment 4. Cost: one model call per draft, well under
one cent.

## 0. Before you start

You need the org, charters and model from [Try it: LLM routing and agent answers](llm-routing-and-agents.md),
steps 0–2:

```
CEO (Maya)
├── VP Sales (Sam)
└── VP Engineering (Priya)
    ├── Frontend lead (Carol)         ← becomes hybrid: its agent drafts, Carol approves
    └── Backend on-call bot (agent)
```

Then start the app on this branch:

```bash
git checkout feature/hybrid-binding
# same environment as the LLM guide, with MODEL_API_KEY set
./gradlew :app:bootRun
```

Flyway applies **V11**: a request's draft must belong to the request's own task. Your data stays.

```bash
T=01900000-0000-7000-8000-000000000001
MAYA=01900000-0000-7000-8000-0000000000a1; PRIYA=01900000-0000-7000-8000-0000000000a3
CAROL=01900000-0000-7000-8000-0000000000a4; FRONTEND=01900000-0000-7000-8000-0000000000c4
H=(-H "X-OrgAsk-Tenant: $T" -H "Content-Type: application/json")
```

## 1. Make Frontend lead hybrid, at L2

Frontend lead needs an agent with something to draft from, so give it a more detailed charter and a hybrid binding.
At L2 the agent drafts and Carol approves or edits:

```sql
-- psql "postgresql://orgask_app:orgask_app@localhost:5432/orgask"
begin;
select set_config('app.tenant_id', '01900000-0000-7000-8000-000000000001', true);
insert into charter_versions (id, tenant_id, node_id, version, spec, summary) values
  ('01900000-0000-7000-8000-0000000000f6', '01900000-0000-7000-8000-000000000001', '01900000-0000-7000-8000-0000000000c4', 2, '{}',
   'Owns the web app and design system; ships the checkout UI. Status 14 Dec: the checkout UI is ready for Friday''s launch. It is code-complete, passed QA on 11 Dec and passed the accessibility review on 14 Dec.');
insert into node_bindings (node_id, tenant_id, kind, autonomy_level, llm_provider_id) values
  ('01900000-0000-7000-8000-0000000000c4', '01900000-0000-7000-8000-000000000001', 'hybrid', 2, '01900000-0000-7000-8000-0000000000e1');
commit;
```

## 2. Maya asks, the agent drafts

Maya asks at Frontend lead directly. Any manager above a node may ask it.

```bash
curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" localhost:8080/api/v0/cases \
     -d '{"originNodeId":"'$FRONTEND'","question":"Is the checkout UI ready for Friday'\''s launch?"}'
curl -s "${H[@]}" -H "X-OrgAsk-User: $CAROL" localhost:8080/api/v0/inbox | jq
```

**Expect** one entry with `"kind": "approve_draft"`, `hasNotes: false` and `agentCouldNotDraft: null`. Now read
the draft:

```bash
curl -s "${H[@]}" -H "X-OrgAsk-User: $CAROL" localhost:8080/api/v0/inbox/<requestId>/draft | jq
```

**Expect** the agent's answer from the charter (ready: code-complete, passed QA and the accessibility review). There's also a `confidence` and the claims with their labels. The model writes the text, so the wording
varies.

If you see `"kind": "answer"` and `agentCouldNotDraft` instead, the agent decided its charter covers none of the
question, and Carol got a plain question (that's experiment 2). If the draft has `gaps`, the charter covers only
part of it: the draft answers that part ([partial answers](partial-answers.md)). An agent answers only what its
charter states, so a charter that lists the facts but never says "ready" isn't enough for "is it ready?". Check
that step 1's charter is the latest version:
`select version, summary from charter_versions where node_id = '…c4' order by version desc limit 1;`.

What happened underneath:
- **Routing** at Frontend lead chose "ask the holder". Because the node is hybrid at L2, the route activity recorded
  `DRAFT_FOR_HUMAN` instead of creating Carol's request.
- **`draftWithAgent`** called the model with no transaction open, stored the draft (`status = 'draft'`,
  `produced_by = 'hybrid'`, `autonomy_level = 2`), then created Carol's `approve_draft` request.
- **The case is still open** for Maya. Nothing went up.
- **The app log** says `New question for user …`. Carol isn't in Slack, so her notice goes to the log.

## 3. Carol decides

Pick one. To try another, run step 2 again.

```bash
# send the draft up as it is
curl -s "${H[@]}" -H "X-OrgAsk-User: $CAROL" -X POST localhost:8080/api/v0/inbox/<requestId>/approve
# or edit it: your text goes up instead
curl -s "${H[@]}" -H "X-OrgAsk-User: $CAROL" localhost:8080/api/v0/inbox/<requestId>/answer \
     -d '{"answer":"Code-complete and through QA; ready for Friday, with one minor accessibility fix going in on Thursday."}'
# or decline
curl -s "${H[@]}" -H "X-OrgAsk-User: $CAROL" localhost:8080/api/v0/inbox/<requestId>/answer \
     -d '{"answer":"Ask the release manager.","decline":true}'
```

All three return `202`. Then, as Maya, run `GET /api/v0/cases/<caseId>`. Its status is `answered`, or `declined`
after a decline. The final answer is the draft, or Carol's text.

Try the same call again: `409`. As Sam it's `404`.

## 4. Look underneath

```sql
-- the draft and what went up. Approve: one row, the draft itself, now submitted with Carol as approver.
-- Edit: the draft stays as a draft (the feedback record), and version 2 is Carol's.
select r.version, r.status, r.produced_by, r.autonomy_level, u.display_name as approved_by, left(r.answer, 70) as answer
from responses r join tasks t on t.id = r.task_id left join users u on u.id = r.approved_by_user_id
where t.case_id = '<caseId>' order by r.version;

-- after an edit: Carol's one claim derives from every draft claim, so its label is the strictest of theirs
select r.status, c.label, c.categories, cardinality(c.derived_from_claim_ids) as derived_from, left(c.text, 60) as text
from claims c join responses r on r.id = c.response_id join tasks t on t.id = r.task_id
where t.case_id = '<caseId>' order by r.version, c.ordinal;

-- how the draft was handled, for agreement metrics later (FR-C5)
select action, details from audit_events
where action in ('response.drafted', 'response.submitted') order by occurred_at desc limit 2;
```

`draftOutcome` is `approved`, `edited`, `declined` or, in experiments 1 and 4, `written` or `released`.

In the Temporal UI, open `task-<id>` for Frontend lead: `Route`, `DraftWithAgent`, `NotifyHuman`, a timer, the
`answer` signal and `RecordHumanAnswer`. A plain human question has the same steps without `DraftWithAgent`.

## 5. Experiments

Predict the outcome of each one before you run it.

1. **L1: notes instead of a draft.**
   `update node_bindings set autonomy_level = 1 where node_id = '…c4';`, then ask again.
   *Prediction:*
   - Carol's inbox shows `"kind": "answer"` with `hasNotes: true`, and `GET …/draft` shows the notes.
   - `POST …/approve` returns `409`, because notes aren't an answer.
   - Her answer goes up as `produced_by = 'hybrid'`, labelled like the notes, with `draftOutcome: written`.
2. **The agent can't draft.** Back at L2, ask something the charter doesn't cover: *"What is the frontend hiring
   plan for Q1?"*
   *Prediction:*
   - Carol gets a plain question, and `agentCouldNotDraft` gives the agent's reason.
   - `GET …/draft` returns `404`.
   - The agent's attempt is stored as a `declined` draft, never sent up.
3. **L0.** `update node_bindings set autonomy_level = 0 …`, then ask.
   *Prediction:* a plain question, no `DraftWithAgent` in Temporal, and no draft row. A hybrid node at L0 behaves
   like a human node.
4. **Nobody acts** (about 8 minutes). Back at L2, ask with a short case:

   ```bash
   curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" localhost:8080/api/v0/cases \
        -d '{"originNodeId":"'$FRONTEND'","question":"Is the checkout UI ready for Friday'\''s launch?","timeout":"PT8M","humanSla":"PT1M"}'
   ```

   Don't act. *Prediction:*
   - After 1 minute the log shows a reminder for Carol.
   - After 2 minutes Priya's inbox has an `approve_draft` with the **same** draft (`GET …/draft` as Priya).
   - If Priya approves, `approved_by` is Priya.
   - If nobody does, at the deadline the draft goes up with *"Not reviewed: drafted by the agent at Frontend lead;
     nobody approved it before the deadline."*. It's recorded as `produced_by = 'agent'`, with no approver and
     `draftOutcome: released`.
   - At L1 the same wait ends with no answer (`timed_out`). Notes never go up.
5. **Inside a bigger case.** Ask at VP Engineering:
   `{"originNodeId":"…c3","question":"Is checkout ready for Friday's launch?"}`.
   Frontend lead's part waits for Carol's approval while the bot answers at once. VP Engineering's merged answer
   waits for both, and Carol's approved draft goes in like any other answer. If it contradicts the bot, the hold
   from [aggregation holds](aggregation-holds.md) still applies at VP Engineering.

## 6. In Slack (optional)

You need [Try it: OrgAsk in Slack](slack.md) set up, with Carol linked. Ask as Maya with
`/orgask Is the checkout UI ready for Friday's launch?` and pick **Frontend lead**.
- **At L2,** Carol's DM shows the question and **the draft**, the deadline after which it would go up unreviewed,
  and **Approve** (asks to confirm), **Edit** and **Decline**. **Edit** opens the answer modal already filled with
  the draft.
- **Once Carol acts,** the DM changes to say what happened, and Maya's thread gets the answer.
- **At L1,** the DM shows the notes, marked as not going up, with the usual **Answer** and **Decline**.

## 7. Put it back

```sql
begin; select set_config('app.tenant_id', '01900000-0000-7000-8000-000000000001', true);
delete from node_bindings where node_id = '01900000-0000-7000-8000-0000000000c4';   -- a human node again
commit;
```

The richer charter can stay. Charters are versioned, and the latest version is the one used.

## What's deliberately not here yet

- **L3/L4** (the agent answers on its own above a confidence threshold) behave as L2 for now.
- **There's no agreement metric or shadow mode yet** (FR-C6). The draft and the outcome are stored for it.
- **Bindings and autonomy levels are set by SQL** until the graph editor exists.
- **The agent drafts from its charter only.** With tools (MCP), drafts will be able to use live data.

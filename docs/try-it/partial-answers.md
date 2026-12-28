# Try it: partial answers and gaps

Hands-on check of [ADR-0024](../adr/0024-partial-answers-and-gaps.md). By the end you'll have seen:
- an agent answer the part of a question its charter covers and list the rest as **gaps**;
- those gaps travel up two levels to the asker;
- the case come back `partially_answered`, with the gaps next to the answer instead of inside it.

Time: about 15 minutes. Cost: a few model calls, about half a cent for each agent
that answers.

## 0. Before you start

You need the org, charters and model from [Try it: LLM routing and agents](llm-routing-and-agents.md), steps 0–2.
The backend on-call bot's charter says who is on call this week and that the payment API passed load testing. It
says nothing about a rollback plan.

Start the app on this branch:

```bash
git checkout feature/partial-answers
./gradlew :app:bootRun
```

Flyway applies **V12**, which adds `responses.gaps`. Partial answers stored before V12 get one gap pointing at their
text, so the new rule "a partial answer names at least one gap" holds for every row.

```bash
T=01900000-0000-7000-8000-000000000001
MAYA=01900000-0000-7000-8000-0000000000a1; PRIYA=01900000-0000-7000-8000-0000000000a3
CAROL=01900000-0000-7000-8000-0000000000a4
CEO=01900000-0000-7000-8000-0000000000c1; VP_ENG=01900000-0000-7000-8000-0000000000c3
BOT=01900000-0000-7000-8000-0000000000c5
H=(-H "X-OrgAsk-Tenant: $T" -H "Content-Type: application/json")
```

## 1. Ask the bot something it half knows

Priya asks her bot directly. Any manager above a node may ask it.

```bash
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" localhost:8080/api/v0/cases \
     -d '{"originNodeId":"'$BOT'","question":"Who is on call this week, and what is the rollback plan for the payment API?"}'
sleep 10
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" localhost:8080/api/v0/cases/<caseId> | jq '{status, finalAnswer, gaps}'
```

**Expect:**
- `"status": "partially_answered"`.
- `finalAnswer` says Alice is primary and Bob secondary, **and nothing about rollback**.
- `gaps` holds one item, roughly `{"node": "Backend on-call bot", "reason": "not_covered", "text": "the rollback
  plan for the payment API"}`. The model writes the wording, so it varies.

Before this feature, the bot would have declined the whole question and you'd have learned nothing about on-call.

## 2. Look underneath

```sql
-- psql "postgresql://orgask_app:orgask_app@localhost:5432/orgask"
begin; select set_config('app.tenant_id', '01900000-0000-7000-8000-000000000001', true);
select r.kind, r.produced_by, left(r.answer, 60) as answer, jsonb_pretty(r.gaps) as gaps
from responses r join tasks t on t.id = r.task_id where t.case_id = '<caseId>';

-- the database refuses a partial answer without gaps, and a full answer with them
update responses set gaps = '[]' where kind = 'partial';   -- ERROR: responses_gaps_match_kind
rollback;
```

The answer text has no "Not covered" paragraph. Gaps are data next to the answer: each place that shows the answer
renders them (REST returns them as `gaps`, and Slack adds the section).

## 3. Watch the gaps travel up two levels

Maya asks the CEO a question whose answer needs the frontend lead and the bot:

```bash
curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" localhost:8080/api/v0/cases \
     -d '{"originNodeId":"'$CEO'","question":"Is checkout ready for Friday, and what is the rollback plan if the payment API fails?"}'
# as Carol, answer her question (the router tailored it to the web app)
curl -s "${H[@]}" -H "X-OrgAsk-User: $CAROL" localhost:8080/api/v0/inbox | jq '.[0] | {requestId, question}'
curl -s "${H[@]}" -H "X-OrgAsk-User: $CAROL" localhost:8080/api/v0/inbox/<requestId>/answer \
     -d '{"answer":"The checkout UI is done and passed QA."}'
curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" localhost:8080/api/v0/cases/<caseId> | jq '{status, finalAnswer, gaps}'
```

**Expect:**
- `partially_answered`;
- a merged answer about checkout and the payment API;
- the bot's rollback gap in `gaps`, two levels below the CEO.

In the tasks list, VP Engineering's task is `submitted`, and its response is `partial` with the same gap. Every node
above a gap is partial.

What happened, by level:
- **The bot** answered partly and stored its gap.
- **VP Engineering** merged Carol's and the bot's claims (the model never sees the gaps), then **code** passed the
  bot's gap up and made the answer partial.
- **CEO:** the same again, one level up.

Before ADR-0024, the gap was a line of text, and the CEO's merge would have dropped it. The case would also have
said "answered".

## 4. Experiments

Predict each outcome first.

1. **Nothing covered.** Ask the bot *"What is the Q1 hiring plan?"*.
   *Prediction:* the bot declines as before, with no gaps of its own. Asked through VP Engineering, the bot shows
   up in VP Engineering's gaps as `{"reason": "declined", "text": "<the bot's reason>"}`.
2. **Everything covered.** Ask the bot *"Who is on call this week?"*.
   *Prediction:* `answered`, and `gaps: []`.
3. **A child times out.** Ask at the CEO with `"timeout":"PT6M","humanSla":"PT1M"`, and don't answer as Sam or
   Carol.
   *Prediction:* `partially_answered`, with `{"reason": "timed_out", "text": ""}` for each person who didn't answer.
   Their gap text is empty: only a decline has a reason to show.
4. **A partial draft on a hybrid node.** Make Frontend lead hybrid at L2 with the charter from
   [Try it: hybrid nodes](hybrid-nodes.md) step 1. Then ask it *"Is the checkout UI ready, and when does mobile
   checkout ship?"*. The charter covers the first part, not the second.
   *Prediction:* Carol gets an `approve_draft` whose `GET …/draft` lists a mobile-checkout gap. Then:
   - **Approve:** the case is partial with that gap.
   - **Edit:** your text goes up as a full answer, with no gaps.
   - **Do nothing until the deadline:** the draft goes up marked "Not reviewed", still with its gap.
5. **In Slack** (optional, with [Try it: OrgAsk in Slack](slack.md) set up): ask experiment 4 with `/orgask`.
   *Prediction:* the draft DM and the final answer in your thread both end with:

   ```
   Not covered:
   - Frontend lead: when mobile checkout ships
   ```

   At most 10 gaps are listed, then "and N more".

## What's deliberately not here yet

- **People can't list gaps** in their own answers. A human answers or declines.
- **No hold on gaps:** the `gaps` hold condition from ADR-0022 isn't built.
- **Late answers don't update a closed case** (the rest of FR-B8).
- **Growth up the tree:** gaps, like claims, pile up in deep trees. All are stored, but only 10 are shown.
  Re-summarizing per level is parked for the claim-growth discussion.

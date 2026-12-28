# Try it: aggregation holds (review before an answer goes up)

Hands-on check of [ADR-0022](../adr/0022-aggregation-holds.md). By the end, a contradiction between Carol and the
backend bot stops at VP Engineering, the node where the two answers meet. Priya decides what goes up, and Maya
gets the answer Priya settled rather than the dispute. You'll also see what happens when nobody decides, who may
change a node's hold policy, and how holds look in Slack.

Time: about 30 minutes, plus about 8 minutes of waiting in experiment 1. Cost: about half a cent for each agent that
answers, plus a fraction of a cent for routing and merging: a few cents per case.

## 0. Before you start

You need the org, charters and model from [Try it: LLM routing and agent answers](llm-routing-and-agents.md),
steps 0–2:

```
CEO (Maya)
├── VP Sales (Sam)
└── VP Engineering (Priya)            ← holds: a human node below the CEO
    ├── Frontend lead (Carol)
    └── Backend on-call bot (agent)
```

**Holds need the routing model** (`llm_providers.router_model`). Only the model reports conflicts. Rule-based
aggregation never holds (AC7).

## 1. Start the app on this branch

```bash
git checkout feature/aggregation-holds
# same environment as the LLM guide, with MODEL_API_KEY set
./gradlew :app:bootRun
```

Flyway applies **V10** (hold policies, holds, review requests, the tenant default timeout). Your data stays.
If you applied an earlier V10 from this branch before, Flyway stops with a checksum mismatch, because a comment
changed. Run `flyway repair` or reset the database as in the LLM guide.

```bash
T=01900000-0000-7000-8000-000000000001
MAYA=01900000-0000-7000-8000-0000000000a1; SAM=01900000-0000-7000-8000-0000000000a2
PRIYA=01900000-0000-7000-8000-0000000000a3; CAROL=01900000-0000-7000-8000-0000000000a4
CEO=01900000-0000-7000-8000-0000000000c1; VP_ENG=01900000-0000-7000-8000-0000000000c3
H=(-H "X-OrgAsk-Tenant: $T" -H "Content-Type: application/json")
```

## 2. VP Engineering's hold policy

```bash
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" localhost:8080/api/v0/nodes/$VP_ENG/hold-policy | jq
```

**Expect** `"source": "built_in"`, `"holdWhen": ["conflict"]`, `"onTimeout": null` and `"reserve": "PT4H"`. So:
- VP Engineering holds an answer when its children contradict each other.
- It keeps 4 hours of the case for that review.
- If nobody decides, the answer goes up marked as not reviewed (the conflict condition's default).

## 3. A question that will disagree

```bash
curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" localhost:8080/api/v0/cases \
     -d '{"originNodeId":"'$CEO'","question":"Did the payment API pass load testing, and is checkout ready for Friday'\''s launch?","timeout":"P1D"}'
```

**The deadline budget (ADR-0022 §4).** Look at the deadlines before anyone answers:

```sql
-- psql -d orgask   (superuser: sees all rows)
select n.title, t.deadline, t.hold_policy
from tasks t join nodes n on n.id = t.assignee_node_id
where t.case_id = '<caseId>' order by t.depth, n.title;
```

- **CEO:** has no `hold_policy`. The node a question is asked at never holds, because its answer goes straight to
  the asker.
- **VP Engineering:** has a snapshot of the policy it routed with. `reserved_ms` is `14400000` (4 hours, less than
  ¼ of a day).
- **Carol and the bot:** their deadline is 4 hours and 1 minute earlier than VP Engineering's. Without the hold it
  would be 1 minute earlier.

Now, as Carol, contradict the bot. The bot's charter says the payment API passed load testing.

```bash
curl -s "${H[@]}" -H "X-OrgAsk-User: $CAROL" localhost:8080/api/v0/inbox      # note the requestId
curl -s "${H[@]}" -H "X-OrgAsk-User: $CAROL" localhost:8080/api/v0/inbox/<requestId>/answer \
     -d '{"answer":"Not ready: the payment API is failing load tests."}'
```

## 4. Priya reviews

```bash
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" localhost:8080/api/v0/inbox | jq     # "kind": "review"
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" localhost:8080/api/v0/inbox/<reviewId>/review | jq
curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA"  localhost:8080/api/v0/cases/<caseId> | jq .status   # "open"
```

**What to expect** (the model decides, so the wording varies):
- **The review** has Carol's claim and the bot's claim as separate claims, plus a conflict claim with a
  `confidence` between 0 and 1. All of them have `"held": true`, and `unseenClaims` is 0.
- **It never includes the merged text,** only claims.
- **Maya** sees the case as still open, and VP Engineering's task as `awaiting_approval`.
- **The app log** has `New review … for user …` with ids only. Priya isn't in Slack, so her notice goes to the log.

If the review never appears, nothing was held (AC5). First check that both children answered:

```sql
select n.title, t.state, left(r.answer, 120) as answer
from tasks t join nodes n on n.id = t.assignee_node_id
left join responses r on r.task_id = t.id and r.status = 'submitted'
where t.case_id = '<caseId>' and t.depth = 2;
```

- **If the bot's task is `declined`,** its answer says why. VP Engineering's router may have tailored the bot a
  question broader than its charter, for example adding "architecture readiness". With one answer there is
  nothing to conflict. The question above names the payment API's load test, which keeps the bot's question within
  its charter.
- **If both answered,** the model didn't report a conflict. Ask again with an even clearer contradiction.

Now decide. Pick one of these, or run the case twice and try both:

```bash
# send it up as it is, with Priya as approver
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" -X POST localhost:8080/api/v0/inbox/<reviewId>/approve
# or write what goes up instead of the held claims
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" localhost:8080/api/v0/inbox/<reviewId>/rewrite \
     -d '{"answer":"Not ready: the payment API fails under load; launch moves to Monday."}'
```

Both return `202`. Then `GET /api/v0/cases/<caseId>`:
- **After approve:** the final answer contains both sides as the model wrote them.
- **After rewrite:** it contains `Not ready: … launch moves to Monday. (reviewed at VP Engineering)`, and not
  Carol's or the bot's claims.

Try to decide again:

```bash
curl -si "${H[@]}" -H "X-OrgAsk-User: $PRIYA" -X POST localhost:8080/api/v0/inbox/<reviewId>/approve | head -1
```

**Expect** `409`: a hold ends exactly once. As Sam, the same call returns `404`, because the request isn't his.

## 5. Look underneath

```sql
-- the hold: what triggered it, what it held, how it ended, and who decided
select h.state, h.triggered, cardinality(h.held_claim_ids) as held, h.conflicts, h.on_timeout,
       h.window_ends_at, h.decision, u.display_name as decided_by
from holds h join tasks t on t.id = h.task_id left join users u on u.id = h.decided_by
where t.case_id = '<caseId>';

-- VP Engineering's response versions: approve sends up v1 itself; a rewrite supersedes it with v2
select r.version, r.status, r.approved_by_user_id, left(r.answer, 80) as answer
from responses r join tasks t on t.id = r.task_id
where t.case_id = '<caseId>' and t.assignee_node_id = '01900000-0000-7000-8000-0000000000c3' order by r.version;

-- the reviewer's claim never has a weaker label than the claims it replaces (claims_check_derivation)
select c.text, c.label, c.categories, cardinality(c.derived_from_claim_ids) as derived_from, c.sources
from claims c join responses r on r.id = c.response_id join tasks t on t.id = r.task_id
where t.case_id = '<caseId>' and r.status = 'submitted' and t.assignee_node_id = '01900000-0000-7000-8000-0000000000c3';

-- the audit trail: held, then resolved or released
select action, actor_kind, details from audit_events
where action like 'hold%' or action = 'response.held' order by occurred_at desc limit 5;
```

In the Temporal UI, open `task-<id>` for VP Engineering. Its history shows `AggregateForReview`, `NotifyHuman`, a
timer, the `decide` signal and `DecideHold`.

## 6. Experiments

Predict the outcome of each one before you run it.

1. **Nobody decides** (about 8 minutes). Ask with a short case so the timers fire soon:

   ```bash
   curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" localhost:8080/api/v0/cases \
        -d '{"originNodeId":"'$CEO'","question":"Did the payment API pass load testing, and is checkout ready for Friday'\''s launch?","timeout":"PT8M","humanSla":"PT1M"}'
   ```

   Answer as Carol at once with the same contradiction, then don't decide.

   *Prediction:*
   - VP Engineering keeps back ¼ of its remaining time (about 1¾ minutes), because 4 hours is more than that.
   - After 1 minute the log shows `Reminder: review` for Priya.
   - After 2 minutes Maya has a review in her inbox: the hold escalated to the manager above.
   - At VP Engineering's deadline, the answer goes up with *"Not reviewed: VP Engineering held this answer for
     review, but nobody decided before the deadline."*
   - The hold's state is `released`, and a late approve returns `409`.
2. **Withhold instead.**
   `PUT /api/v0/nodes/$VP_ENG/hold-policy` with
   `{"holdWhen":["conflict"],"onTimeout":"withhold_held","reserve":"PT4H"}` as Priya. Repeat experiment 1.
   *Prediction:* the held statements don't reach Maya. In their place: *"3 statements withheld pending review at
   VP Engineering."* Then try `withhold_all`: VP Engineering appears in the case's `gaps` as declined, with *"Held
   for review at VP Engineering, not released."*
3. **Never hold.** Set `{"holdWhen":[]}`, then ask the case from step 3 again.
   *Prediction:*
   - Carol's deadline is only 1 minute before VP Engineering's: no reserve.
   - There's no review.
   - Maya's answer has a **Conflicting answers** section, as before this feature.

   `DELETE /api/v0/nodes/$VP_ENG/hold-policy` puts it back to the default.
4. **Who may change a policy.** Run the `PUT` from experiment 2 as Carol, as Sam and as Maya.
   *Prediction:*
   - **Carol** (a report) gets `404`.
   - **Sam** (a peer) gets `404`.
   - **Maya** (the manager above) gets `200`.

   The audit log names who changed it:
   `select actor_user_id, details from audit_events where action like 'hold_policy%'`.
5. **The reviewer loses access mid-review (AC10).** Ask the case from step 3, answer as Carol, and wait for
   Priya's review. Then move the frontend lead under VP Sales:

   ```sql
   begin; select set_config('app.tenant_id', '01900000-0000-7000-8000-000000000001', true);
   update nodes set parent_id = '01900000-0000-7000-8000-0000000000c2' where id = '01900000-0000-7000-8000-0000000000c4';
   commit;
   ```

   Wait 2 seconds for the relay, then open the review again.
   *Prediction:*
   - Carol's claim and the conflict are gone from Priya's view, and `unseenClaims` is 2.
   - If Priya rewrites, her statement replaces only the bot's claim. Carol's claim goes up unreviewed, followed
     by *"2 statements went up unreviewed: the reviewer at VP Engineering can't see where they come from."*

   Move the frontend lead back afterwards (`parent_id = '…c3'`).
6. **The tenant's default case length.** Make Maya a tenant admin:

   ```sql
   update users set is_admin = true where id = '01900000-0000-7000-8000-0000000000a1';
   ```

   Then:

   ```bash
   curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" -X PUT localhost:8080/api/v0/tenant/case-timeout -d '{"timeout":"P7D"}'
   ```

   Ask without a `timeout`, and check `select limits ->> 'timeout_ms' from cases order by created_at desc limit 1`.
   *Prediction:* `604800000` (7 days). As Priya, the same `PUT` returns `404`, because she isn't an admin.
   `DELETE` returns the default to 3 days.

## 7. In Slack (optional)

You need [Try it: OrgAsk in Slack](slack.md) set up, with Maya and Carol linked. Priya isn't in Slack, so give
VP Engineering to Maya for this section:

```sql
begin; select set_config('app.tenant_id', '01900000-0000-7000-8000-000000000001', true);
update node_assignments set user_id = '01900000-0000-7000-8000-0000000000a1' where id = '01900000-0000-7000-8000-0000000000d3';
commit;
```

1. **As Maya,** run `/orgask Did the payment API pass load testing, and is checkout ready for Friday's launch?`. The modal now has **Answer within**: pick
   *1 day*. Maya now holds two nodes, so it also asks where: pick **CEO**.
2. **As Carol,** answer the DM with *"Not ready: the payment API is failing load tests."*
3. **As Maya,** a new DM says *"New review for you at VP Engineering"*, with the question, "1 conflict, 3
   statements held", the deadline and what happens if nobody decides.
   - **It quotes no claim.** Press **Review**: the modal lists the claims with their sources, labels and the
     model's confidence, plus a **Write the answer** field.
   - **Write the answer**, or close the modal and press **Approve**, which asks you to confirm.
   - **The DM changes** to say what happened, and the answer arrives in the thread under Maya's question.

Afterwards, give VP Engineering back to Priya (`user_id = '…a3'`).

## What's deliberately not here yet

- **Only the `conflict` condition exists.** `always`, `gaps` and `sensitive` come later, and the API refuses them
  until then.
- **A reviewer can approve or rewrite, but not "ask the children again".**
- **Policies are per node or tenant-wide.** There's no subtree inheritance and no graph editor.
- **A held task cancelled by its parent leaves its hold row open.** The task itself closes correctly.

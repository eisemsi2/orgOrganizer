# ADR-0022: Aggregation holds (review before an answer goes up)

- **Status:** Accepted
- **Date:** 2026-12-13

## Context

Since [ADR-0021](0021-llm-aggregation.md), a node that delegated merges its children's answers into cited claims
and reports contradictions as conflicts. The merged answer then goes up to the parent **automatically**. Nobody
looks at it, even when it says "Frontend lead says the launch is on track; QA lead says two blockers are open".

The node where a contradiction first shows up is the **nearest common parent** of the nodes that disagree.
Aggregation runs bottom-up, so it's the first node that sees both sides. Its owner is usually the person who knows
which side is right. The asker, several levels up, usually doesn't.

Several later features also need "hold this node's result for a person before it goes up":
- approval gates for sensitive claims (FR-C7),
- managers who want every answer from their team reviewed,
- L2 draft approval (FR-C2).

So this ADR builds the general mechanism once, with the conflict case as its first use.

Today's constraints that shape it:

- **No pause exists.** A delegating node's owner is never involved (`TaskWorkflowImpl.delegate` → `aggregate` →
  up). The schema reserves `tasks.state = 'awaiting_approval'` and HITL kind `approve_draft`; no code uses them.
- **Time.** A child's deadline is at most one minute before its parent's (`TaskInput.MAX_CHILD_MARGIN_MILLIS`). A
  parent whose children answer late has about a minute left, which is not enough for a person to resolve
  anything.
- **Replay.** Cases already running have recorded histories that must replay unchanged (Temporal determinism).
- **Case length.** The REST API already accepts a case timeout from 1 minute to 30 days (default 3 days).
  Slack always uses the default, and tenants can't change the default.

## Decision

### 1. A hold policy per node

A **hold policy** says when a node's aggregated answer waits for review. It is data, stored per node, with one
tenant-wide default for nodes that have none:

| Field | Values | Default |
|---|---|---|
| `hold_when` | set of conditions (below); empty = never hold | `{conflict}` |
| `reviewer` | `owner` (the node's holder, then the usual escalation chain) | `owner` |
| `on_timeout` | `release_marked`, `withhold_held`, `withhold_all`; empty = each condition's default | empty |
| `reserve` | duration kept back for the review | 4 hours |

**Code decides whether to hold, never the model.** The conditions are checked by code against the aggregation
result. The model only supplies facts about it, such as which claims conflict and how sure it is.

**Who may set a policy.** The node's holder and the managers above it, which is exactly SpiceDB's
`node#manage`. A new permission `configure = manage` names the intent, so it can diverge later without touching
callers. The tenant default needs a tenant admin.

**Where it's set.** Through the REST API (and seed data) until the graph editor exists:
`/api/v0/nodes/{id}/hold-policy` and `/api/v0/tenant/hold-policy` (GET, PUT, DELETE), via `HoldPolicyService`.
- Anyone who may not `configure` the node, or isn't a tenant admin for the default, gets 404, as for anything they
  can't see.
- Tenant admins don't get `configure` on nodes. When people's answers wait for review is authority, not structure,
  so it follows `manage` rather than `edit`.
- Every change writes an audit event (`hold_policy.updated` / `hold_policy.cleared`) with the policy's values.

**Policy snapshot.** The policy is read once, when the node routes the question, and stored with the task. The
reserve (section 4) and the hold check (section 2) use the same copy, so a policy edited mid-case can't make the
deadline budget and the hold disagree.

The copy is `tasks.hold_policy`, written only for a node that can hold:
`{"hold_when": ["conflict"], "on_timeout": null, "reserve_ms": 14400000, "reserved_ms": 14400000}`, where
`reserved_ms` is the time actually kept back (the ¼ cap may make it smaller than `reserve_ms`). Null means the node
can't hold, so its answer is never held.

### 2. Conditions

| Condition | Holds when | Default `on_timeout` | Built in |
|---|---|---|---|
| `conflict` | the aggregation reported at least one conflict | `release_marked` | **this milestone** |
| `always` | every aggregated answer | `withhold_all` | later |
| `gaps` | at least one child didn't answer | `release_marked` | later |
| `sensitive` | a claim is `confidential` or stricter, or has a listed category | `withhold_held` | later (FR-C7) |

- **Every conflict holds.** The model's confidence that the claims really contradict each other (0–1, per
  conflict) is shown to the reviewer, but never decides whether to hold. Self-reported confidence isn't calibrated
  enough to skip a review.
- **Only human-owned nodes hold.** A node holds only if its binding is `human` or `hybrid` and it has a holder.
  These nodes never hold, and their answer goes up as today with the conflict marked:
  - **The node the question was asked at.** The asker sees the conflict in their answer.
  - Agent-owned nodes.
  - Vacant nodes.
- **What is held.** The conflict claims, plus every merged claim that cites a child claim involved in a conflict.
  These are the *held claims*. Other claims are not held.

### 3. What the reviewer can do

- **Approve as is.** The answer goes up unchanged. The reviewer is recorded as its approver (FR-B5's "node → source
  → approver").
- **Write the answer.** The reviewer writes the statement that goes up instead of the held claims. It is stored as
  a new claim deriving from every child claim the held claims cite. It therefore keeps their strictest label and
  all their categories (code, then the `claims_check_derivation` trigger). The non-held claims are kept. The
  result is a new version of the node's response, with the reviewer as approver.
  - The reviewer can't lower a label. Making something less sensitive stays declassification (FR-D5).
- **Ask the children again** (reopen the tasks that disagree with a clarification, then aggregate again) is a
  later milestone. Until then, a reviewer can ask a new question from their own node through the normal ask flow.

**What the reviewer sees.** Only the claims whose source responses they may `view` in SpiceDB.
- Claims they can't see are not shown and can't be replaced. They go up unreviewed, with a note saying so.
- Today a node's holder manages its children, so they can view all of them. The check is still made, so that
  category restrictions (FR-D7) narrow it later without changing this design. A reorg during the hold narrows it
  today: access follows the current hierarchy (`authz/README.md`).
- **How it's checked** (`ReviewVisibility`). A claim is seen if the reviewer may `view` every response it derives
  from. A claim that derives from nothing, such as a note, is always seen. SpiceDB is asked fully consistent,
  outside any database transaction, once per source response.
- **It's checked twice.** The review view checks it to decide what to show. The `decideHold` activity checks it
  again when it records the decision, so the decision covers what the reviewer may see at that moment:
  - **Approve with unseen claims:** a new version goes up: every claim, plus a note ("2 statements went up
    unreviewed: the reviewer at vp_eng can't see where they come from"). With nothing unseen, the draft itself
    goes up, as before.
  - **Rewrite:** the reviewer's statement replaces only the held claims they see, and derives only from those. The
    unseen ones stay in place, followed by the same note.
  - **A reviewer who sees no held claim** can't rewrite (409, and the activity refuses it too). They can approve,
    or let the hold escalate.
- **The review shows claims, never the merged text,** because that text quotes every claim.

### 4. Time: the reserved window

A node whose policy can hold gives its children an earlier deadline:

```
reserve        = 0                                       if the node can never hold (agent, vacant, origin, held by
                                                         the asker (#28), empty hold_when)
               = min(policy.reserve, ¼ of the node's remaining time)   otherwise
child deadline = node deadline − aggregation margin − reserve
```

- **No conflict, no wait.** Aggregation runs as soon as the last child finishes (as today), and the answer goes
  up at once. The reserve only costs the children time.
- **Conflict.** The reviewer has at least the reserve, or more if the children finished early. While they have
  it, the normal human-task loop applies: reminder, then escalation (FR-C3), with the node's SLA.
- **The ¼ cap** keeps short cases usable. In a 1-hour case a node keeps at most 15 minutes.
- **The `route` activity computes the children's deadline** and returns it in `RouteResult.childDeadlineEpochMillis`.
  The workflow passes it to each child's `TaskInput`. It does no arithmetic of its own on the reserve, so it never
  needs the clock or the policy. "Remaining time" is counted from when Temporal scheduled the routing attempt, the
  same clock as the workflow's deadlines. A retry of `route` returns the deadline already stored on the children.
- **No `getVersion` for this step.** The new value comes from a recorded activity result, not from new workflow
  logic. A route recorded before this change has no `childDeadlineEpochMillis` (it reads as null), and the workflow
  then uses the old `TaskInput.childDeadlineEpochMillis()`. So an old history replays the same path, and
  `task-delegated-v0.json` in `WorkflowReplayTest` checks it. Even a case whose `route` ran on the old code and
  whose delegation runs on the new code gets the old deadline, which `getVersion` alone would not ensure. The hold
  step (section 8) is new workflow logic and still needs `getVersion`.

*Amendment 2026-12-28 (#28, Proposed):* a node held by the asker never holds either. In a small org one person often
holds a node below the one they asked at (FR-A8); holding there made the asker's own question wait for the asker's
review. They see the conflict in their answer, as at the origin.

### 5. When nobody decides: `on_timeout`

When the window ends without a decision, one of three actions decides what goes up:

| Action | What goes up |
|---|---|
| `release_marked` | The aggregated answer unchanged, with a note naming the open hold ("Not reviewed: VP Engineering didn't resolve this conflict by the deadline"). |
| `withhold_held` | Only the claims that weren't held. Each held claim is replaced by "1 statement withheld pending review at VP Engineering". |
| `withhold_all` | Nothing. The node is reported as a gap ("held for review at VP Engineering, not released"). |

- **The strictest action wins** when several conditions triggered: `release_marked` < `withhold_held` <
  `withhold_all`. That's the same rule as labels, so a forgotten review can never release what a condition said to
  hold back.
- A policy that sets `on_timeout` uses it for every condition. The person who set it chose it explicitly, and
  the audit log records it. A policy that leaves it empty uses the strictest default among the conditions that
  triggered.
- **Reminders and escalation are not timeout actions.** They happen inside the window.

### 6. Case length

- **Tenant default.** A tenant can set a default case timeout (between 1 minute and 30 days). When unset, it's 3
  days, as today.
  - Set by tenant admins through `/api/v0/tenant/case-timeout` (`TenantSettingsService`).
  - `CaseService.defaultLimits` applies it to REST asks without a `timeout` and to every Slack ask.
  - The default human SLA becomes `min(4 hours, timeout)`, so a short default stays valid. Before this change, a REST
    ask with a `timeout` under 4 hours and no `humanSla` was refused.
- **Slack.** The ask modal gets an optional "Answer within" choice: 1 hour, 1 day, 3 days, 7 days, 14 days or 30
  days. Its placeholder names the tenant's default.
  - `/orgask` now always opens the modal, also for someone who holds one node, which costs them one click. The
    node is named rather than picked, and its id travels in the modal's private metadata. On submit it's checked
    again, as a picked node is.
  - A submitted value that isn't one of the choices is refused.
  - Errors about asking are shown on the question field, because a one-node modal has no node field.
- **The 30-day maximum stays.** Temporal timers can wait longer. But a case running for weeks outlives several
  deploys, and its history grows with reminders. Raising the cap is one constant once someone needs it.

### 7. Design patterns

| Pattern | Where | Why it fits |
|---|---|---|
| **State machine** (explicit states, events and a transition table) | `HoldMachine` for one hold's lifecycle | A hold has a small set of states, and some transitions must be impossible, such as a decision after release. A pure `next(state, event)` makes every transition unit-testable without Temporal, and illegal ones throw. |
| **Functional core, imperative shell** (effects as data) | `HoldMachine.next` returns the new state plus a list of effects (notify, escalate, record decision, release) | The core stays pure and deterministic, which is what Temporal replay needs. The workflow is a thin driver that runs effects as activities. |
| **Strategy, one per enum constant** | `TimeoutAction` (`RELEASE_MARKED`, `WITHHOLD_HELD`, `WITHHOLD_ALL`) | Each action is a pure function from (answer, held claims) to the answer that goes up. Adding an action adds an enum constant, not a workflow branch. Strictness is the enum's order, so "the strictest wins" is `max`. |
| **Specification** | `HoldCondition` (`CONFLICT`, later `ALWAYS`, `GAPS`, `SENSITIVE`): `matches(answer)` and `heldClaims(answer)` | Each condition is a small, separately testable predicate. A policy is their OR. New conditions don't change the hold step. |
| **Policy snapshot** (value object) | `HoldPolicy` record, copied onto the task at routing | An immutable value read once makes the deadline budget and the hold decision agree. It's also what the audit log shows. |

**Rejected:** a state machine library (e.g. Spring Statemachine).
- It keeps its own state and threads, which breaks Temporal's deterministic replay.
- It would be a new dependency for about 50 lines of logic.

The database also stores the hold's state. A trigger rejects transitions the table doesn't allow, so the
database enforces the same rules as `HoldMachine`.

### 8. Workflow shape

```
delegate → aggregate ─ no hold ─────────────────────────────────────────────→ submit
                     └ hold → HoldMachine: notify reviewer → wait for decision or timer
                                  (reminder / escalation per SLA) → decided   → record decision → submit
                                                                   → window over → on_timeout action → submit
```

- **While held:** the aggregated response is stored as a **draft** (not visible upward), and the task is
  `awaiting_approval`. The hold row starts `held` and moves to `awaiting_review` in the same transaction as its
  review request (`hitl_requests.kind = 'review'`, pointing at the draft).
- **When the hold ends:**
  - **Approved as is:** the draft itself goes up (status `submitted`), with the reviewer as approver.
  - **Anything else** (a rewrite or a timeout action) changes what goes up, so it is a new version of the
    response (`FinalAnswer`), and the draft becomes `superseded`. V4 requires `submitted_at` on every status but
    `draft`, so on a superseded draft it records when the draft left draft.
  - **A note is also a claim.** The next aggregation up works on claims and must cite every one, so a note
    ("Not reviewed: …", "3 statements withheld …") can't be lost on its way to the asker.
  - **`withhold_all`:** a `declined` response with the note and no claims goes up. The parent then lists the node
    under "No answer from:" with the reason, as for any child that declined. *(Since ADR-0024: as a `declined`
    gap.)*
- **Reminders and escalation** reuse the human-task path (FR-C3): `escalate` reminds the reviewer, then asks the
  nearest holder above who isn't the asker (vacant nodes passed over; #22), with a new `review` request. The hold's state becomes `escalated` when that request is created (not at the reminder; a tool-data hold never
  becomes `escalated`, ADR-0025 §4).
- **Decisions** arrive as the `decide` signal (`ReviewDecision`). `HumanTaskService.approve` / `rewrite` check that
  the caller is the recipient of an open review request. The `decideHold` activity checks again under a lock, so a
  decision racing the window's end is refused if the hold was released first (AC9).
- **Review notices** carry `review = true`. In Slack (`SlackHumanTaskNotifier`) a review is a DM with **Review**
  and **Approve** buttons, chosen by the user over listing the claims in the DM:
  - **The DM quotes no claim.** It shows the node, the question, the counts ("1 conflict, 3 statements held"), the
    SLA, and what happens if nobody decides by the window's end. Two reasons:
    - The DM goes out seconds after the hold starts. The authz relay (every 2s) may not yet have told SpiceDB about
      the children's answers, so a claim list built then could be incomplete.
    - A DM stays in Slack after the reviewer's access is gone, such as after a reorg.
  - **Review** opens a modal built at click time from `HumanTaskService.review`. It shows the claims the reviewer
    may see, held ones first, each with its sources, label and categories, and the conflicts with the model's
    confidence. It counts the held claims they may not see, and has a **Write the answer** field.
    - If no held claim is in sight, there's no field, only a pointer to Approve.
    - It lists at most 25 claims. A claim longer than one Slack section is cut, with a pointer to the web inbox.
  - **Approve** asks for confirmation first, because the answer goes up with the reviewer as its approver.
  - Either decision replaces the buttons with what happened. A review that ended meanwhile shows "This review is no
    longer open." Someone the request wasn't sent to gets the same message, so nothing tells them it exists.
  - A notice whose hold already ended isn't posted.
- **Versioning:** the new step sits behind `Workflow.getVersion("aggregation-holds", …)`. Cases started before it
  replay their recorded path, which has no holds.
- **The model call stays outside DB transactions,** and decisions arrive as signals, as human answers do today.
- **ADR-0021 prompt changes:**
  - The aggregation prompt must keep contradicting claims as separate claims and not merge both sides into one
    line. The live test showed this happening in 2 of 3 runs.
  - The schema gains a `confidence` per conflict.

### Invariants

| Invariant | Enforced by |
|---|---|
| Whether to hold is decided by code from the aggregation result, never by the model | `HoldCondition` + tests |
| A held answer is not visible upward until the hold ends | Draft status; parent reads only submitted responses + `CaseFlowIT` |
| A hold ends exactly once: by one decision or by its timeout action, never both | `HoldMachine` transition table + DB trigger on hold state + idempotent activities |
| A reviewer's answer never has a weaker label or fewer categories than the claims it replaces | Code + `claims_check_derivation` |
| The reviewer never sees a claim whose source response they can't `view` | Authorizer check per source response + test |
| A timeout never releases more than the strictest triggered condition allows | `TimeoutAction` order + tests |
| Reserve and hold use the same policy | Snapshot on the task + test |
| Cases started before this change replay unchanged | `Workflow.getVersion` + replay test |
| Only holders and their managers (and tenant admins, for the default) change a policy | SpiceDB `configure` / tenant admin + API tests |

### Alternatives considered

- **Let the model's confidence decide** (hold only above a threshold). Rejected by the user. Confidence is
  shown, never used to skip a review.
- **Hold only at the root** (the asker resolves). The asker is usually the person who knows least about a
  disagreement deep in the tree.
- **Escalate an unresolved conflict to the next ancestor at timeout.** By then that ancestor's own window is
  running too. Escalation happens *inside* the window (FR-C3) instead.
- **Use whatever time is left (no reserve).** Simpler, but a resolution can't be counted on when children answer
  late.
- **A conflict-only pause.** Less code now, but FR-C7, "review everything" and L2 approval would each need another
  pause. The general hold costs little more.
- **Store the policy in `node_bindings.agent_config` JSON.** No migration, but unchecked by the database and
  mixed with agent settings. A table of its own gets constraints.

## Acceptance criteria

1. **Given** a human-owned node with the default policy whose children's answers conflict, **when** it aggregates,
   **then** its answer is held: the response is a draft, the task is `awaiting_approval`, and its owner gets a
   review request showing the conflicting claims, the model's confidence per conflict, and the question.
2. **Given** a held answer, **when** the reviewer approves it, **then** it goes up unchanged, with the reviewer
   recorded as approver, and the case continues.
3. **Given** a held answer, **when** the reviewer writes an answer, **then** a new response version goes up. In it,
   the held claims are replaced by the reviewer's claim, which derives from their source claims, keeps their
   strictest label and all categories, and names the reviewer as approver. The draft is `superseded`.
4. **Given** a held answer and no decision, **when** the window ends, **then** the `on_timeout` action applies
   (default `release_marked`, with the note), and the case completes.
5. **Given** an aggregation without conflicts, **then** nothing is held and the answer goes up at once.
6. **Given** a conflict at the origin node, an agent-owned node or a vacant node, **then** nothing is held and the
   answer goes up with the conflict marked, as today.
7. **Given** no routing model (rule-based aggregation, which reports no conflicts), **then** nothing is held.
8. **Given** a human-owned node that can hold, **then** its children's deadline is earlier by
   `min(reserve, ¼ of remaining time)`. **Given** a node that can't hold, **then** child deadlines are unchanged.
9. **Given** a decision that arrives after the hold was released (or a second decision), **then** it is refused,
   and the released answer doesn't change.
10. **Given** a reviewer who can't `view` one of the source responses, **then** those claims are not shown to
    them and go up unreviewed with a note.
11. **Given** no decision within the SLA, **then** the reviewer is reminded and the hold escalates (FR-C3), and the
    escalated person can decide.
12. **Given** a user who isn't the node's holder or a manager above it, **when** they set its policy, **then**
    they're refused. Only a tenant admin can set the tenant default.
13. **Given** a case started before this change, **then** its history replays without errors.
14. **Given** a tenant default case timeout, **then** new cases without an explicit timeout use it. **Given** an
    ask from Slack with "Answer within: 7 days", **then** the case timeout is 7 days.
15. **Given** the model reports two contradicting claims, **then** they stay separate claims, and the conflict
    cites both, with a confidence between 0 and 1.
16. **Given** a held answer whose reviewer is linked to Slack, **then** they get a DM with the question, how much
    is held and the deadlines (no claim text), a "Review" button and an "Approve" button. "Review" opens a modal
    with the claims they may see and the confidence per conflict, plus a field to write the answer. The asker's
    thread gets the final answer once the hold ends.

## Consequences

- Contradictions get resolved by the person closest to them, and the asker gets an answer instead of a dispute.
- Children of human-owned nodes get less time, by up to one reserve per human level. A 3-day case with three
  human levels can lose up to 12 hours at the bottom.
- A case can now wait on a manager who isn't otherwise involved in it. The timeout action keeps it from being
  stuck.
- Reviewers become approvers in provenance, which FR-B5 already expected.
- **Follow-ups:**
  - the `always`, `gaps` and `sensitive` conditions,
  - "ask the children again",
  - policies inherited by a subtree,
  - the policy in the graph editor,
  - L2 approval on the same `HoldMachine`,
  - maybe moving the whole task lifecycle onto the state-machine pattern.
  - **Known gap:** a held task that its parent cancels (its parent's deadline passed first) closes, but its hold
    row stays open. That's rare, because the reserve gives a held node's children an earlier deadline. The fix
    releases or closes the hold in the same step.
  - Measure how long the Slack Review button takes to open its modal (a DB read plus SpiceDB checks, against
    Slack's 3 seconds).

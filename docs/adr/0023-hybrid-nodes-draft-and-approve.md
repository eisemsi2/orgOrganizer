# ADR-0023: Hybrid nodes: the agent drafts, the holder approves (L1/L2)

- **Status:** Proposed
- **Date:** 2026-12-14

## Context

FR-C2 defines an autonomy ladder per node and makes **L0–L2 P0**:
- **L1:** the agent prepares context and the person answers.
- **L2:** the agent drafts and the person approves or edits.

FR-C5 (P0) asks that human edits to drafts are captured as feedback. ADR-0002 calls the hybrid binding a primary
path for judgment questions.

**What already exists:**
- **The schema plans for it:**
  - `node_bindings.kind = 'hybrid'` with `autonomy_level` 0–4. A hybrid node must have an LLM provider.
  - `hitl_requests.kind = 'approve_draft'`, which must have a `draft_response_id`.
  - `responses.status = 'draft'`, plus `approved_by_user_id` and `autonomy_level`.
- **But a hybrid node never runs its agent today.** Both routers treat it like a human node and ask its holder
  (ADR-0018, ADR-0019 §"Agents").

**The question was where a draft lives in the workflow.** ADR-0022 reserved the hold condition `always`, so one
option was to treat a draft as an aggregated answer held for review.

## Decision

### 1. A draft step in front of the existing ask-the-holder loop

When routing decides to ask the holder of a hybrid node at **L1 or higher**, the route activity returns a new
action, `DRAFT_FOR_HUMAN`, and creates no request. The workflow then:
1. **Drafts.** `draftWithAgent` calls the node's agent outside any transaction, as `answerWithAgent` does. It stores
   the result as a response with `status = 'draft'` and `produced_by = 'hybrid'`, then creates the holder's
   request:
   - **L2 and above:** `approve_draft`, linked to the draft.
   - **L1:** `answer`, with the draft attached as notes (`draft_response_id` set).
2. **Waits** with the same loop as a human question (`askHuman`), unchanged: SLA, reminder, escalation to the
   manager above, and the deadline.

**Behaviour by level:**
- **L0 hybrid** behaves exactly as today: a plain question, and no model call.
- **L3/L4** aren't built (P1). Until they are, they behave as **L2**, the safe direction.

**Alternative rejected: a hold with `always`.** That would reuse the review modal and `HoldMachine`, but it brings
semantics that don't fit a leaf node:
- a reserve taken from the deadline budget;
- held-claim subsets and reviewer visibility checks (a holder always sees their own node's draft);
- three timeout actions.

The ask-the-holder loop already has the right waiting behaviour, and the schema already reserved `approve_draft`
for this.

### 2. What the person can do

| | L2 (`approve_draft`) | L1 (`answer` with notes) |
|---|---|---|
| **Approve** | The draft is submitted unchanged: same response and claims, `approved_by` = the person, `autonomy_level` 2 | Not offered (409) |
| **Write or edit** | A new version, `produced_by = 'hybrid'`, `approved_by` = the person | A new version, `produced_by = 'hybrid'`, `approved_by` = the person |
| **Decline** | Declined with a reason, as for a human question | Same |

**Who can act.** Approving, editing and declining go to the request's recipient, who is the holder or, after
escalation, the manager above. The escalated request keeps its kind and its draft.

**Labels never weaken.** An answer the person writes with a draft or notes in front of them **derives from every
draft claim**:
- It's one claim with the strictest label among them and the union of their categories.
- `claims_check_derivation` (V4) already rejects anything weaker, so the database enforces it.
- This is deliberately the same at L1 and L2. The person may copy anything they were shown.

**Feedback (FR-C5).** The draft response stays as a `draft` row next to the submitted one, so the pair is the
feedback record. The audit event `response.submitted` records `draftOutcome`: `approved`, `edited` (L2), `written` (L1, an
answer written with notes), `declined` or `released`. Agreement metrics come with shadow mode (FR-C6, P1).

### 3. When nobody decides

- **L2:** at the node's deadline, the draft goes up **marked**. It becomes a new submitted version whose text ends
  with *"Not reviewed: drafted by the agent at <node>; nobody approved it before the deadline."*
  - It's recorded as `produced_by = 'agent'`, `approved_by` null, `autonomy_level` 2.
  - The marking is a claim (`internal`) so the aggregator and the asker see it.
  - (User decision, 2026-12-14. It mirrors a hold's `release_marked`.)
- **L1:** the notes are context for the person, not an answer, so nothing goes up. The task times out as today.

### 4. When the agent can't draft

If the agent declines, has no model, or fails permanently, the holder gets a plain `answer` request with no draft.
The notice says why: *"The agent couldn't draft: <reason>"*. From then on the node behaves as a human node, and
nothing is released at the deadline.

### 5. Channels

- **REST:**
  - `GET /inbox` shows `kind: approve_draft`, or `answer` with `hasNotes`; `agentCouldNotDraft` gives the agent's
    reason when it tried and declined.
  - `GET /inbox/{id}/draft` returns the draft's text and claims with their labels, to the recipient only.
  - `POST /inbox/{id}/approve` accepts `approve_draft` requests as well as reviews.
  - `POST /inbox/{id}/answer` writes or edits the answer, and declines with `"decline": true`.
- **Slack:** the DM shows the question and the draft (or notes), cut to fit, since the holder may always see their
  own node's draft:
  - **L2:** *Approve* (with a confirm dialog), *Edit* (a modal prefilled with the draft) and *Decline*.
  - **L1:** the notes plus the usual *Answer* and *Decline*.

  The DM changes once handled. This differs from the review DM (ADR-0022 §8), which quotes no claim, because
  there the reviewer's access to each child's answer can change during the review.

### 6. Replay

`DRAFT_FOR_HUMAN` appears only in new histories. Recorded routes replay their recorded action, so no
`Workflow.getVersion` is needed. `WorkflowReplayTest` gets a recorded hybrid history.

## Acceptance criteria

1. **Given** a hybrid node at L2 with a holder, **when** routing asks its holder, **then**:
   - the agent drafts outside a transaction;
   - the draft is stored with `status = 'draft'` and `produced_by = 'hybrid'`;
   - the holder gets an `approve_draft` request linked to it;
   - the task is `awaiting_human`.
2. **Given** an L2 draft, **when** the holder approves, **then**:
   - the draft is submitted unchanged, with `approved_by` = the holder and `autonomy_level` 2;
   - its claims keep their labels;
   - the request is completed, and the audit event records `draftOutcome: approved`.
3. **Given** an L2 draft, **when** the holder sends their own text, **then**:
   - a new version is submitted, with `produced_by = 'hybrid'` and `approved_by` = the holder;
   - its one claim derives from every draft claim, with the strictest label and the union of their categories;
   - the draft stays as a `draft` row;
   - the audit event records `edited`.
4. **Given** an L2 draft, **when** the holder declines with a reason, **then** the task is declined as for a human
   question, and the audit event records `declined`.
5. **Given** a hybrid node at L1, **then**:
   - the holder's request is an `answer` with the notes attached;
   - their answer derives from the notes' claims, as in AC3;
   - approve returns 409.
6. **Given** the agent declines or fails to draft, **then**:
   - the holder gets a plain `answer` request without a draft, and the notice gives the reason;
   - at the deadline nothing is released.
7. **Given** nobody acts within the SLA, **then**:
   - the holder is reminded, then the manager above gets the request with the same kind and draft;
   - the manager can approve or edit it, and `approved_by` is the manager.
8. **Given** nobody acts by the deadline, **then**:
   - **L2:** a new version goes up with the "Not reviewed" note, `produced_by = 'agent'` and no approver, and the
     audit event records `released`;
   - **L1:** the task times out with no response.
9. **Given** a hybrid node at L0, **then** it behaves as a human node, with no model call. **Given** L3 or L4,
   **then** it behaves as L2.
10. **Given** someone other than the recipient, **then** the draft view, approve and answer return 404. **Given**
    a request that's already decided, **then** they return 409.
11. **Given** a request's draft, **then** it belongs to the request's own task. This is enforced by a foreign key,
    V11.
12. **Given** recorded histories from before this change, **then** they replay unchanged, and a recorded hybrid
    history replays too.
13. **Given** Slack, **then**:
    - an L2 DM shows the draft with Approve (confirm), Edit (a prefilled modal) and Decline;
    - an L1 DM shows the notes with Answer and Decline;
    - the DM changes once the request is handled.

## Consequences

- **The decision is made in Java, not by the model.** The routers' allowed actions don't change, and the route
  activity turns "ask the holder" into "draft first" from the binding.
- **The draft costs a model call before the person's SLA starts.** Model time comes out of the node's deadline.
- **Today a draft comes only from the charter.** An agent with tools (MCP, FR-E3) will make drafts useful for real
  questions. The parked follow-up for partial answers (an agent answering what its charter covers and reporting
  the rest as gaps) matters more here, because an all-or-nothing decline leaves the holder with no draft.
- **Binding and autonomy are set by SQL until the graph editor exists.**
- **Follow-ups:**
  - agreement metrics and shadow mode (FR-C6);
  - estimate drafts (FR-C8, `confirm_estimate`);
  - L3/L4.

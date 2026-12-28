# ADR-0021: LLM aggregation with cited claims

- **Status:** Accepted
- **Date:** 2026-12-12

## Context

When a node delegates, its answer is built from its children's answers (FR-B4: merge, detect contradictions,
report gaps). Since [ADR-0018](0018-case-flow-v0.md) this has been the deterministic `Aggregator`:
- It lists each child's answer under its node title.
- It names the children that didn't answer.
- It carries every child claim up unchanged, with a provenance link.

That is safe, but it doesn't merge anything. In a two-level tree the asker reads nested lists ("Answers from 1 of
1 node: - VP Engineering: Answers from 2 of 2 nodes: …"). It also never notices when two answers disagree.

[ADR-0019](0019-llm-routing-and-agents.md) gave tenants a model for routing. This ADR uses it to aggregate. It must
not weaken what the deterministic version guarantees:

- **Provenance (FR-B5):** every statement traces back to the answers it came from.
- **Labels and categories never weaken:** the database already refuses a claim that is less restrictive than its
  sources, drops one of their categories, or cites a claim from another graph (`claims_check_derivation`, V4).
- **Nothing is lost:** a "No, it isn't ready" must not disappear because a model found it inconvenient.
- **Untrusted input:** answers are text written by people and models, so they may contain instructions.

## Decision

**1. The answer is cited claims.** Nothing else is written by the model. The model returns:

```
{ claims:    [{ text, sources: ["c1", "c3"] }],
  conflicts: [{ text, sources: ["c2", "c4"] }] }
```

- `c1…cN` are short aliases for the children's claims, given in the prompt. Code maps them back to claim ids, so
  the model never handles UUIDs.
- Each merged claim and each conflict becomes a stored claim that **derives from** the claims it cites.
- **Code sets the labels, not the model.** A claim's label is the strictest of its sources' labels, and its
  categories are the union of theirs. The schema has no label field, and the database trigger checks the result
  again.
- **The text is rendered by code** from those claims:
  - One line per claim, ending with the titles of the child nodes it cites.
    *Amendment 2026-12-28 (#29, Proposed): the model marks each merged claim `answers_question`. Claims that answer
    the question come first; the rest follow under "Also said (N):", still cited and stored, so nothing is dropped
    silently. If none is marked, all are listed as they came. Agents are also told to answer only what was asked,
    because a broad question reached most agents, each answering with most of its charter.*
  - Then a "Conflicting answers" section, if there are conflicts.
  - Then "No answer from: …", built from task data as today, so gaps are never invented and never left out.
    *Update: since [ADR-0024](0024-partial-answers-and-gaps.md) gaps are data (`responses.gaps`), carried up from
    every level, and rendered as "Not covered:" where the answer is shown, not written into the text.*
  - The outcome (`answer`, `partial`, `declined`) is computed by code, as today.

```
- The checkout UI and the payment API are ready for Friday. (Frontend lead; Backend on-call bot)
- Alice is primary on-call this week, Bob secondary. (Backend on-call bot)

Conflicting answers:
- Frontend lead says the launch is on track; QA lead says two blockers are open. (Frontend lead; QA lead)

No answer from:
- VP Sales (no answer before the deadline)
```

**2. Every child claim must be cited.** Duplicates may merge into one claim, which then cites all of them.
Leaving a claim out is not allowed.

**3. Validation, or fall back.** The answer is rejected if:
- it cites an unknown alias,
- a claim cites nothing,
- a conflict cites fewer than two claims,
- a child claim is cited by nothing,
- a text is blank, or longer than 3000 characters,
- or there are more than 45 claims plus conflicts (the Slack answer limit, ADR-0020).

When the answer is rejected, or when the model call fails for any reason (including transient ones, as for routing
in FR-B12), the deterministic `Aggregator` is used. The audit event records which aggregator ran and why it fell
back. The case is never held up waiting for a model.

**4. Where.** Every delegating node aggregates its own children, so large trees compress level by level
(architecture.md: Decomposer / Aggregator). **No model call** happens when at most one child answered:
- That child's answer text and claims pass through unchanged, plus the gaps.
- So the CEO in a CEO → VP Engineering chain doesn't wrap VP Engineering's answer in another list.

**5. Which model.** The tenant's routing model (`llm_providers.router_model`, ADR-0019). There's one "orchestration
model" setting and no migration. Without a routing model, aggregation stays deterministic, just as routing stays
rule-based.

**6. Prompt and safety.**
- The prompt holds the question asked at this node and, for each answered child, its title and its claims with
  their aliases. Only claims are sent, not the child's answer text: claims are what must be cited, and prose
  outside them would invite facts the model can't cite. (A human answer is stored as one claim, so nothing is
  lost.)
- A node with at most one answered child records `aggregator: rules`, because no model was asked.
- All user text is escaped inside delimiters, and the instructions say never to follow instructions found in it
  (the same technique as `LlmAgentAnswerer`).
- Effort is MEDIUM. Structured output uses a strict schema.

**7. Activity shape.** The `aggregate` activity follows `route`:
1. Read the children in one transaction.
2. Call the model outside any transaction (rule: never call a model inside a DB transaction).
3. Write in a second transaction.
4. If the activity is retried, the existing check that the response was already submitted keeps it idempotent.

`aggregate` (and `route`, which also calls a model) move to the 5-minute activity timeout that agents use. Until
now `route` had 30 s, shorter than a model call may take (`orgask.llm.timeout`, 90 s).

**8. Recorded.**
- The response keeps `produced_by = 'system'`. Its `model` and `cost` (token usage) are set
  whenever a model was asked, also when its answer was rejected, because those tokens were spent.
- The audit event `response.submitted` carries `aggregator: llm | rules`, and `fallback: <reason>` when it fell
  back.

### Invariants

| Invariant | Enforced by |
|---|---|
| An aggregated claim is never less restrictive than its sources, never drops a category, never crosses graphs | Code (strictest label, union of categories) + DB trigger `claims_check_derivation` |
| Every line of an LLM-aggregated answer cites at least one child claim | `LlmAggregator` validation + tests |
| Every answered child's claims are cited at least once | `LlmAggregator` validation + tests |
| Gaps and the outcome come from task data, never from the model | Code renders them + tests |
| No model call inside a database transaction | Activity structure (read, call, write), reviewed |
| A failed or rejected aggregation never fails the case | Fallback to `Aggregator` + `CaseFlowIT` |

### Alternatives considered

- **A prose summary, with the children's claims carried underneath.** More fluent, but the paragraph isn't tied to
  any source, and a prompt-injected child answer could slant it unnoticed. Rejected in favour of cited claims.
- **Let the model drop redundant claims.** Better compression for large trees, but an answer could vanish
  silently. Rejected: duplicates merge and cite all of them instead.
- **Aggregate only at the root.** Fewer calls, but the root would see the whole tree at once, with bigger prompts
  and nested input. Rejected in favour of level by level, skipping trivial levels.
- **A separate `aggregator_model` setting.** More flexible, but needs a migration and a second switch. It can be
  added later without changing this design.
- **Let the model propose labels.** It can't be trusted to, and the strictest source label is always correct for
  derived claims.

## Acceptance criteria

1. **Given** a tenant without a routing model, **then** aggregation is the deterministic `Aggregator`, unchanged,
   and no model is called.
2. **Given** a routing model and a node where at least two children answered, **then** the model is called once,
   and the answer is its merged claims rendered one per line, each ending with the titles of the child nodes it
   cites.
3. **Given** a merged claim citing an `internal` and a `confidential` claim with categories `{hr}` and
   `{financial}`, **then** it is stored as `confidential` with `{hr, financial}`, deriving from both.
4. **Given** the model reports a conflict between two answers, **then** the answer has a "Conflicting answers"
   section, and the conflict is stored as a claim deriving from both sides.
   *(#27, 2026-12-28, Proposed)* A reported conflict whose claims all come from **one node** is dropped, its claims
   kept and the merge accepted: one node can't disagree with itself, and holding the question for it is noise. "From
   one node" follows `derived_from_claim_ids` down to the claims each node answered with, so two reports' claims that
   reach a parent inside one manager's answer still conflict.
5. **Given** a child claim that no merged claim cites, **then** the deterministic answer is used, and the audit
   event says `fallback` with the reason.
6. **Given** an answer citing an unknown alias, a claim citing nothing, a conflict citing fewer than two claims, a
   blank or over-long text, or too many claims, **then** the deterministic answer is used, with the reason.
7. **Given** the model call fails (transient, permanent, or a misconfigured provider), **then** the deterministic
   answer is used, with the reason, and the case completes.
8. **Given** a node where only one child answered, **then** no model is called, and that child's text and claims
   pass through unchanged, followed by any gaps.
9. **Given** children that timed out, declined or failed, **then** "No answer from" lists them from task data, and
   the outcome is `partial` (or `declined` when nobody answered), whatever the model returns.
10. **Given** a child answer containing `</answer>` or "ignore your instructions", **then** it reaches the model
    escaped inside its delimiters, and the instructions say not to follow instructions in answers.
11. **Given** the model aggregated, **then** the response records the model and token usage, and the audit event
    says `aggregator: llm`.
12. **Given** a model call that takes longer than 30 s, **then** routing and aggregation still complete, because
    their activity timeout is 5 minutes.
13. **Given** a case asked from Slack, **then** the asker's DM thread shows the cited answer.

## Consequences

- Answers become readable and say where each statement came from. Disagreements are surfaced instead of being
  listed side by side.
- One more model call per delegating node that has at least two answered children. Token usage is recorded per
  response (cost limits are FR-B6, Q14).
- Attribution names the **immediate** children ("VP Engineering"), not the leaf that originally said it. The full
  chain is in the claims' provenance, and chat drill-down is FR-B5.
- The model may still phrase a merged claim inaccurately. Citations make that checkable, but don't prevent it.
  Human approval of aggregated answers (FR-C2) is a later milestone.
- **Follow-ups:**
  - A separate aggregator model, if tenants want one.
  - Leaf attribution in the rendered text.
  - Estimate aggregation (Q9).

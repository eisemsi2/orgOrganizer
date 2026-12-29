# ADR-0024: Partial answers: agents answer what they can and report gaps

- **Status:** Accepted (2026-12-29)
- **Date:** 2026-12-15
- **Amends:** [ADR-0019](0019-llm-routing-and-agents.md) (agent answers), [ADR-0021](0021-llm-aggregation.md)
  (gaps), [ADR-0022](0022-aggregation-holds.md) (held answers), [ADR-0023](0023-hybrid-nodes-draft-and-approve.md)
  (drafts)

## Context

An agent answers all of a question or declines (ADR-0019). Asked *"Is the checkout UI ready for Friday's launch?"*,
an agent whose charter says the UI passed QA but not how the accessibility review went declines outright. Its
parent then reports "declined" and loses what the agent did know. On a hybrid node (ADR-0023), the holder gets no
draft at all. This happened twice while trying out the last two milestones.

Gaps also get lost as answers go up, because of two flaws in today's code:
1. **Gaps are only text.** `Aggregator.gaps()` writes a "No answer from:" paragraph into the answer. The LLM
   aggregator sends the model only the children's claims, so a grandchild's gap disappears at the next merge.
2. **"Partial" turns into "answered" one level up.** `ChildResult.answered()` counts a partial child as answered,
   so `Aggregator.kind()` calls the parent `answer` even though something below it is missing.

FR-B4 already asks aggregation to "report gaps".

## Decision

### 1. The agent answers what its charter supports and lists the rest as gaps

The agent's output schema gains `gaps: string[]`:
- **The charter covers everything:** `answered = true` with no gaps. The response is `kind = answer`, as today.
- **It covers part:** `answered = true`, with the covered part as the answer and claims, plus at least one gap.
  The response is `kind = partial`.
- **It covers nothing:** `answered = false`. The agent declines as today, and any gaps it lists are ignored.

**What a gap may say.** A gap restates a part of the *question* that the charter does not answer, for example
"the outcome of the accessibility review". The prompt forbids putting charter content in a gap. Code then enforces
limits: it strips each gap, drops blank ones, truncates each to 300 characters and keeps at most 10 per answer.

**Visibility.** Gaps have no label of their own. They're treated as INTERNAL: visible wherever the answer is, like
the question they restate. *(Decided 2026-12-15.)*

### 2. Gaps are structured data, stored with the response

There's a new column, `responses.gaps jsonb` (V12): a list of `{node, reason, text}`, where:
- `node` is the title of the node the gap is about;
- `reason` is one of `not_covered`, `declined`, `timed_out` or `failed` (later also `withheld`, ADR-0025, and
  `not_asked`, 3a);
- `text` is what wasn't covered, or why the node didn't answer. It may be empty for `timed_out` and `failed`. At most
  300 characters.

Database checks enforce two invariants:
- `kind = answer` ⇒ no gaps;
- `kind = partial` ⇒ at least one gap.

Partial rows from before V12 get one backfilled gap with reason `not_covered`, saying the gap predates structured
gaps. Their text still contains the old "No answer from:" paragraph.

### 3. Aggregation passes gaps up, computed by code

A parent's gaps are, in order:
1. every gap of every child, carried up unchanged (answered or declined);
2. one gap for each child that didn't answer, computed from task data, as ADR-0021 requires:
   - `declined`, with the reason truncated to 300 characters;
   - `timed_out`;
   - `failed`.

   *(Amended 2026-12-29, #54:)* a child that only passed the question on, and got nothing back, adds no gap of its
   own. Nobody there declined, and the gaps from below already say who didn't answer.

**The parent's kind:**
- `declined` when no child answered;
- otherwise `partial` when there's at least one gap;
- otherwise `answer`.

So a gap anywhere below makes every node above it partial, up to the case. *(Decided 2026-12-15.)*

The model never writes, merges or drops a gap. Both aggregators, rule-based and LLM, use the same code for this.
(The router names parts nobody was asked about, see 3a, but code accepts only words copied from the question.)

### 3a. A part of the question that nobody was asked about is a gap (*amendment, #48, accepted 2026-12-29*)

Gaps used to come only from nodes that were asked. When a question had two parts and the router passed on one, the
other vanished, and the answer looked complete.

- **The router says what it left out.** Its output gains `notAsked`: the parts of the question it asks no report about.
- **Only the asker's own words are shown.** Routers read their reports' charters, and a gap reaches the asker. So code
  finds the part in the question the *asker* wrote (ignoring case, spaces and punctuation) and shows that piece of it,
  never the model's text. Below the origin, the question a node gets was itself written by a router, so a part that is
  only in there, or in no question, becomes a gap without text.
- **"Nobody" must be true.** The whole question is no part, nor is a part that is in a chosen report's sub-question. When
  answers are merged, a part one child left out is dropped if another child was asked about it and didn't leave it out
  too. *Limit:* a part without text can't be compared, so it stays, even if another branch did answer it.
- **It becomes a gap** of the routing node, first in its list, with the new reason `not_asked` (V19), shown as "Nobody
  was asked about: …". It isn't `not_covered`, which would say that this node's holder or agent couldn't answer.
- **Stored** in `tasks.routing_decision.not_asked`, so a retry of the merge finds it.

**Measured** with the routing model on an org of 11 nodes: 33 ordinary questions, and 44 with two parts of which 12
have a part that belongs to nobody, in two rounds (2 and 3 runs per question). The ordinary questions were the same in
both.

| | Before | After |
|---|---|---|
| Parts that belong to nobody: lost without a note | 30 of 30 | 0 of 30 |
| Parts a node covers: that node was asked | 185 of 190 | 184 of 190 |
| Parts a node covers: not asked there, and no note | 5 of 190 | 3 of 190 |
| Ordinary questions with a note (all would be false) | 0 of 165 | 0 of 165 |
| Ordinary questions: the right node was asked | 165 of 165 | 165 of 165 |
| Ordinary questions: only the right node was asked | 103 of 165 | 131 of 165 |

**Alternative: the router lists every part with the reports it asks.** Tried in the first round only. It noted as many
(12 of 12), but on ordinary questions it missed the right node twice in 66 and asked only the right one in 50 of 66
(54 for the chosen design), and its answers are longer.

**Known limit: half a sentence can be listed.** 3 of the 33 notes were a condition of a question that was passed on ("that
we could show someone today"), all from one question. The case is then partial although the answer covers it. A sentence in
the prompt against this didn't help: half sentences still came, and ordinary questions got worse (the right node missed in
3 of 165, one false note). So it isn't used.

### 3b. Reports left out by the fan-out limit are a gap (*amendment 2026-12-29, #48, Proposed*)

A node asks at most 8 reports by default. "Who is on holiday next week?" at a node with 12 reports got the answers of 8 and
looked complete.

- **Rule:** when as many reports are chosen as the limit allows and the node may ask yet another one, its answer gets the
  gap `{node, not_covered, "has more reports than the 8 that one question may go to, so some were not asked"}`. Code
  writes the text.
- **No counts, and nothing about refusals.** "Asked 7 of its 12 reports, at most 8" would show that authorization refused
  one, and so that it exists. A report the node may not ask doesn't count as left out.
- **Why not only when more were chosen:** the routing model is told the limit and stops there. Asked four
  broad questions with 12 reports (3 runs each), it passed them on 10 times, always to exactly 8 reports, and mentioned the
  others only 2 times.
- **Accepted cost:** if exactly 8 of 12 really were enough, the answer is partial without need.
- **A report that authorization refuses is hidden from the asker** *(decided by the user 2026-12-29, Q20)*. Routers see only
  the reports a node may ask, so neither the routing reason, nor a model's wording, nor a gap can mention another one. The
  audit log lists the refused ones (`task.routed`, `refused`). If a report is taken away while a model decides, routing
  starts over, because the model's reason may be about that report. Until then the reason ended with "1 refused by
  authorization", which the asker could read over REST. Cases routed before this change keep that text.

### 3c. Not built: asking further reports when the first ones can't answer (*measured 2026-12-29, #48, Proposed*)

The idea: when no asked report covers a part, ask the node's other reports once. Simulated with the routing model on an org
of 11 nodes, 65 questions, 2 runs each. The limits were set before measuring: build it if it finds at least 2% of the
existing answers with today's charters, or 5% with a first version of them, as a new company would have.

| | Today's charters | First version |
|---|---|---|
| Existing answers the first try missed | 3 of 162 (1.9%) | 3 of 132 (2.3%) |
| Found by a second try | 3 (1.9%) | 2 (1.5%) |
| More people and agents asked | 11 on top of 193 | 27 on top of 238 |

So it would interrupt more people for few answers. In these cases the asker already sees that the asked node couldn't
answer. To be measured again when real companies use OrgAsk.

**All gaps are stored. Only 10 are shown.** *(Decided 2026-12-15.)* Gaps grow up the tree the way claims do.
- **Storage:** every gap is kept and passed up, so none is lost.
- **Display:** the rendered text lists the first 10 and ends with "and N more".

Re-summarizing at each level is the candidate fix for both claims and gaps, but it waits for the claim-growth
discussion.

### 4. The answer text no longer contains the gaps

`responses.answer` holds only the answer body. Each place that shows an answer adds the gaps section from the
structured gaps, using one renderer (`Gaps.render`):
- REST, where it's the `gaps` field;
- Slack's final answer and draft DM.

A review (ADR-0022) shows no gaps: the review DM and modal never show the answer text, only counts and claims, and
gaps go up whatever the reviewer decides. *(Narrowed from AC12 during unit 4, 2026-12-15.)*

```
Not covered:
- Frontend lead: the outcome of the accessibility review
- Backend on-call bot declined: the charter doesn't cover hiring
- Payments: no answer before the deadline
- and 3 more
```

Why the body only:
- **The alternative was to keep writing the section into the text.** Then a parent that quotes a child's text,
  as the rule aggregator and the single-answer pass-through do, would show the child's gaps twice: once in the quote
  and once in its own section.
- **One copy of the gaps, structured, avoids that.**

The "No answer from:" paragraph is replaced by this section.

### 5. Hybrid drafts and held answers keep their gaps

**Hybrid drafts.** A draft's gaps are stored on the draft row. *(Decided 2026-12-15.)*

| What happens | What goes up |
|---|---|
| The holder **approves** an L2 draft | `partial`, with the draft's gaps |
| An L2 draft is **released** at the deadline | `partial`, with its gaps and the "Not reviewed" note |
| The holder **edits**, or writes an answer from L1 notes | `answer`, with no gaps: they wrote it after seeing the gaps, and could have declined |

`DraftView` and the Slack draft DM show the gaps. The L1 notes show them too.

**Held answers (ADR-0022).** The gaps of the merged answer that was held stay attached to it:
- **approve, rewrite and release** keep them;
- **`withhold_all`** declines the node, as today, and its parent reports it as a `declined` gap.

### 6. Not part of this ADR

- **People listing gaps in their own answers.** A human answer is `answer` or `declined`.
- **The `gaps` hold condition** from ADR-0022.
- **Updating an answer when a late response arrives** (the rest of FR-B8).
- **Re-summarizing claims and gaps per level.** Parked for the claim-growth discussion.
- **Claims withheld by `withhold_held`.** They aren't recorded as gaps; the note says how many were withheld.

## Alternatives considered

| Alternative | Why not |
|---|---|
| Keep all-or-nothing and let the router ask a narrower sub-question | The router can't know what a charter lacks until the agent reads it. Narrower questions would also lose the parts the agent *can* answer. |
| Gaps as claims (a special claim type) | Claims are statements with labels, sources and derivation. A gap is a missing statement: it would need fake sources, and the LLM aggregator would merge or drop gaps like facts. |
| Gaps only in the answer text, as today | Lost at the next LLM merge (flaw 1) and shown twice when a child's text is quoted. |
| The agent labels each gap like a claim | Gaps restate the question, which everyone who sees the case can already see. Labels would add complexity for something mostly harmless (decided 2026-12-15). |
| The asker's outcome stays `answer` when every child replied | The case would say "answered" while missing a piece (decided 2026-12-15). |

## Consequences

- **Agents are useful more often.** A partly covered question gets the facts the agent has, plus a precise list of
  what's missing, so the asker knows whom to ask next.
- **Gaps survive every level and every aggregator.** This fixes both flaws in the Context.
- **More cases end `partially_answered`.** That's honest, but a deep tree with one missing leaf now reports partial
  at the top. The rendered list says exactly what is missing.
- **API change:** `answer` in the REST case view no longer contains the gaps paragraph. Clients render `gaps`.
- **Gaps grow with the tree.** All are stored, but only 10 are shown. The real fix waits for the claim-growth design.
- **A model can still put charter content in a gap,** despite the prompt. That risk is accepted: gaps are truncated,
  shown only where the answer is shown, and decline reasons already go up today.

## Acceptance criteria

Agent:
1. **Given** an agent whose charter covers part of a question, **when** it answers, **then** the response is
   `kind = partial`, with the covered part as the answer and claims, and its gaps stored as
   `{node, reason: not_covered, text}`.
2. **Given** a charter that covers everything, **then** the response is `kind = answer` with no gaps. **Given** a
   charter that covers nothing, **then** the task is declined as today, and gaps the model listed are ignored.
3. **Given** gaps that are blank, longer than 300 characters or more than 10, **then** blank ones are dropped, long
   ones truncated and only the first 10 kept. **Given** an answer with gaps but no answer text, **then** it is
   treated as invalid output (declined, as today).

Aggregation:
4. **Given** children where one answered partly, one declined and one timed out, **then** the parent's gaps are the
   partial child's gaps, then a `declined` gap with the reason and a `timed_out` gap, and the parent is `partial`.
   This holds for the rule-based and the LLM aggregator alike.
5. **Given** a gap two levels down, **then** it appears in the root's gaps and the case is `partially_answered`,
   also when the middle node merged with the LLM aggregator.
6. **Given** every child answered with no gaps, **then** the parent is `answer` with no gaps. **Given** nobody
   answered, **then** the parent is `declined`, and its gaps list the children that were asked themselves, not those
   that only passed the question on (#54).
7. **Given** 13 gaps, **then** the rendered section lists 10 and ends with "and 3 more". The answer text itself has
   no gaps paragraph.

Hybrid:
8. **Given** a hybrid node at L2 whose agent answers partly, **then** the holder gets `approve_draft`, and the draft
   view shows the gaps. **When** they approve, **then** `partial` goes up with the draft's gaps.
9. **When** the holder edits that draft, or writes an answer from L1 notes, **then** `answer` goes up with no gaps.
10. **Given** nobody approves a partial L2 draft before the deadline, **then** it is released as `partial` with its
    gaps and the "Not reviewed" note.

Holds:
11. **Given** a held merged answer with gaps, **when** it is approved, rewritten or released, **then** its gaps go
    up with it. **Given** `withhold_all`, **then** the parent reports the node as a `declined` gap.

Views:
12. **Given** a partially answered case, **then** `GET /api/v0/cases/{id}` returns `gaps` as a list of
    `{node, reason, text}`, and the draft view shows the draft's gaps. Slack's final answer and draft DM show the
    rendered gaps section.

Database:
13. **Given** V12, **then**:
    - an `answer` row with gaps is rejected;
    - a `partial` row without gaps is rejected;
    - a gap with an unknown reason, a missing field or text over 300 characters is rejected;
    - partial rows from before V12 are backfilled.

Parts nobody was asked about (#48):
14. **Given** a router that lists a part copied from the question in `notAsked`, **then** the decision keeps it.
    **Given** a part that isn't in the asker's question, also one copied from a router's sub-question, **then** its text
    is dropped but the part still counts. **Given** the whole question, a blank or repeated part, or one that a chosen
    report is asked about, **then** it is ignored.
15. **Given** such a part and answers to the rest, **then** the node's answer is `partial`, its first gap is
    `{node, reason: not_asked, text: the part}`, and it reaches the asker from any level.
16. **Given** nobody answered the rest either, **then** the answer stays `declined` and the gap is still listed.
17. **Given** a router that lists nothing, or the rules, **then** nothing changes.
18. **Given** two children asked the same two-part question that each leave out what the other answers, **then** neither
    part is a gap. **Given** both leave out the same part, **then** it is listed once.

Reports left out by the limit (#48):
19. **Given** a node with more reports than the fan-out limit, **when** as many are chosen as the limit allows, **then**
    its answer is `partial` with one `not_covered` gap that says so. **Given** fewer are chosen, or the only reports left
    are ones it may not ask, **then** there is no such gap.

Reports the node may not ask (Q20):
20. **Given** a report the node may not ask, **when** the node routes, **then** neither the router nor the asker gets its
    title, id or charter, the reason doesn't mention it, and the audit log names it. **Given** a report is taken away while
    a model decides, **then** routing starts over without it.

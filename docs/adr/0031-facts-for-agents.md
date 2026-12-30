# ADR-0031: A person answers what an agent can't, once, in its charter

- **Status:** Accepted (2026-12-30). Decided by the user on 2026-12-28 (#47): what's missing is asked for and not made up, everything in a
  charter comes from a person, and nothing is saved without a yes.
- **Date:** 2026-12-30

## Context
An agent at the bottom of the org knows only its charter. The review (ADR-0028) finds test questions that reach such an agent and
that its charter can't answer. In a new org that's the most frequent finding: in every run of the guide with the clinic, routing
was at 100% and half of the agents' questions had no answer. The command then said "Add the facts to `knows`" and left it to the
person to open the file and find the right place. No model can help here, because only the company knows the answer.

## Decision

**1. The same command asks.** After the review and its changes (ADR-0029), `charters.sh` shows each question that no agent could
answer. The person types the answer in one line. Enter leaves a question open.

**2. The question is written down with the answer.** Word for word, under `knows` of that agent, below "As of 30 December 2026:".
Answers from the same day share the date. "Only in the lab" says nothing without "Do I have to wear gloves while cleaning?".

**3. No model writes anything.** The question comes from the review and the person has seen it. The answer is theirs. Putting the
two into one nice sentence would need a model, and then a check that it added nothing.

**4. It's checked before it's saved.** The new charter gets the same question twice, with the review's own check. If one of the two
says no, as for "it depends", the question is listed. The answer is offered anyway, because the person may know why they wrote it.

**5. Nothing is written until the person says yes,** as in ADR-0030: the old file stays next to the new one, changes made to the file
in the meantime aren't overwritten, and the answers survive a provider that fails.

**6. It warns once.** An agent tells what it knows to everyone who may ask it, and the charter goes to the model provider. So the
command says: write nothing confidential.

## What was measured
With `muse-ember-1.1`, on 2026-12-30:

| | The charter answers its question |
|---|---|
| only the answer is written down | 22 of 40 |
| question and answer | 40 of 40 |

Ten short answers such as "Yes, call 4711" or "Only in the lab", four times each, alone and with all ten in one charter: the same
result both times.

- **Routing isn't disturbed.** The clinic with and without ten such answers, some of them naming other positions, reviewed four times
  each with new questions: 100% reached the right position and nobody else, in all eight reviews.
- **New questions profit too.** The share of the agents' questions with an answer in the charter went from 50% to 88–100%. The ten
  answers were written with the clinic's usual questions in mind, so a real org will gain less.
- **What says nothing is noticed.** "I don't know" and "it depends" never counted as an answer (0 of 48), "no idea" in 3 of 24. A
  referral depends on the question: "ask Ben" counted in 4 of 24, mostly for "Can you help when a printer stops working?", and
  "call the office" in 15 of 24.
- **Cost:** less than 0.1 cents for two answers.

This is one small org and one model.

## Consequences
- A charter grows with every round. Nobody has measured where long charters start to hurt the routing.
- "Good question, we should decide that" counts as an answer, because "not decided" is one (ADR-0028).
- The test questions are made up. If nobody would ask one of them, press Enter.
- If a change picked in the same run moves a topic to somebody else, its question is still asked for the old position.
- Two charters can now contradict each other in facts. The next review looks for that.

## Alternatives
- **Only the answer:** see the measurement.
- **A model that turns both into a sentence:** nicer to read, but it can change a number, and somebody has to notice.
- **Asking the agent's holder or a colleague in Slack:** the right way once OrgAsk runs, and a different feature. This command works
  before anybody is invited.

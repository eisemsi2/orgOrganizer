# ADR-0028: The charter review asks the real router, and nobody else

- **Status:** Accepted (2026-12-29). Decided by the user on 2026-12-28: it's a command, our own test suite instead of a product
  such as Braintrust, and it has to be in before any launch.
- **Date:** 2026-12-29

## Context
Routing knows a position only by its charter. If two charters overlap, both positions get the question. If one is vague, the
wrong position gets it, or nobody. Today a company learns that from bad answers (#46). It's for the person who sets up OrgAsk,
before anyone in the company asks something.

## Decision

**1. It works like a real question, without asking anyone.** A model writes up to three questions from each charter. The
product's own router then sends each one down from the top, with the same prompt, limits and checks. Where it would go is
compared with whom it was written for.

**2. It can't ask anyone, by construction.** `orchestration.charters` may not use the database, Temporal, permissions, notifiers
or agents. ArchUnit checks that. It lives in `orchestration` because the router does. `org-setup` stays free of models, and
the app hands the org file over.

**3. It's a command next to the org file,** `./deploy/charters.sh org.yaml`. It needs the file and the model's key, not a running
OrgAsk. It says where the charters go and what it will roughly cost, and asks first. It only reports; it changes nothing.

**4. One run is never enough.** The same question goes to different positions from run to run. Every question is routed twice.
If a run wasn't as it should be, it's routed three more times. Only what happens in most runs becomes a finding.

**5. What it finds:**

| Finding | How |
|---|---|
| Who should answer? | A question goes to somebody else, too or instead. One finding for the same group of positions |
| Topic not named | A question gets stuck. It names the charter where that happened, often a manager's: whoever routes sees only the next level |
| Too thin | The charter names nothing to ask about. Not for managers: theirs may name only what the reports answer |
| Different facts | Two charters can't both be true. Both are quoted, and a quote that isn't in the charter is dropped |
| Agent can't answer | The question reaches an agent whose charter lacks the answer. People aren't checked: they know more than their charter |
| Kept by a manager | A manager answers what a position below should. "Leaves to others" would be wrong advice here: the question would no longer get that far |
| Nobody there | Nobody holds the position and no agent answers, so a real question gets no answer. Not about the charter |
| Too deep | Below the four levels that a question is passed down |

**6. What isn't a finding.** A question for a manager may go to their reports. A question that needs several positions is set
aside, but only if the model says so twice, because that hides a finding.

**7. The top position isn't tested,** because that's where questions start. Its holder counts as the one who asks. Everyone else
can be asked, even if one person holds several positions: the review is about charters, not people.

**8. A failing provider stops the review.** A real question falls back to asking every report. Here that would look like
overlapping charters. If the provider only can't keep up (a rate limit, or a small model server of your own), the review halves
the number of calls at once and tries again, for a bit more than a minute.

**9. It stops at three times the estimated calls and shows what it knows so far.** The most confusing orgs need the most calls,
and they need the result most. If a single check gets no usable answer, only that check is missing. The output names both. The price is shown only for the model we know (Muse Ember 1.1, list price of
December 2026: $0.07 per million tokens in, $0.35 out). For others it shows tokens.

**10. Charters are data.** They're escaped and marked as such in every prompt. The model's answers are only text for a person,
or a yes or no.

## What the first runs showed
With Muse Ember 1.1 on 2026-12-29:

- **A made-up org with five planted problems** (two positions for refunds, a manager who doesn't mention an outage topic, "Owns
  several topics.", 14 against 30 days, an agent without facts): all five found in four of four runs.
- **The example org:** nothing to look at in one run, and one overlap in another: "Can you look over the new version of our
  online app before it goes live?" also went to Backend on-call. The second run went through `charters.sh` with real Docker.
- **OrgAsk's own ten positions,** already reworded several times: 100% reached the right one, 83% nobody else. An older suite
  that we use for them measured 97% and 78% on other questions.
- **The advice for a manager who keeps questions:** in a small org, the accountant's questions reached the accountant in 0% of
  the runs. With "invoices (Accountant)" in the manager's charter it was 100%. With "leaves to others: invoices" it stayed 0%,
  and they got stuck one level higher.
- **The check for questions that need several positions** was right in 36 of 36 tries, on 12 questions.
- **After fixing the guide's org,** the first four problems were gone in all eight runs. Two to four other points remained each
  time: a vague topic, a topic nobody has, and agents that know three facts but not every answer. So zero isn't the goal, and
  a person decides what is worth changing.
- **Cost and time:** 1.2 to 1.3 cents for 4 positions, 1.8 to 2.9 for 5 to 7, 6.4 for 10 with long charters. 23 to 50 seconds.

These are small orgs, so they show that it works, not how often it's wrong.

## Consequences
- Every review writes new questions, so its percentages can't be compared with the last ones. The output says so. Comparing an
  edit with what was there before needs the same questions, which is how suggested edits are tested
  ([ADR-0029](0029-charter-suggestions.md)).
- The review reads the org file only. An org that was changed in the database, or set up without a file, isn't covered yet.
- Private graphs aren't in the org file, so they are never sent.
- Charters go to the company's model provider, as they do with every real question.

## Alternatives
- **Asking a model to read all charters and list the overlaps:** cheaper, but it reports what looks similar, not where questions
  go. We use it only for facts, where the quotes can be checked.
- **A copy of the router's prompt** in a separate tool, as our own first suite does: it has to be kept equal by hand.
- **Braintrust, Langfuse, promptfoo:** compared in #46. None can walk an org with our router.

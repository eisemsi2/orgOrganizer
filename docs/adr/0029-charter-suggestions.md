# ADR-0029: Suggested charter changes are tested before a person picks them

- **Status:** Accepted (2026-12-30). Decided by the user: every change is tested and has numbers, small edits instead of rewritten
  charters, a person sees every change (2026-12-28), and the command writes what the person picks into the org file (2026-12-29).
- **Date:** 2026-12-29

## Context
The charter review (ADR-0028) says "Billing or Support: who should answer?", and leaves the wording to the person who sets up
OrgAsk. That is the hard part: the wrong words make it worse. "Leaves to others: invoices" in a manager's charter cut the
accountant off completely. So OrgAsk should suggest the change and prove that it works (#46).

## Decision

**1. The same command goes on after the review.** For what the review found, a model suggests changes. Each one is tested, and
the person picks: all, some, or none. The price for both parts is shown before anything is sent.

**2. Only what wording can fix.** That is: several positions get the same question, a topic isn't named, or a manager keeps
what a position below answers. Missing facts, contradicting facts and vague charters stay with the person, because a model would
have to make something up.

**3. A suggestion is a decision with small edits.** It names a topic and who answers it, such as "refunds: Billing answers". Its
edits take out or add a few words in `answers` or `leaves to others`. The code refuses a suggestion that:
- takes out words that aren't there exactly once, or adds more than a line
- changes `knows`, so no fact gets lost, or a position that has nothing to do with the finding
- changes the position at the top, because questions start there and nobody chooses it by its charter
- leaves a topic "to others" at a manager, although a position below answers it

**4. It's tested on questions that the model behind the suggestion never saw.**

| Questions | Why |
|---|---|
| Six new ones about the topic | Do they now reach the right position, and only that one? |
| Three new ones for every changed position, about everything it keeps | Did it lose something by accident? |
| The review's other questions, if a changed charter is on their way | Did somebody else's question get worse? |

Every question is routed twice before and twice after the change. A router call that is the same before and after isn't
repeated: its answer counts for both. That saves money, and chance can't look like an effect there.

**5. Better, worse or can't tell.**
- **Worse:** a question that always reached its position never does after the change, also not when it's asked five more times.
  Or an agent's charter lost an answer in the same way. Or the questions got worse on average, beyond chance.
- **Better:** not worse, and the questions about the topic improved beyond chance.
- **Can't tell:** everything else.

"Beyond chance" is a bootstrap over at least four questions (4,000 draws). "Worse" needs 97.5% of the draws, "better" 99.5%: wrong
praise is the bigger mistake. If the limit comes first, or questions are missing, a change is never called better. Every question
that got worse is named, even if the change is better on the whole.

A decision takes its questions along. If returns now belong to Billing, a question about returns that Support used to get isn't
lost. The model has to say twice that such a question is about the topic, and it's shown as "Now goes to Billing, as this change
says".

**6. What isn't offered.** A worse change, one that improved none of the questions about its topic, and one that wasn't tested
because the limit came first. They are shown with the reason. All others are also tested together, because two good changes can
disturb each other. If two of them change the same words, the better one goes first and the other one says that it can't be
combined.

**7. Only what the person picks goes into the file.** Comments, order and layout stay: only the changed values are replaced. The
result is read again, and if it differs from the old org in anything but the picked changes, nothing is written. The old file is
kept next to it. Loading the file into OrgAsk stays a separate step (`org.sh`).

**8. The limits.** At most five suggestions per run, for the findings with the most questions. Three times the estimated calls,
as in the review.

## What the first runs showed

With `muse-ember-1.1`, on 2026-12-29:

- **A fresh review sees the improvement as well.** All five changes for the guide's org went into its file. Three reviews before
  and three after, each with new questions: 86% → 99% reached the right position, and 76% → 96% reached nobody else.
- **The suggestions follow the rules:** 24 of 25 with medium effort, 53 of 53 with high effort, which needs almost twice as long. With
  low effort only 15 of 25, because it kept changing the top. So it's medium, and the top is no longer among the choices.
- **It does find harm.** One change for broken machines cost Support the question "Who do I tell when a coffee machine is
  broken?" and wasn't offered.
- **How often chance looks like an effect** (simulated, because real runs would be too few): with the same routing before and
  after, "better" comes out in about 2% of the cases, and "worse" in about 5%. A real change from 10% to 90% is seen in 97%, one
  from 30% to 80% in 62%, and one from 40% to 70% in 26%. So "can't tell" often means "a small effect".
- **On OrgAsk's own ten positions,** with long charters in prose, it's less impressive: of four changes one was better (33% → 75%)
  and three couldn't be told apart from chance, one of them without any effect. That one led to the rule in 6.
- **Cost and time:** 8 to 26 cents and 1.5 to 3.5 minutes with two to five changes, 38 cents for our own org. A change costs 3 to 5
  cents in a small org and 8 in ours. An org with nothing to suggest costs as much as the review alone.

These are three small orgs and one model.

## Consequences
- The model picks the owner that fits the charters best. A person who wants another one says no and changes the file. *Since
  [ADR-0032](0032-who-answers.md), the person decides first, if several charters name the topic or none does.*
- If someone picks only some of the changes, that combination wasn't tested. The output says so.
- `Charter`, with its three parts, moves to `platform-core`: the org file and the review need the same one.

## Alternatives
- **One prompt per change ("use it? y/N"):** the container gets the org file on standard input, so it can't ask in between.
  Mounting the file instead fails when Docker doesn't share its folder, as we saw with Colima.
- **Rewriting whole charters:** tried in #46. It ran into limits and is hard to check.
- **Testing with the review's own questions only:** the model that suggests the change has seen them. In #46 one edit copied a
  phrase from a test question.

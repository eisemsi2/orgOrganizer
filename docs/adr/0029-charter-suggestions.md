# ADR-0029: Suggested charter changes are tested before a person picks them

- **Status:** Proposed. Decided by the user: every change is tested and has numbers, small edits instead of rewritten charters,
  a person sees every change (2026-12-28), and the command writes what the person picks into the org file (2026-12-29).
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

"Beyond chance" is a bootstrap over the questions (4,000 draws, 95%). Every question that got worse is named, even if the change
is better on the whole.

**6. A worse change isn't offered.** It's shown with the question it would lose. All others are also tested together, because two
good changes can disturb each other.

**7. Only what the person picks goes into the file.** Comments, order and layout stay: only the changed values are replaced. The
result is read again, and if it differs from the old org in anything but the picked changes, nothing is written. The old file is
kept next to it. Loading the file into OrgAsk stays a separate step (`org.sh`).

**8. The limits.** At most five suggestions per run, for the findings with the most questions. Three times the estimated calls,
as in the review.

## Consequences
- The model picks the owner that fits the charters best. A person who wants another one says no and changes the file. Choosing
  between owners comes with the charter assistant (#47).
- If someone picks only some of the changes, that combination wasn't tested. The output says so.
- `Charter`, with its three parts, moves to `platform-core`: the org file and the review need the same one.

## Alternatives
- **One prompt per change ("use it? y/N"):** the container gets the org file on standard input, so it can't ask in between.
  Mounting the file instead fails when Docker doesn't share its folder, as we saw with Colima.
- **Rewriting whole charters:** tried in #46. It ran into limits and is hard to check.
- **Testing with the review's own questions only:** the model that suggests the change has seen them. In #46 one edit copied a
  phrase from a test question.

# ADR-0037: What you edit by hand is tested, too

- **Status:** Proposed. The user decided on 2026-12-28 (#51) that an edit by hand becomes a change of its own and is tested. How it's tested is proposed
  here. Changes [ADR-0034](0034-charter-history.md), 4 and 7.
- **Date:** 2027-01-01

## Context
Every change that the assistant suggests is tested before anyone can pick it ([ADR-0029](0029-charter-suggestions.md)). What a person writes into `org.yaml` isn't.
The review afterwards says how things are now, but not whether they were better before.

**Example.** Support answers "returns, refunds, machines". Tom takes out "refunds", because Billing answers those. By accident he takes out "returns" as well. The
next review finds nothing wrong: it writes its questions from the charters, and no charter names returns any more. Only the old charter knows that there
was a question somebody used to answer.

## Decision

**1. `charters.sh` tests your edits in the same run, right after the review.** Before you say yes, it names the positions that you edited and what the test costs
on top. `org.sh` doesn't test, because it needs no model.

**2. It compares the charters now with those from before your edits, on the same questions.** "Before" is the last change that isn't an untested edit by
hand. So if you edited and loaded the file three times, all three are tested together. The result says "since change 4", and is kept with the newest of them.

**3. The questions come from what you changed.** For each edited position the model gets both charters and writes up to six questions about what only the
new one says, and up to six about what only the old one says. The second kind finds the lost returns. All questions of the review that pass an edited
charter are asked with the old charters as well, so a position that you didn't edit can't lose its questions unnoticed.

**4. A question from an old charter belongs to whoever the charters name now.** Refunds used to be Support's, and now they're Billing's. That's what Tom wanted, so a
question about refunds that now goes to Billing isn't lost. It counts for Billing from then on, before and after. The model has to say twice that by the
charters now only Billing answers it. It's shown as "Now goes to Billing, as your edits say". A question that nobody's charter names any more stays with
the old position, and so it counts as lost.

**5. Better, worse or can't tell, as in ADR-0029.** What you wrote is what the edit is for, so those are the questions that can make it better. There is one
addition: if an agent's charter now has answers that it didn't have before, that counts as better as well. Facts are what people most often add by hand.

**6. It warns, and you decide.** If something got worse, it names the questions and says which `restore` brings the old charters back. It never changes anything
by itself. Perhaps you meant it: the company doesn't take returns any more.

**7. The old charters of the edited positions go to your model provider for this.** Until now they never did. It says so before you say yes. If one of them has
something that the provider must not see, erase it first ([ADR-0036](0036-erasing-what-a-charter-says.md)). What was erased is never sent, and such a position isn't compared.

**8. Not compared:**
- a position without a charter before, such as a new or a renamed one. There is nothing to compare with. The review covers it.
- the org itself: who reports to whom, who answers, and where an agent answers. Both sides use the file as it is now, so only charters make a difference.

## Consequences
- If you edit and also let it write first charters in the same run, your edits are still tested. The new charters count on both sides.

## Alternatives
- **Test before the review:** the answer would come sooner, but the review's questions couldn't be used twice, and that's a good part of them.
- **Count every question that leaves its old position as lost:** simple, but then moving a topic on purpose would always be "worse", and soon nobody would read it.
- **Ask the person what each edit was for:** then we'd know for sure whether a topic should move. But the charters say it already, and it would be a question for
  every edit.
- **A separate command:** nobody would think of it. The moment to test an edit is the next review.

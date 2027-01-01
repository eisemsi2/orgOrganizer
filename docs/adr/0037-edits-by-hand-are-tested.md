# ADR-0037: What you edit by hand is tested, too

- **Status:** Proposed. The user decided on 2026-12-28 (#51) that an edit by hand becomes a change of its own and is tested. How it's tested is proposed
  here. Changes [ADR-0034](0034-charter-history.md), 4 and 7.
- **Date:** 2027-01-01

## Context
Every change that the assistant suggests is tested before anyone can pick it ([ADR-0029](0029-charter-suggestions.md)). What a person writes into `org.yaml` isn't.
The review afterwards says how things are now, but not whether they were better before.

**Example.** The Office answers "orders, delivery times, invoices". Somebody tidies up, and "orders" goes missing. The next review says 100%: it writes its
questions from the charters, and none of them names orders any more. Only the old charter knows that there was a question somebody used to answer.

## Decision

**1. `charters.sh` tests your edits in the same run, right after the review.** Before you say yes, it names the positions that you edited and what the test costs
on top. `org.sh` doesn't test, because it needs no model.

**2. It compares the charters now with those from before your edits, on the same questions.** If you edited and loaded the file three times without a test, all
three are tested together. The result says "since change 4", and is kept with the newest of them.

**3. The questions come from what you changed.** For each edited position the model gets both charters and writes six questions about what only the
new one says, and six about what only the old one says. The second kind finds the lost orders. If it's the same in other words, it writes none. All questions of the
review are asked with the old charters as well.

**4. Only questions that have to do with your edit count.** An edited position is responsible for it, leads the one that is, or gets it before or after. Every
new word in a prompt can send a question that is a close call somewhere else. In a trial, the Office got "parking spaces", and a question about a broken machine
took another way. That says nothing about parking.

**5. A question from an old charter belongs to whoever the charters name now.** Say refunds move from Support to Billing. A question about refunds that now goes to
Billing isn't lost. It counts for Billing, before and after, and is shown as "Now goes to Billing, as the charters say". The model decides whether
Billing's charter names it, by two of three answers. If it can't say, the question is left out. If both are agents, Billing's charter needs the answer that
Support's had. Otherwise the facts got lost on the way, and that is worse. A question that nobody's charter names any more stays with the old position, and so it counts as lost.
So does one that gets stuck with a manager above: a manager's charter names what those below answer.

**6. What another charter claims as well doesn't make your edit better.** Say you give refunds to Support, and Billing still has them. Of course more of those
questions reach Support now. But you've made an overlap. It says "Billing answers this as well, by its charter".

**7. Better, worse or can't tell, as in ADR-0029,** with two differences. An edit by hand is only better if more of its questions go to the right position *and
nobody else*. And it's better if an agent's charter has answers that it didn't have before, because facts are what people often add by hand.

**8. It warns, and you decide.** It names what got worse and prints the command that brings the old charters back. It never changes anything by itself.
Perhaps you meant it: the bakery takes no more orders. Each edit is tested once, and the warning comes once, even if the run stops right after it.
If a part of the test is missing, for example because the model gave no usable answer, only "worse" is kept. Otherwise the next run tests the edit again.

**9. The old charters of the edited positions go to your model provider for this.** Until now they never did. It says so before you say yes. If one of them has
something that the provider must not see, erase it first ([ADR-0036](0036-erasing-what-a-charter-says.md)). What was erased is never sent, and such a position isn't compared.

**10. Not compared:**
- a position without a charter before, such as a new or a renamed one. There is nothing to compare with. The review covers it.
- a position whose charter you took out, so that the assistant writes a new one. When you say yes, there is no charter that it could name, so the old one isn't sent.
- the top: it asks, so its charter decides nothing.
- the org itself: who reports to whom, who answers, and where an agent answers. Both sides use the file as it is now, so only charters make a difference.

## What the first runs showed

With `muse-ember-1.1`, on 2027-01-01. A made-up company with nine positions, a bakery with three, and our own with eleven, which has long charters. 75 runs, the last six after the code review:

| Edit | Result |
|---|---|
| a topic taken out by accident | worse, 12 of 12 |
| a fact taken out of an agent's charter | worse, 4 of 4 |
| facts added to an agent's charter | better, 3 of 4 |
| a topic moved to another position | better, 6 of 6 |
| an overlap resolved | better, 2 of 3 |
| an overlap made | can't tell, 8 of 8, and since 6 it names the other position every time (7) |
| no real change: the same in other words, or a topic that nobody else had | can't tell, 14 of 14 |
| a charter made vaguer | can't tell, 5 of 5 |
| a manager no longer names a topic of those below | worse once, can't tell 4 times |

- **The two that are missing said "can't tell".** Both were from the first round, when the model still wrote fewer questions about an edit than now.
- **Two points above come from wrong results.** Before 4, no real change came out as worse once in six runs. Before two of three answers decided in 5, the topic that
  moved came out as worse twice in five.
- **The last row is often harmless:** the router finds the way by the other charters. "Can't tell" can be right there.
- **Three real edits of our own charters:** better twice, can't tell once. In that one it named two questions that had got worse.
- **Cost:** 1 to 4 cents on top of the review for one or two positions, 10 to 16 for three with long charters. With the review it took about a minute, and
  around two with long charters.

These are few runs, three small orgs and one model.

## Consequences
- If you edit and also let it write first charters in the same run, your edits are still tested. The new charters count on both sides.
- If the test fails, for example without a network, the review's numbers are kept, and the next run tests the edits.
- Point 4 would help the test of suggestions, too. It isn't changed there, because its error rates were measured without it.

## Alternatives
- **Test before the review:** the answer would come sooner, but the review's questions couldn't be used twice.
- **Count every question that leaves its old position as lost:** simple, but then moving a topic on purpose would always be "worse", and soon nobody would read it.
- **Ask the person what each edit was for:** then we'd know for sure whether a topic should move. But the charters say it already, and it would be a question for
  every edit.
- **A separate command:** nobody would think of it. The moment to test an edit is the next review.

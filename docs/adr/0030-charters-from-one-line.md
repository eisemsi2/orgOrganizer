# ADR-0030: One line per position becomes its charter

- **Status:** Accepted (2026-12-30). Decided by the user on 2026-12-28: an assistant is the main way to set up an org, it takes one line per
  position instead of an interview, a charter has three parts, and people decide who answers instead of approving wording.
- **Date:** 2026-12-30

## Context
Most people have never written a charter, but they know what others come to them for. The review (ADR-0028) and its suggestions
(ADR-0029) need charters to start from. Until now, a file without them was refused.

The hard part isn't the own line, it's the charters above. Whoever passes a question on sees only the charters directly below. If
the head of a team doesn't name what the team answers, its questions never get there.

## Decision

**1. The same command asks.** If positions in the org file have no `answers`, `charters.sh` asks one question for each: what do
people come to it for? An empty answer is fine: the position stays without a charter, and the file can't be loaded yet.

**2. A model sorts the line, word for word.** It copies topics into `answers`, what others do into `leaves to others`, and facts
into `knows`. The code checks that every piece really is in the line. If one isn't, it asks once more, and then the whole line
becomes `answers`, as the person wrote it. So nothing is made up, also not by a line that gives the model instructions. A line that
only has facts, or only says what others do, is kept in those parts. The position still counts as one without a charter.

**3. Code writes the rest of a manager's charter.** Every manager names each topic of everybody below, with who answers it, such as
"outages (Backend on-call)". A manager that already has a charter gets the topics of the new positions that it doesn't name yet.
The position at the top doesn't, because nobody chooses it by its charter.

**4. A topic isn't left "to others" above its owner.** "Invoices go to Billing", said about Billing's own manager, becomes
"invoices (Billing)" in `answers`. In `leaves to others` it would cut Billing off (ADR-0029). If a manager leaves a topic to
somebody else, although a position below answers it, code doesn't decide who is right. It keeps what was said and points it out.

**5. Facts get a date.** `knows` starts with "As of 30 December 2026:". "This week it's Alice" is no use without one.

**6. What didn't fit is shown.** A part of the line that is in none of the three is named, so that nothing gets lost silently. A part
is what stands between commas, full stops or a word such as "and".

**7. Nothing is written until the person says yes.** They see every charter and every change first. The old file stays next to the
new one. If somebody has changed the file in the meantime, it's drafted again with the new file. After that, the review goes on as before, with the new charters.

This differs from #47, which wants the tests before anything is saved. First charters are saved before their test, because a file
without them is of no use, there is nothing to compare them with, and the lines would be lost if the provider fails during the
review. Nobody is asked by an untested charter: OrgAsk only knows it after `org.sh`. Changes to charters are still tested first.

**8. If the provider fails, the lines aren't lost.** The command keeps them and offers to try again.

## What we measured

With `muse-ember-1.1` on 2026-12-30: three made-up companies with 9 to 12 positions, lines from two words to four sentences, 43
questions written by hand before any charter, each asked four times.

| `answers` contains | Right position asked | Nobody else asked |
|---|---|---|
| only the person's line | 83% | 77% |
| also every topic below, split at commas | 100% | 98% |
| also every line below, as it is | 99% | 99% |
| also every topic below, after sorting | 99% | 99% |

- **Naming what's below does the work.** Code can do that.
- **Sorting doesn't change where questions go.** It's there for the three parts. Without it, facts are copied into the charters of
  all managers above, where they get old and contradict each other.
- **It sorted all 29 lines correctly,** with low effort and for 0.3 cents, except that one "not salaries" kept its "not". The prompt
  has a rule for that now. It also worked with four lines in German, and in three repetitions with 8 lines only the length of
  three topics differed.
- **From nothing to a tested org:** the clinic with nine positions took nine answers, 25 seconds and 1.9 cents. In the review
  that followed, all 19 questions reached the right position and nobody else. What it still found were facts that two agents lack.

These are made-up companies, one model, and lines by the same author. The numbers show that a manager's charter matters, not how
good real ones will be.

## Consequences
- The charter of a manager over many positions gets long, and every routing decision at that level pays for it. With hundreds of
  positions below one manager it would need another way.
- An org with a single position can't use it: `charters.sh` stops, because there is nothing to review.
- "And" is known in English, German, French and Spanish. In other languages a lost topic is only noticed between commas.
- If the charter of a report changes later, nothing changes above it. The review finds that as "doesn't name these topics".
- Still open in #47: choosing between owners, adding facts that an agent lacks, an org file from a pasted list, documents, and
  asking where one question goes.

## Alternatives
- **A model writes the whole charter:** it reads better, but somebody has to check for every sentence whether it's true. Nobody has
  to with their own words.
- **Writing the lines into the file as they are when the provider fails:** tried. "I don't do holidays" then stood in the manager's
  charter as a topic. Nothing would sort it later, because the position has a charter.
- **No model at all:** simpler, and routing is as good. But then one person's facts stand in several charters.
- **An interview of five minutes per position** (the first version of FR-A4): the user decided for one line.
- **Asking for the lines before the consent:** whoever then says no has typed for nothing.

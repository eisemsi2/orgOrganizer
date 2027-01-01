# ADR-0036: What an old charter says can be erased

- **Status:** Proposed. The user decided on 2027-01-01 that there is a command that empties the text and notes it in the audit log (Q21). How it finds the
  text, and what else it empties, is proposed here. Changes [ADR-0035](0035-charter-versions-in-the-database.md), 3 and 4. First part of FR-H4.
- **Date:** 2027-01-01

## Context
Since ADR-0035, a stored charter never changes. That's good when somebody wants to know why a question went wrong last month. It's bad when a charter says
something that must not be kept.

**Example.** Tom writes into the Support charter: "At night, ring Ida at 0151 234." Ida doesn't want her private number there. Tom takes it out and loads the
file, so nobody who asks gets it any more. But charter 2 and charter 3 still have it, in the database and in `org.history.jsonl`, for ever.

## Decision

**1. You type the words, and OrgAsk finds every old charter that says them.** `./deploy/org.sh org.yaml erase` asks "What has to go?". Ida's number is
in two versions in the database and in two changes in the history, which have other numbers. Nobody should have to find all four, and forget one.
Capital letters, line breaks and the number of spaces don't matter. Apart from that the words must be exact: `0151 234` doesn't find `0151-234`, and it says so.
They only count as whole words, because whoever erases Ida doesn't mean Friday. But "Idas Nummer" could be meant, and only a person knows that. So it names
the longer words that it leaves alone.

**2. It shows the list and asks first.** Every place comes with a quote, so you see whether it's the right Ida. Without a clear yes nothing happens. If something
has changed between the list and the yes, it refuses.

**3. The whole text of such a charter goes, not only the words.** So every stored version is either exactly what it was, or empty. If single words could go, nobody
could rely on any old charter any more. What stays is that it existed: number, position, date and change. Old decisions still point to it.

**4. Never the charter in use.** Questions are routed with it. First take the words out of the file and load it; the command says so. The database refuses it,
too. The last charter of a position that is gone isn't in use.

**5. Reasons and names count as well.** "Ida's night shifts: Support answers" can be the reason for a change, and Ida can have made one herself. If one
of them has the words, all reasons of that change are emptied, or its author. That's for good, too: if somebody loads the file with an older copy of the history,
the database doesn't take the reasons back.

**6. The audit log keeps that something was erased,** when, and from which version or change: `charter.erased`, `charter_change.reasons_erased`,
`charter_change.author_erased`. It doesn't keep what was erased or what was typed.

**7. The database and the history belong together.** The new history is written first, next to the old one. Then the database is emptied, and only then
the new history takes the old one's place. So a full disk changes nothing. If it stops right between the two, run it again: it finds what is left.

## Consequences
- **There is no way back.** `restore` can't bring such a charter back. The position keeps the charter that it has, and the output says why. The test results
  of a change stay, because they're only numbers.
- **Some things it can't reach,** and it says so at the end: answers that were already given (Q22 in the [open questions](../open-questions.md)), messages
  in Slack, backups, Git, and copies on other computers. Old copies next to the file (`org.yaml.20261230-154212`) are named if they have the words.
- If somebody loads an old copy of the file again, the words are back, as a new charter.
- It doesn't look at the names of positions, and not at private graphs: whoever runs the command may not learn that one exists
  ([ADR-0010](0010-private-graph-declassification.md)). Their owners need a way of their own once private graphs can be created.
- Postgres keeps an old row on its disk until its clean-up (`VACUUM`) has run, and in its log for a while after that. An ordinary query can't read it.
- Whoever can run this has the database password anyway. The audit log says "system", as for everything that `org.sh` does (ADR-0027).

## Alternatives
- **By number,** `erase Support 2`: simpler to build, but the database and the history count differently, and the words are usually in several versions.
- **Only the words,** replaced by "[erased]": keeps more, but see 3. And a fact about a person is rarely only one word.
- **Delete the version:** then old decisions would point to nothing, and a number would be missing without a reason.
- **Start a new history** by deleting the file, as ADR-0034 says: all reasons and test results would go too, and the database would still have it.

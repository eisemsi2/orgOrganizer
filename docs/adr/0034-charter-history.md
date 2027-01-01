# ADR-0034: A history file next to the org file

- **Status:** Accepted (2026-12-30). Decided by the user on 2026-12-28 (#51): every charter change has a version, its test numbers and a way back. The history is
  a file next to the org file. Decided on 2026-12-30: a change carries the name that the person has set in Git.
- **Date:** 2026-12-30

## Context
`charters.sh` changes charters, and keeps a copy of the old file each time. A folder full of `org.yaml.20261230-154212` doesn't say what changed, why,
who did it or whether it helped. When questions go wrong a week later, nobody knows which change to take back.

This is the first of three parts. Later: testing changes made by hand, and taking the history along into the database (`org.sh`, since [ADR-0035](0035-charter-versions-in-the-database.md)).

## Decision

**1. One file, one line for each change.** `org.history.jsonl` lies next to `org.yaml`. It works before OrgAsk is installed, and can be kept in Git with
the org file. Each line is a JSON object:

| Field | What |
|---|---|
| `change` | its number: 1, 2, 3, … |
| `at` | when the run started |
| `who` | who ran the command: `git config user.name`, or what they type if there is none; "unknown" if they type nothing |
| `how` | `assistant`, `hand` or `restore` |
| `why` | what was decided, such as "Refunds: Billing answers" |
| `charters` | the charters that changed, as they are afterwards; `null` for a position that is gone |
| `tests` | what the run measured, and with which model; missing if it measured nothing |

The charters before are what the lines above say. They aren't stored twice, so the two can't contradict each other.

**2. One run is one change,** even if it writes first charters, then edits, then facts. After each step the file is complete, so Ctrl-C loses
nothing. A run that is still going on adds to its own line. No other line is ever touched.

**3. What someone edits by hand becomes a change of its own** the next time the command runs. The command compares the file with the history. The name is
that of the person who runs the command, and the history says "edited by hand", because somebody else may have edited it. A file without a history starts with change 1, "first version".

**4. Numbers are before and after, on the same questions.** Every review writes new questions, so "98%" in one change and "96%" in the next can't be
compared. For edits that were tested, the history keeps how often all test questions of that run reached the right position, and nobody else, with
the old charters and with the new ones, and the verdict (ADR-0029). If several edits were picked that were only tested one by one, each keeps its own
numbers, because nobody has measured them together. If the same run changes charters after a review, the history says that those numbers are older.
Facts that are added after the edits aren't in the numbers of the edits. For first charters there is no before, so it's only what the next review measures. Edits by
hand are compared with the charters before them since [ADR-0037](0037-edits-by-hand-are-tested.md).

**5. `history`, `history 3`, `restore 2`.** The first lists all changes, the second shows one with its charters before and after. `restore 2` brings back the
charters as they were after change 2, as a new change:
- It shows what would change and asks first. It needs no model.
- Edits by hand that no change has yet are recorded before that, so they can be brought back too.
- It brings back charters, not positions. A position that had no charter then keeps the one it has, one that is gone stays gone, and it says so.

**6. A history that can't be read stops everything, before it costs anything.** The message names the line. Numbers that are missing or there twice,
for example after a merge in Git, count as unreadable.

**7. The history goes nowhere.** The model gets neither the names nor old charters. (Since [ADR-0037](0037-edits-by-hand-are-tested.md), it gets the old
charters of positions that you edited by hand, and you're told before.) A container can't see your files, so the script passes the history to
OrgAsk together with the org file, and OrgAsk prints both back.

## Consequences
- Whoever can read the history sees the names of those who changed something, and every charter there has ever been. A fact that was taken out of a charter
  is still in the history. To get rid of it, use `org.sh erase` ([ADR-0036](0036-erasing-what-a-charter-says.md)), or delete the file and start a new history.
- OrgAsk's own `.gitignore` leaves every history out, in any folder, because this repository is public.
- A renamed position looks like one that is gone and a new one, so its older charters don't come back under the new title.
- If two people change the same file at the same time, one of the two histories wins. With Git, that's a conflict that somebody sees.
- Whoever can't read the org file can't read a new history either: it starts with the file's rights.
- The copies of the old file stay. They also have what isn't a charter: people, addresses, who reports to whom.
- Nothing protects the file from being edited. In the database a stored version can't be changed ([ADR-0035](0035-charter-versions-in-the-database.md)).

## Alternatives
- **Only Git:** has every version already, but not everyone who sets up OrgAsk uses it, and it knows neither the reasons nor the test results.
- **All charters in every line:** a damaged line would hurt less, but with 200 positions each change would repeat some 60,000 characters.
- **Test the same fixed questions every time,** as our own org does: then numbers from different changes could be compared. Somebody has to write and maintain
  those questions, and a setup shouldn't start with that.
- **A database table only:** there is no database before OrgAsk is installed.

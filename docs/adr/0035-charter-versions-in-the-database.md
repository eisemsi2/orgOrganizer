# ADR-0035: Every loaded charter knows its change, and every decision its charters

- **Status:** Accepted (2027-01-01). Part of #51, whose list the user decided on 2026-12-28: applying the org file takes change number, author and reason into the
  database, a stored version can't be changed, and every routing decision records which versions the router saw.
  [ADR-0036](0036-erasing-what-a-charter-says.md) adds an exception: what an old charter says can be erased.
- **Date:** 2026-12-30

## Context
`charters.sh` keeps a history next to the org file ([ADR-0034](0034-charter-history.md)), but the running OrgAsk knows nothing about it. A question went to the
wrong person today. Was that charter 2 or charter 3 of Billing? Who changed it, and why? Nobody can tell, because `org.sh` stores only the text, and a routing
decision doesn't say which text the router read.

**Example, once this is built.** Maya's question about a refund went to Support on Tuesday. The decision says: Billing's charter 3, Support's charter 2.
Charter 3 of Billing came with change 4, "Refunds: Support answers", by Tom. So `restore 3` takes it back.

## Decision

**1. `org.sh` takes the history along.** For each charter that it stores, it looks for the newest change in the history that touched this position. If
that change made exactly this text, the stored version points to it. The database keeps the change's number, time, author, reasons and whether it was made by
the assistant, by hand or as a restore. The test results stay in the file, because nothing reads them in the database yet.

**2. `org.sh` records edits by hand, too,** before it applies them, exactly as `charters.sh` does. Otherwise somebody could edit and load the file
twice, and the history would later see one edit. The version in between has answered real questions, and nobody could bring it back.
So after `org.sh`, the history always has what is loaded. If there is none yet, it begins with this. If the history can't be written, because the folder is
read-only for example, `org.sh` says so and loads the file anyway: these versions then point to no change. If everything is loaded already, but the
history doesn't have it, `org.sh` offers to add it.

**3. A stored version never changes.** The database refuses to change or delete one. It only goes with its position, when a private graph is purged.
The search index (`embedding`) isn't part of what a charter says, so it can be computed again.

**4. The author's name is apart from the versions, and can be erased.** A person can ask for that, and a version can't change. So changes have a table of
their own, `charter_changes`, where the name can be emptied. The audit log never gets the name (ADR-0027). To erase it in the file too, empty `who` there.
Only one other thing can happen to a change: a run of `charters.sh` can go on after `org.sh` has loaded its first charters. It's still the same change then
(ADR-0034), and it gets further reasons at the end.

**5. Every routing decision records the versions that the router saw:** its own position's and those of the reports it could choose from, as numbers.
Reports that this position isn't allowed to ask aren't on that list, because the router never saw them (ADR-0008).

**6. The audit log says which change** a new charter came from, and how it was made. It gets ids and numbers, never a charter, a reason or a name.

**7. A change belongs to one graph.** A version can only point to a change of its own graph, and a private graph's changes are deleted with it. So
nothing about a private graph can show up in the company's history (FR-D2). `org.sh` never touches private graphs.

## Consequences
- **Changes are told apart by number and time.** A history can be started anew (ADR-0034), and then there is a second change 1.
- Changes that were never loaded aren't in the database: whoever goes from change 2 to change 5 finds 5 there, and 3 and 4 only in the file.
- Versions from before this have no change. Neither do charters that were stored without `org.sh`.
- `org.sh` asks for a name if Git has none, but only if there is an edit to record.
- A history that can't be read, after a conflict in Git for example, stops `org.sh` before anything is changed. It names the line.
- The name now also stands in the database, where everyone who runs the server can read it.
- **What a charter says can't be erased** by loading a new one: the old row stays, also with a private phone number that somebody wrote into it by mistake.
  Since [ADR-0036](0036-erasing-what-a-charter-says.md) there is a command for that.
- `org.sh` uses a jar (`ORGASK_JAR`) only if `ORGASK_DB_URL` is set, too. Otherwise a variable that's left over from `charters.sh` would send the org
  to another database than the one in Docker.
- An agent reads its charter a moment after its position was routed. If a new one is loaded in between, the decision says the older one.
- It shows itself only in the preview of `org.sh`, the audit log and with SQL. Pointing out a change that goes wrong is the next part of #51.

## Alternatives
- **Store the whole history in the database:** then there would be two of them, and one would be wrong as soon as Git merges the other.
- **Only the number in each version, no table:** cheaper, but the number means nothing without the file, and that lies on somebody's computer.
- **The name in each version:** it could never be erased.
- **Copy the charter texts into each routing decision:** exact, but it repeats all texts for every question, and charters would spread to a place with other
  rules about who can read it.

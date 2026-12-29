# ADR-0027: The org comes from one YAML file

- **Status:** Accepted (2026-12-29). Decided by the user: YAML instead of CSV and charters in three parts (2026-12-28), no
  tools in the file (2026-12-29).
- **Date:** 2026-12-29

## Context
Setting up five positions took 51 lines of SQL with 21 hand-written ids (#39). There is no org editor and no login, and
REST refuses every call unless the development headers are on. So a company needs another way to describe its org (FR-A1),
and to change it later (FR-A5, #42).

## Decision

**1. One file describes the people, the model and the positions.** Applying it makes the database match it.

```yaml
company: Acme
people:
  maya:  { name: Maya,  email: maya@acme.test, admin: true }
  priya: { name: Priya, email: priya@acme.test }
model:
  url: https://api.meta.ai/v1
  key: env:MODEL_API_KEY
  agents: muse-spark-1.3
  routing: muse-ember-1.1
org:
  title: CEO
  held by: maya
  answers: strategy, launches, budget
  reports:
    - title: VP Engineering
      held by: priya
      answers: delivery, architecture, on-call, hiring engineers
      leaves to others: budget (CEO)
      reports:
        - title: Backend on-call
          answered by: agent
          answers: outages, who is on call
          knows: Primary this week is Alice.
```

- `answered by` is `person` (the default), `agent`, or `agent and person`: the agent drafts and the holder approves (L2).
- `held by: nobody` marks a vacant position. A position that a person answers needs `held by`.
- Every position needs `answers`. `leaves to others` and `knows` are optional.

**2. It's a command on the server,** `./deploy/org.sh org.yaml`. It shows what will change, asks, and then applies it. It
needs no login: whoever can run it already has the database password. The preview has a code, and applying needs that code.
If the database or the file changed in between, nothing is applied.

**3. All mistakes at once, each with its line.** Then nothing is applied. That includes unknown words ("did you mean
`answers`?"), so a typo can't silently drop a charter.

**4. Nothing disappears silently.** The file is complete for people and positions: whoever is missing from it goes. The
preview names each of them. Nothing that ever applied is deleted: positions are archived, people deactivated, holders' times
end, and a changed charter is a new version. A removed position's delegates lose their access with it.

**5. Positions are found by title, people by email.** Titles must be unique in the file. `formerly: <old title or email>`
renames without losing the history. Where a rename isn't clear, it's a mistake and not a guess: two with the same `formerly`,
or an old and a new name that both exist. The top position can be renamed, but not replaced: the database allows one top
position per org, archived ones included.

**6. The file changes only what it can express.** Consult links, delegates, tools, hold policies, deadlines and reasoning
effort stay as they are. Without a `model` section, the model stays too, and the preview says so. A hand-over planned for a
later day also stays, with a note, until the file gives the position to someone else: then the preview says it's cancelled.
`answered by` sets the autonomy level (`agent` L4, `agent and person` L2), so another level in the database is a change.

**7. No tools in the file.** Only a position's holder switches on tools for its agent, because the agent uses their access
(ADR-0025). Companies will mostly connect their own agents (#67).

**8. Secrets are only references,** `env:NAME`. Names of OrgAsk's own secrets (`ORGASK_…`, `SLACK_…`, `SPICEDB_…`,
`TEMPORAL_…`) are refused: the value would be sent to the model's address.

**9. The three parts of a charter are stored in `charter_versions.spec`,** and `summary`, which routers and agents read, is
built from them. So neither changes for now. The charter review (#46) and assistant (#47) will work with the parts.

**10. A new module, `org-setup`,** reads the file, compares and applies. It uses SnakeYAML directly, because that gives the
line of every value. Spring Boot already ships it. The charter review reads its files, but lives next to the router ([ADR-0028](0028-charter-review.md)).

**11. One installation holds one company.** If the database has none, the first apply creates it. If it has one, that's the
one, and another name in the file renames it. If it has several, the name must match exactly one of them. Two first files at
the same moment can't create two companies: the second is refused.

## Alternatives
- **CSV** (FR-A3 until now): charters are paragraphs, and models don't fit into rows. It can come later if a company needs it.
- **REST or a web page:** needs login first.
- **Fixed ids in the file** instead of titles: safe renames, but a file nobody wants to write by hand. `formerly` costs one
  line, only when it's needed.
- **Only adding, never removing:** safer at first sight, but someone who left would keep their access until somebody
  remembers another command.

## Consequences
- An org that was set up with SQL can move to a file: write the file with the same titles and emails. Charters written as one
  text then change once, because the parts are new.
- Whoever can run the command can make themselves the holder of anything. That was already true of whoever has the database
  password. The audit log records every change as made by the system, not by whom.
- Every change is checked by the same database rules as before, in one transaction.

## Acceptance criteria
1. **Given** an empty database, **when** the example is applied, **then** the company, people, model, positions, holders,
   agent and charters exist, and a question can be routed.
2. **Given** an applied file, **when** it's applied again, **then** nothing changes: no new charter version, no audit event.
3. **Given** a preview, **then** nothing has changed.
4. **Given** a preview, **when** the database changed before applying, **then** nothing is applied.
5. **Given** a changed charter, **then** a new version exists, and the old one stays.
6. **Given** another holder, **then** the former holder's time ends and the new one's begins at the same moment.
7. **Given** a position is missing from the file, **then** it's archived and its holder's time ends. **Given** its reports are
   still in the file under someone else, **then** they stay active.
8. **Given** a person is missing from the file, **then** they're deactivated. **Given** they return, **then** they're active
   again, as the same person.
9. **Given** `formerly`, **then** the position keeps its id, charters and holder. **Given** the old title doesn't exist,
   **then** that's a mistake.
10. **Given** several mistakes, **then** all are listed with their lines, and nothing is applied.
11. **Given** a key that isn't `env:NAME`, or names one of OrgAsk's own secrets, **then** that's a mistake, and the message
    doesn't repeat the value.
12. **Given** another tenant, a private graph, a delegate, a tool or a consult link, **then** applying a file leaves it alone.
13. **Given** two positions swap places, or a position moves under its former report, **then** it works in one step.
14. Every change is in the audit log, without people's names or emails.
15. **Given** a position is removed, **then** its delegates' access ends and planned hand-overs are cancelled, and the preview
    names them.
16. **Given** two positions or people with the same `formerly`, or an old and a new name that both exist, **then** that's a
    mistake.

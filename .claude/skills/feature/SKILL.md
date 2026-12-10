---
name: feature
description: Build an OrgAsk feature the project's way - specification first (requirement in docs/requirements, design in an ADR when needed), then a failing test, then the smallest implementation, one independently verifiable unit at a time, with the user approving the spec and plan. Use when the user asks to add, implement or build a feature or behaviour change (not for a typo or a pure refactor).
argument-hint: "<what to build, or an FR id like FR-B4>"
---

# Feature: spec → test → code

Request: $ARGUMENTS

Follow the stages in order. Each **Checkpoint** is a stop: wait for the user before going on. The user wants to
learn while building, so at every stage say briefly *why* you are doing it, and offer them the parts worth writing
themselves.

## Stage 0: Understand (no edits)

1. Read what already exists about this:
   - `docs/requirements/functional.md` and `non-functional.md`: existing FR/NFR ids that cover it.
   - `docs/adr/`: decisions that constrain it. `docs/open-questions.md`: is it undecided?
   - `docs/glossary.md` for the domain terms; `docs/roadmap.md` for which phase it belongs to.
   - The code it touches, and the `.claude/rules/` files that apply to those paths.
2. List what is **ambiguous** or **conflicts** with an accepted ADR or spec. Ask about those with concrete options
   and a recommendation. Do not guess, and do not change an approved spec silently.

## Stage 1: Specify

Write or update the spec in the project's existing formats (don't invent a new spec format):

- **Requirement** (`docs/requirements/functional.md`): add or amend the row in the right section. IDs are stable:
  never renumber; a new one takes the next free id in its section (e.g. `FR-B10`). Mark priority (P0/P1/P2).
- **Acceptance criteria**: numbered, testable Given/When/Then statements, including the denials and edge cases
  (other tenant, private graph, limits, timeouts, missing permission). These become test names.
- **Design** (only if there is a real decision: new table, new permission, new workflow shape, new dependency or
  pattern): a new ADR from `docs/adr/0000-template.md`, next free number, status **Proposed**, with alternatives
  considered. Don't introduce a new architectural pattern without the user accepting the ADR.
- **Invariants**: name any new invariant and where it will be enforced (DB constraint, SpiceDB schema, code + test).

Then split the work into **units**. Each unit is independently verifiable: one behaviour, its tests, and the code,
small enough for one focused commit. Typical order: migration + SQL tests → authz schema + validations → domain logic
(plain Java) → workflow/activities → API → docs.

**Checkpoint 1:** show the FR text, the acceptance criteria, the ADR summary if any, and the unit list. Ask the user to
approve or change it, and which units (if any) they want to write themselves.

## Stage 2: For each unit, in order

1. **Test first.** Write the tests for this unit's acceptance criteria only. Follow `.claude/rules/testing.md`:
   unit tests for logic without network, `*IT` for anything touching Postgres/SpiceDB/Temporal, `assertFalse`
   scenarios for authz, SQL tests in `db/tests/` for schema.
   - Java needs the types to exist to compile: add only the minimum signatures (e.g. a method that throws
     `UnsupportedOperationException`), so the test fails on **behaviour**, not compilation.
2. **Watch it fail.** Run only that test (e.g. `./gradlew :orchestration:test --tests '*RouterTest' --rerun`).
   Show the user the failure and confirm it fails **for the expected reason**. If it passes already, the test is
   wrong or the behaviour exists: stop and figure out which.
   - If the test needs infrastructure that isn't available and gets skipped, say so: a skipped test hasn't failed.
3. **Implement** the smallest code that makes it pass, respecting the module boundaries in
   `.claude/rules/architecture.md`. If the user chose to write this unit, give them the failing test, the file and
   the hints, and wait; then review their code like a colleague would (correctness, invariants, readability).
4. **Make it pass.** Run the test again and show it passing.
5. **Verify the unit.** Run the `verify` skill for the changed files. Fix anything it finds before moving on.
6. **Review your own diff** (`git diff`): unrelated changes, leftover stubs, missing docs, weakened tests, secrets.
7. **Commit** the unit on the feature branch (never on `main`), message in the repo's style: a summary line and a
   short body listing what and why. Ask before the first commit of the session; never push without asking.

**Checkpoint per unit** (short): "Unit N done: <behaviour>, tests <names> passing, verify result. Next: unit N+1."
If something learned during a unit changes the spec, stop and update the spec with the user first.

## Stage 3: Finish

1. Run `verify --all` (or at least everything the branch touches).
2. Update docs in the same branch: README (API, setup), `docs/architecture.md`, `db/README.md`, `authz/README.md`,
   roadmap status, the ADR (still Proposed until the user accepts it).
3. Final report: what was built (FR ids), the acceptance criteria and the test that covers each, the verify result
   (passed / failed / skipped / not run), **assumptions and limitations that are not verified**, and follow-ups.
4. Offer to open a PR. The user reviews and merges.

## Learning notes

- At Checkpoint 1, point out the one or two design trade-offs in the feature and let the user choose.
- Good units for the user to write themselves: pure logic with a clear failing test (router rules, aggregation,
  validation), SQL constraints with their test, authz scenarios. Avoid handing over Temporal plumbing until they
  have seen one done.
- When a rule from `.claude/rules/` shapes a decision, name it, so the user learns why it exists.

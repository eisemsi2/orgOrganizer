---
name: verify
description: Run exactly the OrgAsk test suites that the current changes affect (Gradle modules and their dependents, SpiceDB schema validations, Postgres migration tests) and report passed, failed and skipped separately. Use after any meaningful code, schema or migration change, before saying work is done, and before opening a PR.
argument-hint: "[--all | --base <ref> | file ...]"
---

# Verify

Goal: an honest, evidence-based answer to "does this change work?". Never report a suite as passing unless it ran
in this invocation and its output says so. A **skipped** test is **not verified**.

## 1. Plan

```bash
python3 .claude/skills/verify/scripts/plan.py $ARGUMENTS
```

With no arguments it looks at every file changed on this branch since `main`, plus staged, unstaged and untracked
files. `--all` runs everything. Explicit file paths limit the plan to those files.

Mapping it applies:
- File in a Gradle module → that module's tests **plus every module that depends on it** (read from the
  `project(":x")` lines in each `build.gradle.kts`).
- `db/migration/**` → db suite and `persistence` and its dependents, because migrations ship inside `persistence`
  and every integration test applies them.
- `db/tests/**`, `authz/validations/**`, `scripts/test-db.sh` → db suite (mapping tests compare with validations).
- `authz/schema.zed`, `authz/validations/**` → authz suite (`validate-authz.sh`).
- Build files (`build-logic/`, `gradle/`, `settings.gradle.kts`, …) → full `./gradlew build`.
- Docs, `*.md`, `.claude/` → nothing. Any path it doesn't recognise → full build (conservative).

Show the user the plan in one or two lines (which suites and why) before running.

## 2. Run

Run the suites in the plan. Gradle and the scripts are independent; run them one after another and keep each output.

**Gradle** (only if the `GRADLE:` line is non-empty):
```bash
MARKER=$(mktemp "${TMPDIR:-/tmp}/verify-marker.XXXXXX")
./gradlew <GRADLE line> --console=plain -q
python3 .claude/skills/verify/scripts/summarize.py "$MARKER" <MODULES line>
```
- `--rerun` (already in the line) forces each test task to execute, so results are never cached ones from an older run.
- The marker makes `summarize.py` ignore stale XML; a module with no fresh results is reported, not hidden.
- If the build fails before tests (compile error, `-Werror` lint, toolchain), report that as **build failed**, with the
  first real error, not as test failures.

**authz suite** (if planned): `./scripts/validate-authz.sh`. Lines start with `PASS` or `FAIL`.

**db suite** (if planned): `./scripts/test-db.sh`. Needs `psql` and libpq env vars (`PGHOST`, `PGUSER`, …) for a
**superuser**. If the plan's prerequisites say it cannot run, do not try; report it as **not run** with the reason.

## 3. Report

Use this shape, filled from real output only:

```
Verify: <branch>, <n> changed files
Gradle   passed P · failed F · skipped S   (modules: …)
authz    6/6 scenarios passed | not planned | not run: <reason>
db       migrations ok, 4/4 test files passed | not planned | not run: <reason>

Failed:   <test: first line of message>            (or "none")
Skipped:  <class (n tests): reason>                (not verified)
Not run:  <suite: reason and how to enable it>
Verdict:  VERIFIED | NOT VERIFIED (failures) | PARTIALLY VERIFIED (skips / suites not run)
```

Rules:
- Verdict is **VERIFIED** only with zero failures, zero skips that touch the changed code, and every planned suite run.
- Skipped `*IT` classes mean the code paths needing Postgres/SpiceDB/Temporal were not exercised. Say which, and how
  to run them: start local servers and export `ORGASK_TEST_*` (see README), or start Docker for Testcontainers.
- On failure: show the failing assertion, then investigate. Do not weaken, skip or `@Disabled` a test to get green.
- Do not paste whole logs; quote the lines that matter.

## Learning note

When the user is around, add one sentence on *why* a suite was selected when it isn't obvious (for example: "a
migration changed, so `orchestration` ITs run too, because they apply every migration to a fresh database").

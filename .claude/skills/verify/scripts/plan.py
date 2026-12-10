#!/usr/bin/env python3
"""Work out which OrgAsk test suites a change needs.

Usage: plan.py [--base REF] [--all] [FILE ...]
  No FILEs: uses every file changed on this branch since it left BASE (default: main),
  plus staged, unstaged and untracked files.
Prints a human-readable plan, then `MODULES: <modules with tests>` and `GRADLE: <args>` (both empty if no
Gradle tests are needed).
"""
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(subprocess.run(["git", "rev-parse", "--show-toplevel"], capture_output=True, text=True,
                           check=True).stdout.strip())

# Files that change no behaviour (CI's java.yml ignores docs/** and **/*.md too).
NO_TESTS = [r"^docs/", r"\.md$", r"^\.claude/", r"^LICENSE$", r"^\.vscode/", r"^\.gitignore$"]
FULL_BUILD = [r"^build-logic/", r"^gradle/", r"^settings\.gradle\.kts$", r"^gradle\.properties$", r"^gradlew",
              r"^build\.gradle\.kts$", r"^\.github/workflows/java\.yml$"]
DB_SUITE = [r"^db/", r"^authz/validations/", r"^scripts/test-db\.sh$", r"^scripts/relationships-from-validation\.py$",
            r"^\.github/workflows/db\.yml$"]
AUTHZ_SUITE = [r"^authz/schema\.zed$", r"^authz/validations/", r"^scripts/validate-authz\.sh$",
               r"^\.github/workflows/authz\.yml$"]
# db/migration is packaged into :persistence, so migrations also affect every Java integration test.
EXTRA_MODULES = {r"^db/migration/": "persistence"}


def git(*args):
    return subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True).stdout.split("\n")


def changed_files(base):
    files = set()
    merge_base = subprocess.run(["git", "merge-base", base, "HEAD"], cwd=ROOT, capture_output=True, text=True)
    if merge_base.returncode == 0:
        files.update(git("diff", "--name-only", merge_base.stdout.strip()))
    files.update(git("diff", "--name-only", "--cached"))
    files.update(git("diff", "--name-only"))
    files.update(git("ls-files", "--others", "--exclude-standard"))
    return sorted(f for f in files if f)


def modules():
    """Gradle modules and who depends on them, read from settings.gradle.kts and each build.gradle.kts."""
    settings = (ROOT / "settings.gradle.kts").read_text()
    include = re.search(r"include\((.*?)\)", settings, re.S)
    names = re.findall(r'"([^"]+)"', include.group(1)) if include else []
    dependents = {n: set() for n in names}
    for n in names:
        build = ROOT / n / "build.gradle.kts"
        if build.exists():
            for dep in re.findall(r'project\(":([^"]+)"\)', build.read_text()):
                dependents.setdefault(dep, set()).add(n)
    return names, dependents


def closure(start, dependents):
    seen, todo = set(), list(start)
    while todo:
        m = todo.pop()
        if m not in seen:
            seen.add(m)
            todo.extend(dependents.get(m, ()))
    return seen


def matches(path, patterns):
    return any(re.search(p, path) for p in patterns)


def jdk_flag():
    """Gradle needs a JDK 25 toolchain. Keg-only Homebrew JDKs are not auto-detected, so point Gradle at one."""
    props = Path.home() / ".gradle" / "gradle.properties"
    if props.exists() and "org.gradle.java.installations.paths" in props.read_text():
        return ""
    # Registered with macOS (java_home -V lists it): Gradle finds it. Note `java_home -v 25` also matches newer JDKs.
    listed = subprocess.run(["/usr/libexec/java_home", "-V"], capture_output=True, text=True).stderr
    if re.search(r"^\s+25[.\s]", listed, re.M):
        return ""
    candidates = [os.environ.get("JAVA_HOME", ""), "/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home",
                   "/usr/local/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home"]
    for home in candidates:
        release = Path(home) / "release"
        if home and release.exists() and 'JAVA_VERSION="25' in release.read_text():
            return f"-Porg.gradle.java.installations.paths={home}"
    return ""


def prerequisites():
    notes = []
    if os.environ.get("ORGASK_TEST_PG_HOST") or os.environ.get("ORGASK_TEST_SPICEDB_ENDPOINT"):
        notes.append("integration tests: ORGASK_TEST_* set -> using those servers")
    elif shutil.which("docker") and subprocess.run(["docker", "info"], capture_output=True).returncode == 0:
        notes.append("integration tests: Docker running -> Testcontainers")
    else:
        notes.append("integration tests: no ORGASK_TEST_* and no running Docker -> *IT classes will be SKIPPED")
    zed = shutil.which("zed") or (shutil.which("docker") and "docker")
    notes.append(f"authz suite: {'can run via ' + ('zed' if shutil.which('zed') else 'docker') if zed else 'CANNOT run (no zed, no docker)'}")
    if not shutil.which("psql"):
        notes.append("db suite: CANNOT run (psql not installed)")
    elif shutil.which("pg_isready") and subprocess.run(["pg_isready", "-q"], capture_output=True).returncode != 0:
        notes.append("db suite: CANNOT run (pg_isready: no Postgres at PGHOST/PGPORT)")
    else:
        notes.append("db suite: psql + Postgres reachable (needs a superuser in PGUSER)")
    return notes


def main(argv):
    base, run_all, files = "main", False, []
    it = iter(argv)
    for a in it:
        if a == "--base":
            base = next(it)
        elif a == "--all":
            run_all = True
        else:
            files.append(a)
    files = files or changed_files(base)
    names, dependents = modules()

    full, db, authz, direct, reasons, unmatched = run_all, run_all, run_all, set(), [], []
    for f in files:
        if matches(f, NO_TESTS):
            continue
        hit = False
        if matches(f, FULL_BUILD):
            full = hit = True
            reasons.append(f"{f} -> full build")
        if matches(f, DB_SUITE):
            db = hit = True
        if matches(f, AUTHZ_SUITE):
            authz = hit = True
        for pattern, module in EXTRA_MODULES.items():
            if re.search(pattern, f):
                direct.add(module)
                hit = True
        top = f.split("/", 1)[0]
        if top in names:
            direct.add(top)
            hit = True
        if not hit:
            unmatched.append(f)
    if unmatched:
        full = True
        reasons.append("unrecognised paths (being conservative) -> full build: " + ", ".join(unmatched))

    print(f"Changed files considered: {len(files)}")
    for f in files:
        print(f"  {f}")
    for r in reasons:
        print(f"Reason: {r}")
    gradle_modules = sorted(names) if full else sorted(closure(direct, dependents))
    print("Gradle test tasks: " + (", ".join(gradle_modules) if gradle_modules else "none"))
    if gradle_modules and not full:
        print(f"  (changed: {', '.join(sorted(direct))}; the rest depend on them)")
    print(f"authz suite (./scripts/validate-authz.sh): {'yes' if authz else 'no'}")
    print(f"db suite (./scripts/test-db.sh): {'yes' if db else 'no'}")
    print("Prerequisites:")
    for n in prerequisites():
        print(f"  {n}")
    # --rerun forces each test task to execute, so results are never stale cached ones.
    tested = [m for m in gradle_modules if (ROOT / m / "src" / "test").exists()]
    args = " ".join(f":{m}:test --rerun" for m in tested)
    if full:
        args = "build " + args
    if args:
        args = f"{jdk_flag()} {args}"
    print(f"MODULES: {' '.join(tested)}")
    print(f"GRADLE: {args.strip()}")


if __name__ == "__main__":
    main(sys.argv[1:])

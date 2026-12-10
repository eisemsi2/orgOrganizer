#!/usr/bin/env python3
"""Summarise JUnit XML results written by Gradle after a marker file.

Usage: summarize.py MARKER_FILE MODULE [MODULE ...]
Only result files newer than MARKER_FILE count, so stale results from an older run are never reported.
Exit code 1 if any test failed or a module produced no fresh results.
"""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
import subprocess

ROOT = Path(subprocess.run(["git", "rev-parse", "--show-toplevel"], capture_output=True, text=True,
                           check=True).stdout.strip())


def first_line(text):
    return (text or "").strip().splitlines()[0][:200] if (text or "").strip() else ""


def main(marker, wanted):
    since = Path(marker).stat().st_mtime
    totals = {"passed": 0, "failed": 0, "skipped": 0}
    failed, skipped, missing = [], {}, []
    print(f"{'module':<16}{'passed':>8}{'failed':>8}{'skipped':>9}")
    for module in wanted:
        results = ROOT / module / "build" / "test-results" / "test"
        files = [p for p in results.glob("TEST-*.xml") if p.stat().st_mtime >= since] if results.exists() else []
        if not files:
            missing.append(module)
            print(f"{module:<16}{'-':>8}{'-':>8}{'-':>9}   NO FRESH RESULTS")
            continue
        counts = {"passed": 0, "failed": 0, "skipped": 0}
        for f in files:
            for case in ET.parse(f).getroot().iter("testcase"):
                name = f"{case.get('classname', '').rsplit('.', 1)[-1]}.{case.get('name')}"
                problem = case.find("failure")
                if problem is None:
                    problem = case.find("error")
                skip = case.find("skipped")
                if problem is not None:
                    counts["failed"] += 1
                    failed.append(f"{module}: {name}: {first_line(problem.get('message') or problem.text)}")
                elif skip is not None:
                    counts["skipped"] += 1
                    cls = case.get("classname", "").rsplit(".", 1)[-1]
                    reason = first_line(skip.get("message") or skip.text)
                    if not reason and cls.endswith("IT"):
                        reason = ("no reason recorded (class-level abort); for *IT this is normally missing "
                                  "integration infrastructure (no ORGASK_TEST_* servers, no Docker)")
                    skipped.setdefault((module, cls, reason or "no reason recorded"), []).append(case.get("name"))
                else:
                    counts["passed"] += 1
        for k in totals:
            totals[k] += counts[k]
        print(f"{module:<16}{counts['passed']:>8}{counts['failed']:>8}{counts['skipped']:>9}")
    print(f"{'TOTAL':<16}{totals['passed']:>8}{totals['failed']:>8}{totals['skipped']:>9}")
    if failed:
        print("\nFAILED:")
        print("\n".join(f"  {x}" for x in failed))
    if skipped:
        print("\nSKIPPED (not verified):")
        for (module, cls, reason), tests in skipped.items():
            print(f"  {module}: {cls} ({len(tests)} tests): {reason}")
    if missing:
        print("\nNO FRESH RESULTS (tests did not run, e.g. compile failure or no tests): " + ", ".join(missing))
    sys.exit(1 if failed or missing else 0)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2:])

#!/usr/bin/env python3
"""Prints the unexpired relationships of a zed validation file, one per line."""
import re
import sys
from datetime import datetime, timezone

text = open(sys.argv[1], encoding="utf-8").read()
block = re.search(r"^relationships: \|-\n((?:  .*\n?)*)", text, re.M)
if not block:
    sys.exit(f"no relationships block in {sys.argv[1]}")
now = datetime.now(timezone.utc)
for line in block.group(1).splitlines():
    rel = line.strip()
    if not rel:
        continue
    m = re.search(r"\[expiration:([^\]]+)\]$", rel)
    if m and datetime.fromisoformat(m.group(1).replace("Z", "+00:00")) <= now:
        continue
    print(rel)

#!/usr/bin/env bash
# Validates authz/schema.zed against every scenario in authz/validations/.
# Uses a local `zed` if installed, otherwise the pinned Docker image.
set -euo pipefail

ZED_VERSION="${ZED_VERSION:-v1.2.1}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT/authz/validations"

if command -v zed >/dev/null 2>&1; then
  run_zed() { zed "$@"; }
else
  run_zed() { docker run --rm -v "$ROOT/authz:/authz" -w /authz/validations "authzed/zed:${ZED_VERSION}" "$@"; }
fi

status=0
for f in [0-9]*.yaml; do
  if out="$(run_zed validate "$f" 2>&1)"; then
    echo "PASS  $f  ($(echo "$out" | grep -E '^Success' | sed 's/Success! - //'))"
  else
    echo "FAIL  $f"
    echo "$out"
    status=1
  fi
done
exit "$status"

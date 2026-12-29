#!/bin/sh
# Shows what an org file would change, asks, and applies it (ADR-0027). OrgAsk must be running (docker compose up -d).
#   ./deploy/org.sh org.yaml
set -eu
file="${1:?which file? For example: ./deploy/org.sh org.yaml}"
[ -r "$file" ] || { echo "Can't read $file" >&2; exit 1; }
org() { docker compose exec -T orgask java -jar app.jar org "$@" < "$file"; }

shown="$(org preview)" || { echo "$shown"; exit 1; }
printf '%s\n' "$shown" | sed '/^Code: /d'
code="$(printf '%s\n' "$shown" | sed -n 's/^Code: //p')"
[ -n "$code" ] || exit 0
printf '\nApply this? [y/N] '
read -r answer || answer=""
case "$answer" in
  y|Y|yes) echo; org apply "$code" ;;
  *) echo "Nothing was changed." ;;
esac

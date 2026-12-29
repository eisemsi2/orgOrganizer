#!/bin/sh
# Finds overlapping, vague and contradicting charters in an org file before anyone asks a question (ADR-0028).
# It asks nobody and changes nothing. It needs Docker and the model's key in .env; OrgAsk doesn't have to run.
#   ./deploy/charters.sh org.yaml
set -eu
file="${1:?which file? For example: ./deploy/charters.sh org.yaml}"
[ -r "$file" ] || { echo "Can't read $file" >&2; exit 1; }
charters() { docker compose run --rm --no-deps -T orgask charters "$@" < "$file"; }

shown="$(charters estimate)" || { echo "$shown"; exit 1; }
printf '%s\n\nGo on? [y/N] ' "$shown"
read -r answer || answer=""
case "$answer" in
  y|Y|yes) echo; charters review ;;
  *) echo "Nothing was sent." ;;
esac

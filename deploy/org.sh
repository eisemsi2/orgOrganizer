#!/bin/sh
# Shows what an org file would change, asks, and applies it (ADR-0027). OrgAsk must be running (docker compose up -d).
# If you edited charters by hand, that goes into org.history.jsonl first. The database keeps which change each charter came
# from (ADR-0035).
#   ./deploy/org.sh org.yaml
# Without Docker: ORGASK_JAR=app/build/libs/app.jar, and ORGASK_DB_URL and the other database settings as for OrgAsk itself.
set -eu
file="${1:?which file? For example: ./deploy/org.sh org.yaml}"
[ -r "$file" ] || { echo "Can't read $file" >&2; exit 1; }
. "$(dirname "$0")/history.sh"
orgask() {
  if [ -n "${ORGASK_JAR:-}" ] && [ -n "${ORGASK_DB_URL:-}" ]; then java -jar "$ORGASK_JAR" "$@"
  else docker compose exec -T orgask java -jar app.jar "$@"; fi
}
org() { history_and_file | orgask org --history "$(history_size)" "$@"; }

shown="$(org preview)" || { printf '%s\n' "$shown"; exit 1; }
printf '%s\n' "$shown" | sed -e '/^Code: /d' -e '/^Edited: yes$/d'
code="$(printf '%s\n' "$shown" | sed -n 's/^Code: //p')"
edited="$(printf '%s\n' "$shown" | grep -x 'Edited: yes' || true)"

# Before the file is applied. Otherwise an edit could answer questions and never show up in the history.
record() {
  trap 'rm -f "$history.new"' EXIT
  name_yourself
  edits="$(history_and_file | orgask charters --history "$(history_size)" "$at" "$(encoded "$who")" edits)" \
    && printf '%s\n' "$edits" | next_history 2>/dev/null && mv -f "$history.new" "$history" \
    || printf "\n%s can't be written, so the history doesn't have your edits.\n" "$history"
}
if [ -z "$code" ]; then
  [ -n "$edited" ] || exit 0
  printf '\nKeep the charters as they are now in %s? [Y/n] ' "$history"
  read -r answer || answer=n
  case "$answer" in ""|y|Y|yes) record ;; esac
  exit 0
fi
printf '\nApply this? [y/N] '
read -r answer || answer=""
case "$answer" in
  y|Y|yes)
    [ -z "$edited" ] || record
    echo
    org apply "$code" ;;
  *) echo "Nothing was changed." ;;
esac

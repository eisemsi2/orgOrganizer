#!/bin/sh
# Shows what an org file would change, asks, and applies it (ADR-0027). OrgAsk must be running (docker compose up -d).
# If you edited charters by hand, that goes into org.history.jsonl first. The database keeps which change each charter came
# from (ADR-0035).
#   ./deploy/org.sh org.yaml
#   ./deploy/org.sh org.yaml erase     asks for words, and empties every old charter that says them, for good (ADR-0036)
# Without Docker: ORGASK_JAR=app/build/libs/app.jar, and ORGASK_DB_URL and the other database settings as for OrgAsk itself.
set -eu
file="${1:?which file? For example: ./deploy/org.sh org.yaml}"
[ -r "$file" ] || { echo "Can't read $file" >&2; exit 1; }
case "${2:-}" in ""|erase) ;; *) echo "$2 isn't a command. Do you mean  $0 $file erase ?" >&2; exit 1 ;; esac
. "$(dirname "$0")/history.sh"
orgask() {
  if [ -n "${ORGASK_JAR:-}" ] && [ -n "${ORGASK_DB_URL:-}" ]; then java -jar "$ORGASK_JAR" "$@"
  else docker compose exec -T orgask java -jar app.jar "$@"; fi
}
org() { history_and_file | orgask org --history "$(history_size)" "$@"; }

one_line() { tr -s '[:space:]' ' ' | sed -e 's/^ //' -e 's/ $//'; }
# The files here that say what was typed. Copies of the old file also have people and addresses, so this deletes none of them.
name_files() {
  still=""
  for other in "$file"* "$history"; do
    if [ -f "$other" ] && one_line < "$other" | grep -qiwF -e "$(printf '%s' "$said" | one_line)"; then still="$still
  $other"; fi
  done
  [ -z "$still" ] || printf '\nThese files still say it. Change or delete them yourself:%s\n' "$still"
}
if [ "${2:-}" = erase ]; then
  if [ -s "$history" ]; then
    { [ -r "$history" ] && [ -w "$history" ] && [ -w "$(dirname "$history")" ]; } || { echo "Can't change $history" >&2; exit 1; }
  fi
  printf 'What has to go? Type it as it was written, for example a phone number > '
  read -r said || said=""
  case "$said" in *[![:space:]]*) ;; *) printf '\nNothing was erased.\n'; exit 0 ;; esac
  words="$(encoded "$said")"
  shown="$(org erase "$words")" || { printf '\n%s\n' "$shown"; exit 1; }
  printf '\n%s\n' "$(printf '%s\n' "$shown" | sed '/^Code: /d')"
  code="$(printf '%s\n' "$shown" | sed -n 's/^Code: //p')"
  [ -n "$code" ] || { name_files; exit 0; }
  printf '\nErase all of this for good? [y/N] '
  read -r answer || answer=""
  case "$answer" in y|Y|yes) echo ;; *) printf '\nNothing was erased.\n'; exit 0 ;; esac
  trap 'rm -f "$history.new"' EXIT
  if [ -s "$history" ]; then   # first, so that on a full disk nothing has gone yet
    left="$(history_and_file | orgask charters --history "$(history_size)" "$at" "" erase "$words")" \
      && printf '%s\n' "$left" | next_history 2>/dev/null || { echo "$history can't be written. Nothing was erased."; exit 1; }
  fi
  org erase "$words" "$code"
  if [ -s "$history" ] && ! cmp -s "$history" "$history.new"; then
    mv -f "$history.new" "$history"
    echo "Erased it in $history, too."
  fi
  name_files
  printf '\nNot erased: answers that were already given, backups, Git, and copies in other places.\n'
  exit 0
fi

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

#!/bin/sh
# Writes the charters that are missing in an org file, from one line that you say about each position (ADR-0030). Then it finds
# overlapping, vague and contradicting ones before anyone asks a question (ADR-0028). It suggests changes and tests each of
# them, and you pick which ones go into the file (ADR-0029). For questions that an agent can't answer from its charter, it asks
# you for the answer (ADR-0031). It asks nobody else.
# It needs Docker and the model's key in .env; OrgAsk doesn't have to run.
#   ./deploy/charters.sh org.yaml
# Without Docker: ORGASK_JAR=app/build/libs/app.jar and the key in the environment.
set -eu
file="${1:?which file? For example: ./deploy/charters.sh org.yaml}"
# Before it costs anything: can the file be changed, and a copy put next to it?
[ -r "$file" ] && [ -w "$file" ] || { echo "Can't read and change $file" >&2; exit 1; }
[ -w "$(dirname "$file")" ] || { echo "Can't put a copy of the old file into $(dirname "$file")" >&2; exit 1; }
export COMPOSE_PROGRESS=quiet   # no lines about containers between the results
charters() {
  if [ -n "${ORGASK_JAR:-}" ]; then java -jar "$ORGASK_JAR" charters "$@" < "$file"
  else docker compose run --rm --no-deps -T orgask charters "$@" < "$file"; fi
}
result="$(mktemp)" seen="$(mktemp)" changed=""
trap 'rm -f "$result" "$seen"' EXIT
write() {   # puts the result into the file, and the old file next to it
  old="$file.$(date +%Y%m%d-%H%M%S)"
  while [ -e "$old" ]; do old="$old+"; done
  cp -p "$file" "$old"
  cat "$result" > "$file"   # keeps the file's owner and rights
  changed=yes
}
encoded() { printf '%s' "$1" | base64 | tr -d '\n'; }   # so that ü arrives as ü in any terminal

# propose <command> <words>: shows what comes out and writes it after a yes. Otherwise $wrote is empty and $failed says why.
propose() {
  wrote="" failed=0
  while :; do
    cp "$file" "$seen"
    until charters "$@" > "$result"; do
      printf '\nTry again with the same lines? [Y/n] '
      read -r answer || answer=n
      case "$answer" in ""|y|Y|yes) echo ;; *) failed=1; return 0 ;; esac
      cp "$file" "$seen"
    done
    printf '\nWrite this into %s? You can still change it there. [Y/n] ' "$file"
    read -r answer || answer=n
    case "$answer" in ""|y|Y|yes) ;; *) return 0 ;; esac
    if cmp -s "$file" "$seen"; then break; fi
    printf '\nSomebody has changed %s in the meantime, so nothing was written. Once more with that file:\n\n' "$file"
  done
  write
  wrote=yes
  echo "The file from before is $old"
}

shown="$(charters estimate)" || { echo "$shown"; exit 1; }
printf '%s\n\nGo on? [y/N] ' "$shown"
read -r answer || answer=""
case "$answer" in
  y|Y|yes) echo ;;
  *) echo "Nothing was sent."; exit 0 ;;
esac

case "$shown" in *"no charter yet."*)
  missing="$(charters missing)" || { echo "$missing"; exit 1; }
  echo "What do people come to these positions for? One line each, in your own words."
  echo "Just press Enter if you don't know, or if a position only leads the ones below it."
  case "$missing" in *"(agent"*) echo "An agent knows only what you write here, so add the facts it needs." ;; esac
  set --
  said=""
  while IFS= read -r position <&3; do   # the list comes from 3, so that your lines can come from the terminal
    printf '  %s > ' "$position"
    read -r line || line=""
    case "$line" in *[![:space:]]*) said=yes ;; esac
    set -- "$@" "$(encoded "$line")"
  done 3<<LIST
$missing
LIST
  echo
  [ -n "$said" ] || { echo "Nothing was changed."; exit 0; }
  propose draft "$@"
  [ -n "$wrote" ] || { echo "Nothing was changed."; exit "$failed"; }
  echo
  if [ -n "$(charters missing)" ]; then
    echo "The review needs all charters. Run this again when you know the missing ones."
    exit 0
  fi ;;
esac

# A pipe hides whether the first command failed, so that is written down.
{ charters suggest || echo "Failed: "; } | tee "$result" | sed -e '/^Code: /d' -e '/^Ask: /d' -e '/^Failed: $/d'
if grep -q '^Failed: $' "$result"; then exit 1; fi
code="$(sed -n 's/^Code: //p' "$result")"
asks="$(sed -n 's/^Ask: //p' "$result")"

while [ -n "$code" ]; do
  printf '\nWhich of these should go into %s? [all, numbers such as 1 3, or Enter for none] ' "$file"
  read -r picked || picked=""
  [ -n "$picked" ] || { echo "Nothing was changed."; break; }
  if charters apply "$code" "$picked" > "$result"; then
    write
    echo "The file from before is $old"
    break
  fi
done

failed=0
if [ -n "$asks" ]; then
  printf '\nNo agent can answer these questions yet. What is the answer? One line each, or just Enter to leave one open.\n'
  echo "The agent can tell it to everyone who asks, so write nothing confidential."
  tab="$(printf '\t')"
  set --
  said=""
  while IFS="$tab" read -r title question <&3; do
    printf '\n  %s: %s\n  > ' "$title" "$question"
    read -r line || line=""
    case "$line" in *[![:space:]]*) said=yes ;; esac
    set -- "$@" "$(encoded "$title")" "$(encoded "$question")" "$(encoded "$line")"
  done 3<<LIST
$asks
LIST
  echo
  if [ -n "$said" ]; then
    propose know "$@"
    [ -n "$wrote" ] || echo "No answer was written down."
  fi
fi
[ -z "$changed" ] || printf '\nLoad the new file with ./deploy/org.sh %s\n' "$file"
exit "$failed"

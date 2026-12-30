#!/bin/sh
# Writes the org file from a list of your people if there is none yet (ADR-0033), and the charters that are missing in one, from
# one line that you say about each position (ADR-0030). Then it finds overlapping, vague and contradicting ones before anyone asks
# a question (ADR-0028). If several positions get the same questions, you decide who answers (ADR-0032). It suggests changes and
# tests each of them, and you pick which ones go into the file (ADR-0029). For questions that an agent can't answer from its
# charter, it asks you for the answer (ADR-0031). It asks nobody else. What it changes is kept in org.history.jsonl next to the file,
# with your name from Git, the reason and the test results, so that you can go back (ADR-0034).
# It needs Docker and the model's key in .env; OrgAsk doesn't have to run.
#   ./deploy/charters.sh org.yaml              a new file, or one that you have
#   ./deploy/charters.sh org.yaml list.txt     a new file, with the list from a file instead of pasted
#   ./deploy/charters.sh org.yaml where "Who approves a refund?"     only shows where this question would go
#   ./deploy/charters.sh org.yaml history      what has changed, and history 3 shows everything about change 3
#   ./deploy/charters.sh org.yaml restore 2    brings back the charters as they were after change 2
# Without Docker: ORGASK_JAR=app/build/libs/app.jar and the key in the environment.
set -eu
file="${1:?which file? For example: ./deploy/charters.sh org.yaml}"
from="$file" question="" look=""
history="${file%.yaml}"
history="${history%.yml}.history.jsonl"
at="$(date +%Y-%m-%dT%H:%M:%S%z | sed 's/..$/:&/')" who=""
case "${2:-}" in
  where)
    shift 2
    question="$*"
    [ -n "$question" ] || { echo "Which question? For example: $0 $file where \"Who approves a refund?\"" >&2; exit 1; } ;;
  history|restore)
    look="$2" number="${3:-}"
    case "$look $number" in
      "restore "|*" "*[!0-9]*) echo "Which change? For example: $0 $file $look 2" >&2; exit 1 ;;
    esac ;;
esac
[ -z "$question$look" ] || [ -r "$file" ] || { echo "Can't read $file" >&2; exit 1; }
export COMPOSE_PROGRESS=quiet   # no lines about containers between the results
orgask() {
  if [ -n "${ORGASK_JAR:-}" ]; then java -jar "$ORGASK_JAR" "$@"
  else docker compose run --rm --no-deps -T orgask "$@"; fi
}
charters() { orgask charters "$@" < "$from"; }
# The same with the history. It comes before the file, on the way in and, if the command changes the file, on the way out.
recorded() {
  if [ -e "$history" ]; then cat "$history" "$file"; else cat "$file"; fi \
    | orgask charters --history "$(if [ -e "$history" ]; then wc -c < "$history" | tr -d ' '; else echo 0; fi)" "$at" "$(encoded "$who")" "$@"
}
result="$(mktemp)" seen="$(mktemp)" new="$(mktemp)" changed=""
trap 'rm -f "$result" "$seen" "$new" "$history.new"; [ -z "${pasting:-}" ] || drop_rest' EXIT
# What is left of a paste when this stops would go to your shell, which would run it line by line.
drop_rest() {
  [ -t 0 ] || return 0
  terminal="$(stty -g)" && stty -icanon -echo min 0 time 3 && cat > /dev/null
  stty "$terminal"
}
write() {   # puts the result into the file and the history, and the old file next to it. The first empty line is between them.
  old="$file.$(date +%Y%m%d-%H%M%S)"
  while [ -e "$old" ]; do old="$old+"; done
  cp -p "$file" "$old"
  awk '$0 == "" { exit } { print }' "$result" | next_history
  awk 'found { print } $0 == "" { found = 1 }' "$result" > "$file"   # keeps the file's owner and rights
  mv -f "$history.new" "$history"
  changed=yes
}
# Prepares the history next to the old one, so that a full disk can't destroy that. Whoever can't read the file can't read this either.
next_history() {
  if [ -e "$history" ]; then cp -p "$history" "$history.new"; else cp -p "$file" "$history.new"; fi
  cat > "$history.new"
}
encoded() { printf '%s' "$1" | base64 | tr -d '\n'; }   # so that ü arrives as ü in any terminal

if [ -n "$question" ]; then
  charters where "$(encoded "$question")"
  exit
fi
if [ "$look" = history ]; then
  recorded history ${number:+"$number"}
  exit
fi

# Before it costs anything: can the file be changed, and a copy put next to it?
[ ! -e "$file" ] || { [ -r "$file" ] && [ -w "$file" ]; } || { echo "Can't read and change $file" >&2; exit 1; }
[ ! -e "$history" ] || { [ -r "$history" ] && [ -w "$history" ]; } || { echo "Can't read and change $history" >&2; exit 1; }
[ ! -e "$file" ] || [ -z "${2:-}" ] || [ -n "$look" ] || { echo "$file is there already. A list is only for a new file, because it would replace your charters." >&2; exit 1; }
[ -z "${2:-}" ] || [ -n "$look" ] || [ -r "$2" ] || { echo "Can't read $2" >&2; exit 1; }
[ -w "$(dirname "$file")" ] || { echo "Can't put a copy of the old file into $(dirname "$file")" >&2; exit 1; }

# The name that the history shows. Whoever can read the file sees it.
name_yourself() {
  who="$(git -C "$(dirname "$file")" config user.name 2>/dev/null)" || who=""
  [ -z "$who" ] || return 0
  printf 'Your name, for the history of changes in %s > ' "$history"
  read -r who || who=""
}
if [ "$look" = restore ]; then
  name_yourself
  echo
  while :; do
    cp "$file" "$seen"
    recorded restore "$number" > "$result" || exit 1
    printf '\nWrite this into %s? [y/N] ' "$file"
    read -r answer || answer=""
    case "$answer" in y|Y|yes) ;; *) echo "Nothing was changed."; exit 0 ;; esac
    if cmp -s "$file" "$seen"; then break; fi
    printf '\nSomebody has changed %s in the meantime, so nothing was written. Once more with that file:\n\n' "$file"
  done
  write
  printf 'The file from before is %s\n\nLoad the new file with ./deploy/org.sh %s\n' "$old" "$file"
  exit 0
fi

# propose <command> <words>: shows what comes out and writes it after a yes. Otherwise $wrote is empty and $failed says why.
propose() {
  wrote="" failed=0
  while :; do
    cp "$file" "$seen"
    until recorded "$@" > "$result"; do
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

quoted() { printf '"%s"' "$(printf '%s' "$1" | tr '\t\r' '  ' | sed 's/[\\"]/\\&/g')"; }   # as a text in YAML
# yes_again <question>: Enter means yes, and no answer at all means no
yes_again() {
  printf '\n%s [Y/n] ' "$1"
  read -r answer || answer=n
  case "$answer" in ""|y|Y|yes) echo ;; *) return 1 ;; esac
}

# too_long <line>: nearly as long as a terminal can take. From 1024 bytes on, macOS takes nothing more at all, not even Enter, and
# this can't notice it. Linux cuts a line off at 4095.
too_long() { [ "$(printf '%s' "$1" | wc -c)" -ge 1000 ]; }

# start <list file or nothing>: writes a new org file from a list of people. Until it's right, everything is in $new.
start() {
  pasting=yes
  printf 'There is no %s yet. A list of your people is enough to write it.\n\nWhat is your company called? > ' "$file"
  read -r company || company=""
  case "$company" in *[![:space:]]*) ;; *) echo "Nothing was written."; exit 0 ;; esac
  model="$(sed -n '/^model:/,/^$/p' "$(dirname "$0")/org.example.yaml")"
  printf '\nOrgAsk needs a model. The example uses this one:\n\n%s\n\nPress Enter to take it, or type the address (url) of another one > ' "$(printf '%s\n' "$model" | sed 1d)"
  read -r url || url=""
  if [ -n "$url" ]; then
    printf '  What is its key called in .env? Not the key itself. > '; read -r key || key=""
    printf '  Which model answers for agents? > '; read -r agents || agents=""
    printf '  Which model chooses whom to ask? A small one is enough. > '; read -r routing || routing=""
    model="$(printf 'model:\n  url: %s\n  key: %s\n  agents: %s\n  routing: %s' "$(quoted "$url")" "$(quoted "env:$key")" "$(quoted "$agents")" "$(quoted "$routing")")"
  fi
  printf 'company: %s\n%s\n' "$(quoted "$company")" "$model" > "$new"
  from="$new"
  before="$(charters org)" || { printf '\n%s\n' "$before"; exit 1; }
  printf '\n%s\n' "$before"
  if [ -n "$1" ]; then
    printf '\nSend %s? [y/N] ' "$1"
    read -r answer || answer=""
    case "$answer" in y|Y|yes) ;; *) echo "Nothing was sent."; exit 0 ;; esac
    list="$(cat "$1")"
  else
    printf '\nPaste your people and positions: a table, an outline or sentences. Say who leads whom, and where an agent answers.\n'
    printf 'With paragraphs longer than five lines, which a terminal may not take, save it in a file and run this instead: %s %s list.txt\n' "$0" "$file"
    printf 'End with a line that only has a dot.\n\n'
    list=""
    while IFS= read -r line || [ -n "$line" ]; do
      [ "$line" != . ] || break
      if too_long "$line"; then
        printf '\nOne line is so long that your terminal may have cut it off. Save the list in a file, and run:\n  %s %s list.txt\n' "$0" "$file"
        exit 1
      fi
      list="$list$line
"
    done
  fi
  set -- "$(encoded "$list")"
  while :; do
    echo
    until charters org "$@" > "$result"; do
      yes_again "Try again with the same list?" || { echo "Nothing was written."; exit 1; }
    done
    while :; do
      printf '\nIs something wrong? Say it in your own words. If not, press Enter. > '
      read -r answer || { printf '\nNothing was written.\n'; exit 0; }
      too_long "$answer" || break
      printf '\nThat line is so long that your terminal may have cut it off. Say it in fewer words.\n'
    done
    case "$answer" in *[![:space:]]*) set -- "$@" "$(encoded "$answer")" ;; *) break ;; esac
  done
  cat "$result" > "$new"

  people="$(charters emails)"
  while [ -n "$people" ]; do
    printf '\nWhat are their email addresses? Slack finds people by them. Press Enter if you do not know one yet.\n'
    set --
    unknown=""
    while IFS= read -r person <&3; do
      printf '  %s > ' "$person"
      read -r line || line=""
      case "$line" in *[![:space:]]*) ;; *) unknown="${unknown:+$unknown, }$person" ;; esac
      set -- "$@" "$(encoded "$line")"
    done 3<<LIST
$people
LIST
    if charters emails "$@" > "$result"; then
      cat "$result" > "$new"
      [ -z "$unknown" ] || printf '\nStill missing, and needed before you load the file: %s\n' "$unknown"
      break
    fi
  done
  [ ! -e "$file" ] || { printf '\nSomebody has written %s in the meantime, so nothing was changed.\n' "$file"; exit 1; }
  cat "$new" > "$file"
  from="$file" changed=yes pasting=""
  printf '\nWrote %s. You can change it there at any time.\n\n' "$file"
}
[ -e "$file" ] || start "${2:-}"

shown="$(recorded estimate)" || { echo "$shown"; exit 1; }
printf '%s\n\nGo on? [y/N] ' "$shown"
read -r answer || answer=""
case "$answer" in
  y|Y|yes) name_yourself; echo ;;
  *) [ -n "$changed" ] && echo "Your file is written, but its charters weren't tested. Run this again when you want to." || echo "Nothing was sent."; exit 0 ;;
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
  # Without a word there may still be charters to write: a manager's comes from the positions below. That needs no model.
  if [ -z "$said" ] && ! charters draft "$@" > /dev/null 2> "$seen"; then
    cat "$seen"
    echo "Nothing was changed."
    exit 0
  fi
  propose draft "$@"
  [ -n "$wrote" ] || { echo "Nothing was changed."; exit "$failed"; }
  echo
  if [ -n "$(charters missing)" ]; then
    echo "The review needs all charters. Run this again when you know the missing ones."
    exit 0
  fi ;;
esac

# suggest <words>: shows what comes out, except for the lines that are for this script. A pipe hides whether the first command
# failed, so that is written down, and $failed says it.
suggest() {
  { recorded suggest "$@" || echo "Failed: "; } | tee "$result" \
    | sed -e '/^History: /d' -e '/^Code: /d' -e '/^Ask: /d' -e '/^Decide: /d' -e '/^Others: /d' -e '/^Choose: /d' -e '/^State: /d' -e '/^Failed: $/d'
  failed=0
  if grep -q '^Failed: $' "$result"; then failed=1; fi
  if grep -q '^History: ' "$result"; then   # what the review has measured
    sed -n 's/^History: //p' "$result" | next_history
    mv -f "$history.new" "$history"
  fi
}
# choose <titles>: asks who answers. $owner is empty to leave it as it is.
choose() {
  owner=""
  while :; do
    printf '\n  > '
    read -r answer || answer=""
    case "$answer" in
      "") return 0 ;;
      *[!0-9]*) owner="$(printf '%s\t%s' "$1" "$others" | tr '\t' '\n' | grep -ixF -e "$answer" | head -n 1)" ;;
      *) owner="$(printf '%s\n' "$1" | cut -f "$answer" 2>/dev/null)" || owner="" ;;
    esac
    [ -z "$owner" ] || return 0
    echo "  Type a number from the list, the title of another position, or just press Enter."
    echo "  Whoever is above one of these gets the question first anyway, so they can't be chosen."
  done
}

suggest
[ "$failed" = 0 ] || exit 1
asks="$(sed -n 's/^Ask: //p' "$result")"
state="$(sed -n 's/^State: //p' "$result")"
if [ -n "$state" ]; then
  printf '\nOnly you can decide this. Type a number, the title of another position, or just press Enter to leave it as it is.\n'
  sed -n -e '/^Decide: /p' -e '/^Others: /p' -e '/^Choose: /p' "$result" > "$seen"
  others=""
  set --
  while IFS= read -r line <&3; do
    case "$line" in
      "Decide: "*) printf '\n%s' "${line#Decide: }" ;;
      "Others: "*) others="${line#Others: }" ;;
      "Choose: "*) choose "${line#Choose: }"; set -- "$@" "$(encoded "$owner")" ;;
    esac
  done 3< "$seen"
  printf '\n\n'
  suggest "$state" "$@"
  while [ "$failed" = 1 ]; do
    printf '\nTry again with the same decisions? [Y/n] '
    read -r answer || answer=n
    case "$answer" in ""|y|Y|yes) echo ;; *) exit 1 ;; esac
    suggest "$state" "$@"
  done
fi
code="$(sed -n 's/^Code: //p' "$result")"

while [ -n "$code" ]; do
  printf '\nWhich of these should go into %s? [all, numbers such as 1 3, or Enter for none] ' "$file"
  read -r picked || picked=""
  [ -n "$picked" ] || { echo "Nothing was changed."; break; }
  if recorded apply "$code" "$picked" > "$result"; then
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
load="Load"
[ -z "${unknown:-}" ] || load="Add the missing addresses, then load"
[ -z "$changed" ] || printf '\n%s the new file with ./deploy/org.sh %s\n' "$load" "$file"
exit "$failed"

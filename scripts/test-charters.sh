#!/bin/sh
# Tests what deploy/charters.sh does around the Java command: the questions, trying again, and what gets written.
# A small stand-in plays the command, so this needs neither Docker nor Java nor a model.
#   ./scripts/test-charters.sh
set -eu
cd "$(dirname "$0")/.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir "$work/bin"
cat > "$work/bin/java" <<'J'
#!/bin/sh
# java -jar app.jar charters <command> [words...] < org.yaml
shift 3
file="$(cat)"
command="$1"; shift
{ printf '%s' "$command"
  for word in "$@"; do
    [ "$command" != draft ] || word="$(printf '%s' "$word" | python3 -c 'import base64, sys; sys.stdout.buffer.write(base64.b64decode(sys.stdin.read()))')"
    printf ' [%s]' "$word"
  done; echo; } >> "$CALLS"
case "$command" in
  estimate) echo "2 positions."; case "$file" in *empty*) echo; echo "2 positions have no charter yet. More words." ;; esac ;;
  missing) case "$file" in *empty*) printf 'CTO (Priya)\nBot (agent)\n' ;; esac ;;
  draft) echo "the charters" >&2
         if [ -e "$FAIL" ]; then rm "$FAIL"; echo "no network" >&2; exit 1; fi
         # Somebody changes the file while the person reads
         if [ -e "$FAIL.edit" ]; then rm "$FAIL.edit"; echo "empty, edited" > "$EDITED"; fi
         case " $* " in *'  '*) echo "$file, half empty" ;; *) echo "finished from $file" | tr a-z A-Z ;; esac ;;
  suggest) echo "a review"; [ -z "${CODE:-}" ] || echo "Code: $CODE" ;;
  apply) [ "$2" = 1 ] || { echo "Pick again" >&2; exit 2; }; echo "picked" ;;
esac
J
chmod +x "$work/bin/java"
export PATH="$work/bin:$PATH" ORGASK_JAR=app.jar CALLS="$work/calls" FAIL="$work/fail" EDITED="$work/org.yaml"
file="$work/org.yaml"
failed=0

# run <what the file says> <what the person types>
run() {
  rm -f "$work"/org.yaml* "$CALLS"
  echo "$1" > "$file"
  code=0
  shown="$(printf "$2" | ./deploy/charters.sh "$file" 2>&1)" || code=$?
  calls="$(cat "$CALLS")"
  copies="$(find "$work" -name 'org.yaml.*' | wc -l | tr -d ' ')"
}
# is <what> <expected> <found>
is() {
  if [ "$2" = "$3" ]; then echo "PASS $1"; else printf 'FAIL %s\n  expected: %s\n  found:    %s\n' "$1" "$2" "$3"; failed=1; fi
}
says() { case "$shown" in *"$2"*) echo "PASS $1" ;; *) echo "FAIL $1"; echo "$shown" | sed 's/^/  /'; failed=1 ;; esac; }

run complete 'y\n'
is "a complete file is reviewed without any question" "estimate
suggest" "$calls"
is "and stays as it is" "complete 0" "$(cat "$file") $copies"

run empty 'n\n'
is "without a yes nothing is sent" "estimate" "$calls"

run empty 'y\nouts, "tech" & $HOME *\n  ü, a\\b  \n\n'
is "each line arrives as it was typed" 'estimate
missing
draft [outs, "tech" & $HOME *] [ü, a\b]
missing
suggest' "$calls"
is "Enter writes them, and the old file stays" "FINISHED FROM EMPTY 1 empty" "$(cat "$file") $copies $(cat "$file".*)"
says "it says who has to answer" "CTO (Priya) >"
says "an agent needs facts" "add the facts it needs"

run empty 'y\ntech\nalerts\nn\n'
is "no means no" "empty 0" "$(cat "$file") $copies"
is "and then there is no review" "0" "$(grep -c suggest "$CALLS" || true)"

touch "$FAIL"
run empty 'y\ntech\nalerts\ny\ny\n'
is "after a failure it tries again with the same lines" "2" "$(grep -c '^draft \[tech\] \[alerts\]$' "$CALLS")"
is "and goes on" "FINISHED FROM EMPTY 0" "$(cat "$file") $code"
touch "$FAIL"
run empty 'y\ntech\nalerts\nn\n'
is "or stops with the file as it was" "empty 0 1" "$(cat "$file") $copies $code"

touch "$FAIL"
run empty 'y\ntech\nalerts\n'
is "whoever leaves at that question gets no second try" "empty 0 1" "$(cat "$file") $copies $code"
run empty 'y\ntech\nalerts\n'
is "and leaving isn't a yes" "empty 0 0" "$(cat "$file") $copies $code"

touch "$FAIL.edit"
run empty 'y\ntech\nalerts\ny\ny\n'
is "a change made in the meantime isn't lost" "FINISHED FROM EMPTY, EDITED 1" "$(cat "$file") $copies"
says "and it's said" "has changed $file in the meantime"
touch "$FAIL.edit"
run empty 'y\ntech\nalerts\ny\nn\n'
is "also not after a no" "empty, edited 0" "$(cat "$file") $copies"

run empty 'y\ntech\n\ny\n'
is "an empty line leaves one open, and the rest is written" "empty, half empty 0" "$(cat "$file") $code"
says "the review waits for all of them" "Run this again when you know the missing ones."
is "so it isn't started" "0" "$(grep -c suggest "$CALLS" || true)"

run empty 'y\n\n  \n'
is "without any line nothing is asked or changed" "estimate
missing empty 0" "$calls $(cat "$file") $copies"

export CODE=abc
run complete 'y\n9\n1\n'
is "a pick that isn't on the list is asked again" "estimate
suggest
apply [abc] [9]
apply [abc] [1]" "$calls"
is "and the picked change is written" "picked 1 complete" "$(cat "$file") $copies $(cat "$file".*)"
case "$shown" in *"Code:"*) echo "FAIL the code is shown"; failed=1 ;; *) echo "PASS nobody sees the code" ;; esac

exit $failed

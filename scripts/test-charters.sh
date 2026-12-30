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
    case "$command $word" in "suggest STATE") printf ' STATE'; continue ;; suggest*|draft*|know*) ;; *) printf ' [%s]' "$word"; continue ;; esac
    word="$(printf '%s' "$word" | python3 -c 'import base64, sys; sys.stdout.buffer.write(base64.b64decode(sys.stdin.read()))')"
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
  suggest) if [ "$#" -gt 0 ]; then
             if [ -e "$FAIL" ]; then rm "$FAIL"; echo "no network"; exit 1; fi
             echo "the changes"; [ -z "${CODE:-}" ] || echo "Code: $CODE"
             exit 0
           fi
           echo "a review"
           if [ -n "${DECIDE:-}" ]; then
             printf 'Decide: Who answers *refunds*?\nDecide:   1  Sales \\n team\nOthers: IT desk\tLab\nChoose: Sales \\n team\tSupport\n'
             printf 'Decide: Who answers news?\nOthers: \nChoose: A\tB\nDecide: 3 more.\nState: STATE\n'
           elif [ -n "${CODE:-}" ]; then echo "Code: $CODE"; fi
           [ -z "${ASK:-}" ] || printf 'Ask: IT desk\tWhat if "it" is *?\nAsk: Bot\tHow \\n long?\n' ;;
  know) echo "the facts" >&2
        if [ -e "$FAIL" ]; then rm "$FAIL"; echo "no network" >&2; exit 1; fi
        if [ -e "$FAIL.edit" ]; then rm "$FAIL.edit"; echo "edited" > "$EDITED"; fi
        echo "$file with facts" ;;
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

unset CODE

export ASK=yes
run complete 'y\nTurn it "off" & on \\n *\n  ü \n\n'
is "answers arrive as they were typed, with their question" 'estimate
suggest
know [IT desk] [What if "it" is *?] [Turn it "off" & on \n *] [Bot] [How \n long?] [ü]' "$calls"
is "and are written after a yes" "complete with facts 1 complete" "$(cat "$file") $copies $(cat "$file".*)"
says "it shows who was asked" 'IT desk: What if "it" is *?'
says "and how to load it" "./deploy/org.sh $file"
case "$shown" in *"Ask:"*) echo "FAIL the list for the script is shown"; failed=1 ;; *) echo "PASS nobody sees the list for the script" ;; esac

run complete 'y\n\nyes\n\n'
is "Enter leaves a question open" "know [IT desk] [What if \"it\" is *?] [] [Bot] [How \\n long?] [yes]" "$(grep '^know' "$CALLS")"

run complete 'y\n\n \n'
is "without an answer nothing happens" "estimate
suggest complete 0 0" "$calls $(cat "$file") $copies $code"

run complete 'y\non\noff\nn\n'
is "a no keeps the file" "complete 0 0" "$(cat "$file") $copies $code"
run complete 'y\non\noff\n'
is "leaving isn't a yes here either" "complete 0 0" "$(cat "$file") $copies $code"

touch "$FAIL"
run complete 'y\non\noff\ny\n\n'
is "after a failure the answers are still there" "2 complete with facts 0" "$(grep -c '\[on\].*\[off\]$' "$CALLS") $(cat "$file") $code"

touch "$FAIL.edit"
run complete 'y\non\noff\n\n\n'
is "a change made in the meantime isn't lost here either" "edited with facts 1" "$(cat "$file") $copies"

export CODE=abc
run complete 'y\n1\non\noff\n\n'
is "changes first, then the facts" "picked with facts 0" "$(cat "$file") $code"
is "with a copy of each step" "complete picked" "$(cat "$file".* | sort | tr '\n' ' ' | sed 's/ $//')"
run complete 'y\n\non\noff\n\n'
is "no change picked, but facts given" "complete with facts 0" "$(cat "$file") $code"
run complete 'y\n1\n\n\n'
is "a change picked, but no facts given" "picked 0" "$(cat "$file") $code"
says "it still says how to load the change" "./deploy/org.sh $file"

unset CODE ASK

export DECIDE=yes
run complete 'y\n1\n2\n'
is "a number picks who answers" 'estimate
suggest
suggest STATE [Sales \n team] [B]' "$calls"
says "it shows what is to decide" "Who answers *refunds*?"
says "and what comes later" "3 more."
says "then it goes on" "the changes"
case "$shown" in *Decide:*|*Others:*|*Choose:*|*State:*) echo "FAIL the words for the script are shown"; failed=1 ;; *) echo "PASS nobody sees the words for the script" ;; esac

run complete 'y\nit DESK\n\n'
is "or a title, and Enter leaves it" "suggest STATE [IT desk] []" "$(tail -1 "$CALLS")"
run complete 'y\n0\n3\n99999999999999999999\nLegal\nIT\n.*\n-e\n 2 \n  \n'
is "anything else is asked again" "suggest STATE [Support] []" "$(tail -1 "$CALLS")"
is "each time" "7" "$(printf '%s\n' "$shown" | grep -c 'Type a number from the list')"

run complete 'y\n1\n'
is "whoever leaves decides nothing more" "suggest STATE [Sales \\n team] []" "$(tail -1 "$CALLS")"

touch "$FAIL"
run complete 'y\n1\n2\ny\n'
is "after a failure the decisions are still there" "2 0" "$(grep -c 'STATE \[Sales' "$CALLS") $code"
touch "$FAIL"
run complete 'y\n1\n2\nn\n'
is "or it stops" "1 1 complete 0" "$(grep -c 'STATE \[Sales' "$CALLS") $code $(cat "$file") $copies"

export CODE=abc ASK=yes
run complete 'y\n1\n2\n1\non\noff\n\n'
is "decisions, then changes, then facts" "picked with facts 0" "$(cat "$file") $code"

exit $failed

#!/bin/sh
# Tests what deploy/charters.sh and deploy/org.sh do around the Java command: the questions, trying again, and what gets written.
# A small stand-in plays the command, so this needs neither Docker nor Java nor a model.
#   ./scripts/test-charters.sh
set -eu
cd "$(dirname "$0")/.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir "$work/bin"
cat > "$work/bin/java" <<'J'
#!/bin/sh
# java -jar app.jar charters <command> [words...] < org.yaml, or with the history before both
if [ "$3" = org ]; then   # java -jar app.jar org --history <size> preview | apply <code> | erase <words> [code]
  shift 3
  lines="$(dd bs=1 count="$2" 2>/dev/null)"; shift 2
  file="$(cat)"
  if [ "$1" = erase ]; then
    printf '%s\n' "erase [$(printf '%s' "$2" | python3 -c 'import base64, sys; sys.stdout.buffer.write(base64.b64decode(sys.stdin.read()))')] ${3:-} [$lines]" >> "$CALLS"
    case "$file ${3:-}" in
      *inuse*) echo "Nothing was changed."; echo "  Support still says this"; exit 1 ;;
      *clean*) echo "Nothing old says this." ;;
      *late*c1) echo "Nothing was changed."; exit 1 ;;
      *c1) echo "Erased 2 texts in the database." ;;
      *) echo "These say it:"; echo "Code: c1" ;;
    esac
    exit 0
  fi
  printf '%s\n' "org $* [$lines]" >> "$CALLS"
  case "$1 $file" in
    *broken*) echo "Nothing was changed."; exit 1 ;;
    *same*) echo "Nothing to change" ;;
    *late*) echo "Nothing to change"; echo "Edited: yes" ;;
    preview*) echo "what changes"; echo "Code: c1"; case "$lines" in *edits*) ;; *) echo "Edited: yes" ;; esac ;;
    apply*) echo "Applied it." ;;
  esac
  exit 0
fi
shift 3
lines="" recording=""
if [ "$1" = --history ]; then
  recording=yes
  lines="$(dd bs=1 count="$2" 2>/dev/null)"
  printf '%s %s\n' "$3" "$(printf '%s' "$4" | python3 -c 'import base64, sys; sys.stdout.buffer.write(base64.b64decode(sys.stdin.read()))')" > "$CALLS.run"
  shift 4
fi
file="$(cat)"
command="$1"; shift
# The history so far with one more line, and an empty line
record() { if [ -n "$recording" ]; then [ -z "$lines" ] || printf '%s\n' "$lines"; printf '{"%s":"\\n"}\n\n' "$command"; fi; }
{ printf '%s' "$command"
  for word in "$@"; do
    case "$command $word" in "suggest STATE") printf ' STATE'; continue ;; suggest*|draft*|know*|org*|emails*|where*|erase*) ;; *) printf ' [%s]' "$word"; continue ;; esac
    word="$(printf '%s' "$word" | python3 -c 'import base64, sys; sys.stdout.buffer.write(base64.b64decode(sys.stdin.read()))')"
    printf ' [%s]' "$word"
  done; echo; } >> "$CALLS"
case "$command" in
  estimate) echo "2 positions."; case "$file" in *empty*) echo; echo "2 positions have no charter yet. More words." ;; esac ;;
  org) if [ "$#" = 0 ]; then [ -z "${NOKEY:-}" ] || { echo "KEY isn't set"; exit 1; }; echo "Your list goes to a provider."; echo "$file" > "$CALLS.start"; exit 0; fi
       if [ -e "$FAIL" ]; then rm "$FAIL"; echo "no network" >&2; exit 1; fi
       echo "tree $#" >&2; echo "complete, noemail" ;;
  emails) case "$file" in *noemail*) [ "$#" -gt 0 ] || printf 'Ann * Ash\nBo\n' ;; esac
          [ "$#" = 0 ] || case "$(printf '%s' "$1" | python3 -c 'import base64, sys; sys.stdout.buffer.write(base64.b64decode(sys.stdin.read()))')" in
            wrong) echo "wrong isn't an email address" >&2; exit 1 ;; *) echo "complete, new" ;; esac ;;
  missing) case "$file" in *empty*) printf 'CTO (Priya)\nBot (agent)\n' ;; esac ;;
  draft) echo "the charters" >&2
         if [ -e "$FAIL" ]; then rm "$FAIL"; echo "no network" >&2; exit 1; fi
         # Somebody changes the file while the person reads
         if [ -e "$FAIL.edit" ]; then rm "$FAIL.edit"; echo "empty, edited" > "$EDITED"; fi
         [ -n "$(printf %s "$*" | tr -d ' ')" ] && [ "$*" != " ICA=" ] || case "$file" in *leads*) record; echo "all led"; exit 0 ;; *) echo "still without" >&2; exit 1 ;; esac
         case " $* " in *'  '*) record; echo "$file, half empty" ;; *) record; echo "finished from $file" | tr a-z A-Z ;; esac ;;
  suggest) if [ "$#" -gt 0 ]; then
             if [ -e "$FAIL" ]; then rm "$FAIL"; echo "no network"; exit 1; fi
             echo "the changes"; [ -z "${CODE:-}" ] || echo "Code: $CODE"
             exit 0
           fi
           echo "a review"
           [ -z "${MEASURED:-}" ] || printf 'History: %s\nHistory: {"review":"\\n"}\n' "$lines"
           [ -z "${WORSE:-}" ] || echo "Back: 4"
           [ -z "${STOPS:-}" ] || { echo "no network"; exit 1; }
           if [ -n "${DECIDE:-}" ]; then
             printf 'Decide: Who answers *refunds*?\nDecide:   1  Sales \\n team\nOthers: IT desk\tLab\nChoose: Sales \\n team\tSupport\n'
             printf 'Decide: Who answers news?\nOthers: \nChoose: A\tB\nDecide: 3 more.\nState: STATE\n'
           elif [ -n "${CODE:-}" ]; then echo "Code: $CODE"; fi
           [ -z "${ASK:-}" ] || printf 'Ask: IT desk\tWhat if "it" is *?\nAsk: Bot\tHow \\n long?\n' ;;
  know) echo "the facts" >&2
        if [ -e "$FAIL" ]; then rm "$FAIL"; echo "no network" >&2; exit 1; fi
        if [ -e "$FAIL.edit" ]; then rm "$FAIL.edit"; echo "edited" > "$EDITED"; fi
        record; echo "$file with facts" ;;
  where) echo "it goes there"; [ ! -e "$FAIL" ] || { rm "$FAIL"; exit 1; } ;;
  apply) [ "$2" = 1 ] || { echo "Pick again" >&2; exit 2; }; record; echo "picked"; [ -z "${EMPTY_LINES:-}" ] || printf '\n\n  0\n\nend\n' ;;
  erase) [ -z "${UNREADABLE:-}" ] || { echo "The history can't be read." >&2; exit 1; }; printf '%s\n' "$lines" | sed 's/0151 *234/gone/' ;;
  edits) [ -z "$lines" ] || printf '%s\n' "$lines"; printf '{"edits":"\\n"}\n' ;;
  history) [ -n "$recording" ] || exit 9; echo "history of $file: $lines" ;;
  restore) [ "$1" != 9 ] || { echo "There is no change 9." >&2; exit 1; }; echo "what comes back" >&2
           if [ -e "$FAIL.edit" ]; then rm "$FAIL.edit"; echo "edited" > "$EDITED"; fi; record; echo "restored" ;;
esac
J
# With $FULL, the disk is full as soon as the new history is written.
cat > "$work/bin/cp" <<'J'
#!/bin/sh
for to; do :; done
case "${FULL:-} $to" in "yes "*.new) printf '{"ha' > "$to"; echo "No space left on device" >&2; exit 1 ;; esac
exec /bin/cp "$@"
J
printf '#!/bin/sh\necho "$@" >> "$CALLS"\nexit 1\n' > "$work/bin/docker"
chmod +x "$work/bin/cp" "$work/bin/docker"
chmod +x "$work/bin/java"
# Only this name counts, not the one of the computer it runs on
export GIT_CONFIG_GLOBAL="$work/gitconfig" GIT_CONFIG_NOSYSTEM=1
printf '[user]\n\tname = "Zoë \\"Z\\""\n' > "$GIT_CONFIG_GLOBAL"
export PATH="$work/bin:$PATH" ORGASK_JAR=app.jar CALLS="$work/calls" FAIL="$work/fail" EDITED="$work/org.yaml"
file="$work/org.yaml"
failed=0

# run <what the file says> <what the person types>
run() {
  rm -f "$work"/org.yaml* "$work"/org.history.jsonl "$CALLS"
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
is "without any line nothing is asked or changed" "empty 0 0" "$(cat "$file") $copies $code"
says "and it says who is open" "still without"
run 'empty, but leads' 'y\n\n\n\n'
is "whoever only leads others gets a charter without a word" "all led" "$(cat "$file")"
is "and the review follows" "1" "$(grep -c suggest "$CALLS" || true)"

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

unset CODE ASK DECIDE

# where <words after the file>
where() {
  rm -f "$work"/org.yaml* "$work"/org.history.jsonl "$CALLS"
  echo complete > "$file"
  code=0
  shown="$(./deploy/charters.sh "$file" "$@" 2>&1 < /dev/null)" || code=$?
  calls="$(cat "$CALLS" 2>/dev/null)" || calls=""
}
where where '  Who pays "Größe *" & \n $HOME? '
is "one question goes there as it was typed" 'where [  Who pays "Größe *" & \n $HOME? ] 0' "$calls $code"
is "it shows where, and changes nothing" "it goes there complete" "$shown $(cat "$file")"
where where Who pays
is "without quotes it's still one question" "where [Who pays] 0" "$calls $code"
where where
is "without a question nothing is sent" " 1" "$calls $code"
says "it says how" 'where "Who approves a refund?"'
touch "$FAIL"; where where x
is "a failure is passed on" "1" "$code"
rm -f "$file"; code=0; shown="$(./deploy/charters.sh "$file" where x 2>&1 < /dev/null)" || code=$?
is "without an org there is nowhere to go" "1" "$code"
says "and it doesn't start a new one" "Can't read"

# new <what the person types> [a file with the list]: there is no org.yaml yet
new() {
  rm -f "$work"/org.yaml* "$work"/org.history.jsonl "$CALLS" "$CALLS.start"
  code=0
  if [ $# = 1 ]; then shown="$(printf "$1" | ./deploy/charters.sh "$file" 2>&1)" || code=$?
  else shown="$(printf "$1" | ./deploy/charters.sh "$file" "$2" 2>&1)" || code=$?; fi
  calls="$(cat "$CALLS" 2>/dev/null)" || calls=""
  copies="$(find "$work" -name 'org.yaml.*' | wc -l | tr -d ' ')"
}
new 'K\303\244se "&" Co\n\nCEO - Mia\n  \\n Lab\t- Bo *\n\nend\n.\n\nann@x.test\n\ny\n'
is "a pasted list becomes the file, and then it's reviewed" 'org
org [CEO - Mia
  \n Lab	- Bo *

end]
emails
emails [ann@x.test] []
estimate
suggest' "$calls"
is "written once, without a copy of nothing" "complete, new 0 0" "$(cat "$file") $copies $code"
is "it starts with the company and the example's model" 'company: "Käse \"&\" Co"
model:
  url: https://api.meta.ai/v1
  key: env:MODEL_API_KEY
  agents: muse-spark-1.3
  routing: muse-ember-1.1' "$(cat "$CALLS.start")"
says "names are shown as they are" "Ann * Ash >"
says "an address can come later" "needed before you load the file: Bo"
says "the last line says so too" "Add the missing addresses, then load the new file"

new 'X\nhttps://m.test/v1\nMY_KEY\nbig\nsmall\nlist\n.\n'
is "another model can be named" 'company: "X"
model:
  url: "https://m.test/v1"
  key: "env:MY_KEY"
  agents: "big"
  routing: "small"' "$(cat "$CALLS.start")"
[ ! -e "$file" ] && echo "PASS nothing is written before the person has seen it" || { echo "FAIL a file was written"; failed=1; }

new 'X\n\nlist\n.\nBo leads the lab\nno, Ann does\n \na@x.test\nb@x.test\nn\n'
is "it tries again with everything that was said" 'org [list] [Bo leads the lab] [no, Ann does]' "$(printf '%s\n' "$calls" | grep 'org \[' | tail -1)"
is "no to the review leaves the new file there" "complete, new 0" "$(cat "$file") $code"

new 'X\n\nlist\n.\n\nwrong\n\na@x.test\nb@x.test\nn\n'
new 'X\n\nlist\n.\n\na@x.test\nb@x.test\ny\n'
says "with all addresses the file can be loaded" "
Load the new file with"
new 'X\n\nlist\n.\n\na@x.test\nb@x.test\nn\n'
says "a no says what is true by then" "Your file is written, but its charters weren't tested."
new 'X\n\nlist\n.\n\nwrong\n\na@x.test\nb@x.test\nn\n'
is "wrong addresses are asked for again" "emails [a@x.test] [b@x.test]" "$(printf '%s\n' "$calls" | grep 'emails \[' | tail -1)"

touch "$FAIL"
new 'X\n\nlist\n.\n\n\n\n\nn\n'
is "after a failure the list is still there" "2 complete, new" "$(printf '%s\n' "$calls" | grep -c '^org \[list') $(cat "$file")"
touch "$FAIL"
new 'X\n\nlist\n.\nn\n'
[ ! -e "$file" ] && [ "$code" = 1 ] && echo "PASS or it stops" || { echo "FAIL after a failure and a no"; failed=1; }

new '\n'
[ ! -e "$file" ] && [ "$code$calls" = 0 ] && echo "PASS a wrong file name costs one Enter" || { echo "FAIL Enter at the company"; failed=1; }
export NOKEY=yes; new 'X\n\nlist\n.\n'; unset NOKEY
is "a missing key comes before the list" "org 1" "$calls $code"

long="$(printf '%01000d' 0)"
new "X\\n\\n$long\\n.\\n"
is "a line that a terminal cuts off isn't used" "org 1" "$calls $code"
says "it says what to do instead" "list.txt"
wide="$(python3 -c 'import sys; sys.stdout.buffer.write(("\u00e4\u00b7" * 400).encode())')"   # 800 letters, 1600 bytes
new "X\\n\\n$wide\\n.\\n"
is "bytes count, not letters" "org 1" "$calls $code"
new "X\\n\\nlist\\n.\\n$wide\\nBo left\\n\\n\\n\\nn\\n"
is "a correction that may be cut off is asked for again" "org [list] [Bo left]" "$(printf '%s\n' "$calls" | sed -n 3p)"

# In a real terminal: long lists arrive as a whole. And a script that stops in the middle of a paste mustn't leave the rest to the
# shell, which would run it.
cat > "$work/paste.py" <<'P'
import os, pty, select, sys, time
pid, fd = pty.fork()
if pid == 0:
    os.execvp("sh", ["sh", "-c", './deploy/charters.sh "$1"; echo; echo SHELL; while read -r line; do echo "RUNS $line"; done', "sh", sys.argv[1]])
os.set_blocking(fd, False)
steps = [(b"called? > ", b"X\n"), (b"another one > ", b"\n"), (b"only has a dot.", open(sys.argv[2], "rb").read() + b".\n"), (b"press Enter. > ", b"\n")]
out, seen, waiting, end = b"", 0, b"", time.time() + 30
while time.time() < end:
    readable, writable, _ = select.select([fd], [fd] if waiting else [], [], 0.2)
    if readable:
        try: out += os.read(fd, 65536)
        except OSError: break
    if writable:
        try: waiting = waiting[os.write(fd, waiting[:4096]):]
        except BlockingIOError: time.sleep(0.02)
    if steps and not waiting and steps[0][0] in out[seen:]:
        seen, waiting = len(out), steps.pop(0)[1]
    if b"SHELL" in out or b"email addresses?" in out: end = min(end, time.time() + 1.5)
script, shell, after = out.partition(b"SHELL")
print("stopped" if shell else "goes on", after.count(b"RUNS"))
P
rm -f "$file" "$CALLS"
python3 -c 'for i in range(200): print("Person %d - job %d, and some words about what they do all day" % (i, i))' > "$work/people.txt"
is "200 lines can be pasted" "goes on 0" "$(python3 "$work/paste.py" "$file" "$work/people.txt")"
is "and all of them arrive" "200" "$(grep -c '^.*Person [0-9]* - job' "$CALLS")"
rm -f "$file"
python3 -c 'print("Mia - CEO\n" + "a" * 1010); [print("echo %d > notes.txt" % i) for i in range(30)]' > "$work/people.txt"
is "the rest of a paste doesn't reach your shell" "stopped 0" "$(python3 "$work/paste.py" "$file" "$work/people.txt")"
printf '%s\n  Bo' "$long" > "$work/people.txt"
new 'X\n\ny\n\n\n\nn\n' "$work/people.txt"
is "from a file it is" "org [$long
  Bo]" "$(printf '%s\n' "$calls" | sed -n 2,3p)"
new 'X\n\nn\n' "$work/people.txt"
is "and nothing is sent without a yes" "org 0" "$calls $code"

run complete 'n\n'
echo complete > "$file"; code=0; shown="$(./deploy/charters.sh "$file" "$work/people.txt" 2>&1 < /dev/null)" || code=$?
is "a list doesn't replace a file" "complete 1" "$(cat "$file") $code"

# The history: next to the file, with a name, and it survives everything that goes wrong
lines="$work/org.history.jsonl"
export CODE=abc EMPTY_LINES=yes
run complete 'y\n1\n'
is "the history lies next to the file" '{"apply":"\n"}' "$(cat "$lines")"
is "and the file has all its lines" "picked


  0

end" "$(cat "$file")"
is "with the name from Git" 'Zoë "Z"' "$(cut -d' ' -f2- "$CALLS.run")"
case "$(cut -d' ' -f1 "$CALLS.run")" in 20[0-9][0-9]-[01][0-9]-[0-3][0-9]T[0-2][0-9]:[0-5][0-9]:[0-5][0-9][+-][01][0-9]:[0-5][0-9]) echo "PASS and when it started" ;; *) echo "FAIL when it started: $(cat "$CALLS.run")"; failed=1 ;; esac
chmod 600 "$file"; rm "$lines"; printf 'y\n1\n' | ./deploy/charters.sh "$file" > /dev/null 2>&1
is "nobody can read more than the file allows" "-rw------- 1" "$(ls -l "$lines" | cut -c1-10) $(grep -c . "$lines")"
chmod 640 "$lines"; printf 'y\n1\n' | ./deploy/charters.sh "$file" > /dev/null 2>&1
is "and it keeps the rights you give it" "-rw-r----- 2" "$(ls -l "$lines" | cut -c1-10) $(grep -c . "$lines")"
is "nothing else is left" "no" "$([ -e "$lines.new" ] && echo yes || echo no)"
unset EMPTY_LINES
: > "$GIT_CONFIG_GLOBAL"
export ASK=yes
run complete 'y\nMaya  "B"\n1\non\noff\n\n'
is "without one it asks once" 'Maya  "B" 1' "$(cut -d' ' -f2- "$CALLS.run") $(printf '%s\n' "$shown" | grep -c 'Your name, ')"
is "everything in one run gets into the history" '{"apply":"\n"}
{"know":"\n"}' "$(cat "$lines")"
run complete 'n\n'
is "without a yes nobody is asked, and nothing is recorded" "0 no" "$(printf '%s\n' "$shown" | grep -c 'Your name, ') $([ -e "$lines" ] && echo yes || echo no)"
unset CODE ASK
export MEASURED=yes
run complete 'y\n\n'
is "what the review measured is recorded without any change to the file" '{"review":"\n"} complete 0' "$(sed 1d "$lines") $(cat "$file") $copies"
case "$shown" in *History:*) echo "FAIL its lines are for the script only"; failed=1 ;; *) echo "PASS its lines are for the script only" ;; esac
export WORSE=yes CODE=abc DECIDE=yes
run complete 'y\nMaya\n\n\n1\n'
case "$shown" in *Back:*) echo "FAIL the way back is a command, not a line for the script"; failed=1 ;; *) echo "PASS the way back is a command, not a line for the script" ;; esac
is "it comes last but one, after everything that was decided" "Your edits by hand made something worse. To bring back the charters from before them:
  ./deploy/charters.sh $file restore 4

Load the new file with ./deploy/org.sh $file" "$(printf '%s\n' "$shown" | tail -4)"
touch "$FAIL"
run complete 'y\nMaya\n\n\nn\n'
is "also if it stops after the decisions" "  ./deploy/charters.sh $file restore 4 1" "$(printf '%s\n' "$shown" | tail -1) $code"
rm -f "$FAIL"
unset CODE DECIDE
STOPS=yes; export STOPS
run complete 'y\nMaya\n'
is "also if it stops before them" "  ./deploy/charters.sh $file restore 4 1" "$(printf '%s\n' "$shown" | tail -1) $code"
unset STOPS
run complete 'y\nMaya\n'
is "also if nothing else has changed" "  ./deploy/charters.sh $file restore 4" "$(printf '%s\n' "$shown" | tail -1)"
unset WORSE
STOPS=yes; export STOPS
run complete 'y\n\n'
is "also if it stops after that" '{"review":"\n"} 1' "$(sed 1d "$lines") $code"
unset MEASURED STOPS

# look <words after the file>: with a history that has two lines and no line break at the end
look() {
  rm -f "$work"/org.yaml* "$CALLS"
  echo complete > "$file"
  printf '{"one":1}\n{"two":"ü"}' > "$lines"
  code=0
  shown="$(printf "$typed" | ./deploy/charters.sh "$file" "$@" 2>&1)" || code=$?
  calls="$(cat "$CALLS" 2>/dev/null)" || calls=""
  copies="$(find "$work" -name 'org.yaml.*' | wc -l | tr -d ' ')"
}
typed=""
look history
is "the history is shown" 'history of complete: {"one":1}
{"two":"ü"} 0 history' "$shown $code $calls"
look history 12
is "or one change" 'history [12]' "$calls"
for bad in "restore" "restore two" "restore -1" "history 1x" "restore 1;2"; do
  look ${bad}
  is "\"$bad\" sends nothing" " 1" "$calls $code"
done
typed='Maya\ny\ny\n'
touch "$FAIL.edit"
look restore 2
is "a change in the meantime isn't overwritten: it's asked again with that file" 'restore [2]
restore [2] edited' "$calls $(cat "$file".*)"
says "and it says so" "has changed $file in the meantime"
typed='Maya\ny\n'
look restore 2
is "going back" 'restore [2] 0 restored 1 complete' "$calls $code $(cat "$file") $copies $(cat "$file".*)"
is "is one more line in the history" '{"one":1}
{"two":"ü"}
{"restore":"\n"}' "$(cat "$lines")"
says "it says what comes back" "what comes back"
says "and how to load it" "./deploy/org.sh $file"
typed='Maya\n\n'
look restore 2
is "without a yes nothing changes" "0 complete 0 2" "$code $(cat "$file") $copies $(grep -c . "$lines")"
look restore 9
is "a change that isn't there" "1 complete 0" "$code $(cat "$file") $copies"
typed='Maya\ny\n'
export FULL=yes; look restore 2; unset FULL
is "a full disk destroys neither the history nor the file" '1 {"one":1}
{"two":"ü"} complete' "$code $(cat "$lines") $(cat "$file")"
rm -f "$file"; code=0; shown="$(./deploy/charters.sh "$file" history 2>&1 < /dev/null)" || code=$?
is "without an org there is no history" "1" "$code"
says "and it says why" "Can't read $file"

echo complete > "$work/crew.yml"; rm -f "$lines"
code=0; printf 'Maya\ny\n' | ./deploy/charters.sh "$work/crew.yml" restore 1 > /dev/null 2>&1 || code=$?
is "each file has its own history" "0 yes no" "$code $([ -e "$work/crew.history.jsonl" ] && echo yes) $([ -e "$lines" ] && echo yes || echo no)"

export ORGASK_DB_URL=jdbc:postgresql://nowhere/orgask
# org <what the file says> <what the person types> [the history]; with $COMMAND behind the file, and $COPY as a copy of an old one
org() {
  rm -rf "$work/setup"; mkdir "$work/setup"
  rm -f "$CALLS"
  echo "$1" > "$work/setup/org.yaml"
  kept="$work/setup/org.history.jsonl"
  [ -z "${3:-}" ] || printf '%s\n' "$3" > "$kept"
  [ -z "${COPY:-}" ] || printf "$COPY" > "$work/setup/org.yaml.20261230-154212"
  [ -z "${LOCKED:-}" ] || chmod 500 "$work/setup"
  code=0
  shown="$(printf "$2" | ./deploy/org.sh "$work/setup/org.yaml" ${COMMAND:-} 2>&1)" || code=$?
  chmod 700 "$work/setup"
  calls="$(cat "$CALLS" 2>/dev/null)" || calls=""
}
printf '[user]\n\tname = Maya\n' > "$GIT_CONFIG_GLOBAL"
org new 'y\n' '{"one":1}'
is "org.sh records an edit first, and applies the file with that history" 'org preview [{"one":1}]
edits
org apply c1 [{"one":1}
{"edits":"\n"}] 0' "$calls $code"
is "and it's in the file" '{"one":1}
{"edits":"\n"}' "$(cat "$kept")"
is "with the name from Git" "Maya" "$(cut -d' ' -f2- "$CALLS.run")"
is "nobody sees what's for the script only" "what changes

Apply this? [y/N] 
Applied it." "$shown"
org new 'y\n' '{"edits":0}'
is "without an edit there is nothing to record" 'org preview [{"edits":0}]
org apply c1 [{"edits":0}]' "$calls"
org new 'n\n'
is "without a yes nothing is recorded" "org preview [] no" "$calls $([ -e "$kept" ] && echo yes || echo no)"
says "and it says so" "Nothing was changed."
org new 'y\n'
is "a history begins with what is loaded" '{"edits":"\n"}' "$(cat "$kept")"
org same ''
is "with nothing to change it doesn't ask" "Nothing to change 0 no" "$shown $code $([ -e "$kept" ] && echo yes || echo no)"
org late '\n'
is "what is loaded already goes into the history, without loading it again" 'org preview []
edits {"edits":"\n"} 0' "$calls $(cat "$kept") $code"
says "it asks first" "Keep the charters as they are now in $kept? [Y/n]"
org late 'n\n'
is "or not" "org preview [] no" "$calls $([ -e "$kept" ] && echo yes || echo no)"
org late ''
is "nobody there is no yes" "org preview [] no" "$calls $([ -e "$kept" ] && echo yes || echo no)"
(unset ORGASK_DB_URL; org new 'y\n'; is "without a database of its own, a jar isn't used, but Docker" 'compose exec -T orgask java -jar app.jar org --history 0 preview' "$(cat "$CALLS" 2>/dev/null)"; exit "$failed") || failed=1
org broken 'y\n'
is "a file with mistakes stops" "Nothing was changed. 1" "$shown $code"
if [ "$(id -u)" != 0 ]; then   # root can write everywhere
  LOCKED=yes; org new 'y\n'; unset LOCKED
  is "a folder that can't be written doesn't stop the setup" "org apply c1 [] 0" "$(tail -n 1 "$CALLS") $code"
  says "but it says so" "can't be written"
fi
export FULL=yes; org new 'y\n' '{"one":1}'; unset FULL
is "a full disk doesn't destroy the history here either" '{"one":1} 0' "$(cat "$kept") $(ls "$work/setup" | grep -c new || true)"
: > "$GIT_CONFIG_GLOBAL"
org new 'y\nTom\n'
is "without a name from Git it asks, after the yes" "Tom 1" "$(cut -d' ' -f2- "$CALLS.run") $(printf '%s\n' "$shown" | grep -c 'Your name, ')"
case "$shown" in *"
Applied it.") echo "PASS and the result has its own line" ;; *) echo "FAIL the result has its own line: $shown"; failed=1 ;; esac

# Erasing what an old charter says
COMMAND=erase
org new ' 0151  234\ny\n' '{"ü":"0151  234"}'
is "what was typed goes from the history and the database, after a look at both" 'erase [0151  234]  [{"ü":"0151  234"}]
erase [0151  234]
erase [0151  234] c1 [{"ü":"0151  234"}] {"ü":"gone"} 0' "$calls $(cat "$kept") $code"
is "and it says what it did, and what it can't reach" "What has to go? Type it as it was written, for example a phone number > 
These say it:

Erase all of this for good? [y/N] 
Erased 2 texts in the database.
Erased it in $kept, too.

Not erased: answers that were already given, backups, Git, and copies in other places." "$shown"
org new '0151 234\ny\n' '{"one":1}'
is "a history that never said it isn't mentioned" '{"one":1} 0' "$(cat "$kept") $(printf '%s\n' "$shown" | grep -c 'jsonl' || true)"
org new '0151 234\ny\n'
is "without a history it's only the database" "erase [0151 234]  []
erase [0151 234] c1 [] no 0" "$calls $([ -e "$kept" ] && echo yes || echo no) $code"
org new '0151 234\nn\n' '{"x":"0151 234"}'
is "without a yes everything stays" '{"x":"0151 234"} 1 0' "$(cat "$kept") $(printf '%s\n' "$calls" | wc -l | tr -d ' ') $code"
says "and it says so" "Nothing was erased."
org new '0151 234\n' '{"x":"0151 234"}'
is "nobody there is no yes" '{"x":"0151 234"} 1' "$(cat "$kept") $(printf '%s\n' "$calls" | wc -l | tr -d ' ')"
org new ' \n' '{"one":1}'
is "without words nothing is looked for" " 0" "$calls $code"
org clean '0151 234\n' '{"one":1}'
is "if nothing says it, it doesn't ask" "0 0" "$(printf '%s\n' "$shown" | grep -c 'for good' || true) $code"
org inuse '0151 234\ny\n' '{"x":"0151 234"}'
is "a charter in use isn't touched" '{"x":"0151 234"} 1' "$(cat "$kept") $code"
says "and it says which" "Support still says this"
org late '0151 234\ny\n' '{"x":"0151 234"}'
is "if the database refuses, the history stays" '{"x":"0151 234"} 1 0' "$(cat "$kept") $code $(ls "$work/setup" | grep -c new || true)"
export FULL=yes; org new '0151 234\ny\n' '{"x":"0151 234"}'; unset FULL
is "with a full disk nothing is erased anywhere" '{"x":"0151 234"} 1 0' "$(cat "$kept") $code $(printf '%s\n' "$calls" | grep -c c1 || true)"
says "and it says so" "Nothing was erased."
export UNREADABLE=yes; org new '0151 234\ny\n' '{"x":"0151 234"}'; unset UNREADABLE
is "nor if the new history can't be made" '{"x":"0151 234"} 1 0' "$(cat "$kept") $code $(printf '%s\n' "$calls" | grep -c c1 || true)"
if [ "$(id -u)" != 0 ]; then
  LOCKED=yes; org new '0151 234\ny\n' '{"x":"0151 234"}'; unset LOCKED
  is "if the history can't be written, it stops at once" " 1" "$calls $code"
fi
COPY='knows: |\n  ring Ida\n  0151 234 now\n'; org 'new # ida 0151 234' 'IDA 0151 234\ny\n' '{"x":"0151 234"}'
says "files that still say it are named" "These files still say it. Change or delete them yourself:
  $work/setup/org.yaml
  $work/setup/org.yaml.20261230-154212
"
org clean '0151 234\n' '{"one":1}'
says "also if nothing else does" "yourself:
  $work/setup/org.yaml.20261230-154212"
COPY='answers: 20151 234, 0151 2345\n'; org clean '0151 234\n' '{"one":1}'
is "another number isn't meant" "0" "$(printf '%s\n' "$shown" | grep -c yourself || true)"
COPY='nothing\n'; org new '0151 234\ny\n' '{"x":"0151 234 and 0151 234"}'; unset COPY
says "the history, too" "yourself:
  $kept
"
COMMAND=ersae; org new 'y\n'; unset COMMAND
is "a word that it doesn't know changes nothing" " 1" "$calls $code"

exit $failed

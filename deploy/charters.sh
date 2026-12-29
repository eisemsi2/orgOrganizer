#!/bin/sh
# Finds overlapping, vague and contradicting charters in an org file before anyone asks a question (ADR-0028). It suggests
# changes and tests each of them, and you pick which ones go into the file (ADR-0029). It asks nobody else.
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

shown="$(charters estimate)" || { echo "$shown"; exit 1; }
printf '%s\n\nGo on? [y/N] ' "$shown"
read -r answer || answer=""
case "$answer" in
  y|Y|yes) echo ;;
  *) echo "Nothing was sent."; exit 0 ;;
esac

result="$(mktemp)"
trap 'rm -f "$result"' EXIT
# A pipe hides whether the first command failed, so that is written down.
{ charters suggest || echo "Failed: "; } | tee "$result" | sed -e '/^Code: /d' -e '/^Failed: $/d'
if grep -q '^Failed: $' "$result"; then exit 1; fi
code="$(sed -n 's/^Code: //p' "$result")"
[ -n "$code" ] || exit 0

while :; do
  printf '\nWhich of these should go into %s? [all, numbers such as 1 3, or Enter for none] ' "$file"
  read -r picked || picked=""
  [ -n "$picked" ] || { echo "Nothing was changed."; exit 0; }
  if charters apply "$code" "$picked" > "$result"; then break; fi
done
old="$file.$(date +%Y%m%d-%H%M%S)"
cp -p "$file" "$old"
cat "$result" > "$file"   # keeps the file's owner and rights
echo "The file from before is $old. Load the new one with ./deploy/org.sh $file"

#!/usr/bin/env bash
# Starts OrgAsk with Docker Compose, sets up an org from a file, asks a question, restarts everything while it waits for a person, and answers it.
# Needs Docker only. Uses its own project, volume, image, .env and port, so an installation on this machine isn't touched.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

WORK="$(mktemp -d)"
export ORGASK_ENV_FILE="$WORK/env" ORGASK_DEV_PORT="${ORGASK_DEV_PORT:-18080}" ORGASK_IMAGE=orgask:selftest
base() { docker compose -p orgask-selftest --env-file "$ORGASK_ENV_FILE" -f compose.yaml "$@"; }
dev() { base -f compose.dev.yaml "$@"; }
fail() { echo "FAIL  $1"; exit 1; }
pass() { echo "PASS  $1"; }
finish() {
  status=$?
  if [ "$status" != 0 ]; then
    dev ps -a || true
    dev logs --no-color --tail 60 || true
  fi
  dev down -v --remove-orphans >/dev/null 2>&1 || true
  docker image rm "$ORGASK_IMAGE" >/dev/null 2>&1 || true
  rm -rf "$WORK"
  exit "$status"
}
trap finish EXIT

# 1. Without passwords it doesn't start, and says what to do.
touch "$ORGASK_ENV_FILE"
if out="$(base config 2>&1)"; then fail "starts without passwords"; fi
case "$out" in *init-env.sh*) pass "without passwords it stops and names init-env.sh" ;; *) fail "unhelpful message: $out" ;; esac
chmod 644 "$ORGASK_ENV_FILE"
./deploy/init-env.sh "$ORGASK_ENV_FILE" >/dev/null
case "$(ls -l "$ORGASK_ENV_FILE")" in -rw-------*) pass "only the owner can read .env" ;; *) fail ".env is readable for others" ;; esac
echo "ORGASK_TOOL_SELFTEST=reaches-the-app" >> "$ORGASK_ENV_FILE"
echo "MODEL_API_KEY=nothing-is-sent" >> "$ORGASK_ENV_FILE"
echo "ORGASK_DEV_IDENTITY=true" >> "$ORGASK_ENV_FILE"   # must not turn the headers on

# 2. What a real installation gets: no open port, and nobody can claim to be someone else.
base config --format json > "$WORK/config.json"
python3 - "$WORK/config.json" <<'P' || fail "the base file opens a port or trusts identity headers"
import json, sys
c = json.load(open(sys.argv[1]))
assert not [n for n, s in c["services"].items() if s.get("ports")], "open port"
assert c["services"]["orgask"]["environment"]["ORGASK_DEV_IDENTITY"] == "false", "identity headers"
assert c["networks"]["inside"]["internal"] is True, "the inside network has a way out"
assert [n for n, s in c["services"].items() if "outside" in s.get("networks", {})] == ["orgask"], "outside"
P
pass "no open port, no identity headers, only OrgAsk reaches the internet"

# The README's way without Docker exports these two. OrgAsk must then use the same values as Postgres and SpiceDB.
export ORGASK_DB_PASSWORD=set-in-the-shell ORGASK_SPICEDB_KEY=set-in-the-shell
echo "Building and starting"
dev up -d --build --wait --wait-timeout 300 --quiet-pull
pass "everything is healthy"

sql() { dev exec -T postgres psql -X -q -At -v ON_ERROR_STOP=1 -U "$1" -d "$2"; }
[ "$(echo "select bool_or(rolsuper or rolbypassrls) from pg_roles where rolname in ('orgask_app','spicedb','temporal')" \
     | sql postgres postgres)" = f ] || fail "a role can bypass row-level security"
[ "$(echo "select rolpassword is null from pg_authid where rolname = 'postgres'" | sql postgres postgres)" = t ] \
  || fail "the superuser has a password"
pass "no program is a database superuser"
HEALTH="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["services"]["postgres"]["healthcheck"]["test"][1])' "$WORK/config.json")"
dev exec -T postgres sh -c "$HEALTH" || fail "the health check fails on a finished setup"
echo "alter role postgres password 'x'" | sql postgres postgres    # as if the first start had stopped before its last step
if dev exec -T postgres sh -c "$HEALTH"; then fail "an interrupted first start looks healthy"; fi
echo "alter role postgres password null" | sql postgres postgres
pass "an interrupted first start doesn't look healthy"
# The same command must work outside our network, or its failure inside would prove nothing.
FETCH=(wget -q -T 5 -O /dev/null https://example.com)
docker run --rm --entrypoint "" "$(docker inspect -f '{{.Config.Image}}' "$(dev ps -q temporal)")" "${FETCH[@]}" \
  || fail "can't test the way out: this machine has no internet"
if dev exec -T temporal "${FETCH[@]}" 2>/dev/null; then fail "Temporal reaches the internet"; fi
pass "Temporal has no way out"
[ "$(dev exec -T orgask printenv ORGASK_TOOL_SELFTEST)" = reaches-the-app ] || fail "a key from .env doesn't reach OrgAsk"
[ -z "$(dev exec -T orgask printenv SPICEDB_DB_PASSWORD TEMPORAL_DB_PASSWORD)" ] || fail "OrgAsk gets the others' passwords"
[ "$(dev exec -T orgask id -u)" != 0 ] || fail "OrgAsk runs as root"
pass "keys from .env reach OrgAsk, which doesn't run as root"

# 3. A question that waits for a person survives a restart of everything.
cat > "$WORK/org.yaml" <<'Y'
company: Acme
people:
  maya: { name: Maya, email: maya@acme.test }
  sam: { name: Sam, email: sam@acme.test }
org:
  title: CEO
  held by: maya
  answers: strategy
  reports:
    - title: VP Sales
      held by: sam
      answers: customers, launches
Y
org() { COMPOSE_PROJECT_NAME=orgask-selftest COMPOSE_ENV_FILES="$ORGASK_ENV_FILE" COMPOSE_FILE=compose.yaml:compose.dev.yaml \
          ./deploy/org.sh "$WORK/org.yaml" "$@"; }
APPLIED="$(printf 'y\nKäthe\n' | GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1 org)"
case "$APPLIED" in *"
Applied 5 changes to Acme"*) ;; *) fail "the org file isn't applied: $APPLIED" ;; esac
[ "$(echo "select count(*) from charter_versions v join charter_changes c on c.id = v.change_id where c.number = 1 and c.made_by = 'Käthe'" \
     | sql postgres orgask)" = 2 ] && [ "$(grep -c '"change":1' "$WORK/org.history.jsonl")" = 1 ] \
  && pass "both charters know the change they came from, and who made it" || fail "the history isn't in the database"
case "$(org </dev/null)" in "Nothing to change"*) pass "an org file is applied, and the second time changes nothing" ;;
  *) fail "applying the same org file again would change something" ;; esac
# The setup check, here with a real Temporal.
check() { COMPOSE_PROJECT_NAME=orgask-selftest COMPOSE_ENV_FILES="$ORGASK_ENV_FILE" COMPOSE_FILE=compose.yaml:compose.dev.yaml \
            ./deploy/check.sh 2>"$WORK/check.err"; }
if FOUND="$(check)"; then fail "the check finds nothing: $FOUND"; fi
[ "$(printf '%s\n' "$FOUND" | grep -E '^(ok|note|WRONG|[?]) ' | cut -c 1-20 | sed -e 's/  */ /g' -e 's/ $//' | tr '\n' ',')" \
  = "ok Database,ok Permissions,ok Questions,ok Your org,note Model,note Slack,WRONG Safety," ] && [ ! -s "$WORK/check.err" ] \
  && pass "the check finds the one thing that's wrong: identity headers" || fail "the check says: $FOUND $(cat "$WORK/check.err")"
# The database changes and SpiceDB doesn't hear of it, as after a restore. The command that the check names has to repair that.
echo "set session_replication_role = replica; update users set is_admin = true where email = 'sam@acme.test'" | sql postgres orgask
FOUND="$(check || true)"
case "$FOUND" in *"WRONG  Permissions  SpiceDB knows something else"*"psql -U postgres orgask < deploy/refill-permissions.sql"*) ;; *) fail "the check says: $FOUND" ;; esac
dev exec -T postgres psql -U postgres orgask < deploy/refill-permissions.sql >/dev/null
case "$(check || true)" in *"ok     Permissions "*) pass "SpiceDB gets everything again" ;; *) fail "the repair didn't work: $(check || true)" ;; esac
id() { echo "select id from $1" | sql postgres orgask; }
T="$(id tenants)" CEO="$(id "nodes where title = 'CEO'")" MAYA="$(id "users where email = 'maya@acme.test'")"
SAM="$(id "users where email = 'sam@acme.test'")"
api() { user="$1"; path="$2"; shift 2
  curl -fsS -H "X-OrgAsk-Tenant: $T" -H "X-OrgAsk-User: $user" -H "Content-Type: application/json" \
       "http://127.0.0.1:$ORGASK_DEV_PORT/api/v0/$path" "$@"; }
get() { python3 -c 'import json,sys; d=json.load(sys.stdin); print(eval(sys.argv[1]))' "$1"; }
# wait_for <what> <user> <path> <expression>: prints the first true value
wait_for() { for _ in $(seq 60); do
    value="$(api "$2" "$3" 2>/dev/null | get "$4" 2>/dev/null)" || value=""
    case "$value" in ''|None|False) sleep 1 ;; *) echo "$value"; return ;; esac
  done; echo "timed out: $1" >&2; return 1; }

# The relay tells SpiceDB about the new org every 2 seconds; until then Maya may not ask.
CASE=""
for _ in $(seq 30); do
  CASE="$(api "$MAYA" cases -d "{\"originNodeId\": \"$CEO\", \"question\": \"Is the launch on track?\"}" 2>/dev/null | get 'd["caseId"]')" && break
  sleep 1
done
[ -n "$CASE" ] || fail "Maya can't ask"
wait_for "Sam's question" "$SAM" inbox 'd[0]["requestId"] if d else None' >/dev/null
pass "the question waits for Sam"
[ "$(echo "select count(*) from tasks t, jsonb_each_text(t.routing_decision -> 'charters') seen where t.depth = 0 and seen.value = '1'" \
     | sql postgres orgask)" = 2 ] && pass "the decision says which charters it was made with" || fail "the decision has no charter versions"

# What an old charter says is erased in the database, and in the history next to the file.
cp "$WORK/org.yaml" "$WORK/clean.yaml"
load() { printf 'y\nKäthe\n' | GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1 org >/dev/null; }
sed 's/answers: strategy/answers: strategy, Käthes Nummer 0151 234/' "$WORK/clean.yaml" > "$WORK/org.yaml"; load
cp "$WORK/clean.yaml" "$WORK/org.yaml"; load
ERASED="$(printf 'käthes nummer\ny\n' | org erase)"
case "$ERASED" in *"Erased 1 text in the database."*"org.history.jsonl, too."*) ;; *) fail "nothing was erased: $ERASED" ;; esac
[ "$(echo "select string_agg(version || ':' || summary, ' ' order by version) from charter_versions where node_id = '$CEO'" | sql postgres orgask)" = "1:strategy 2: 3:strategy" ] \
  && ! grep -q 0151 "$WORK/org.history.jsonl" && pass "an old charter is erased in the database and the history" || fail "the old charter is still there"

dev down >/dev/null 2>&1
charters() { COMPOSE_PROJECT_NAME=orgask-selftest COMPOSE_ENV_FILES="$ORGASK_ENV_FILE" COMPOSE_FILE=compose.yaml:compose.dev.yaml \
              ./deploy/charters.sh "$@"; }
case "$(echo n | charters deploy/org.example.yaml)" in "4 positions"*"Nothing was sent.") pass "charters can be reviewed while nothing is running" ;;
  *) fail "the charter review doesn't start" ;; esac
# Applying a change needs no model. Its output is the file, so not one line of a log may end up in it.
CODE="$(printf '%s' '{"offered":[{"suggestion":{"finding":0,"topic":"discounts","owner":"VP Sales","edits":[{"title":"VP Sales","part":"ANSWERS","remove":"","add":"discounts"}]},"tests":{"about":"discounts","model":"small","questions":4,"right":{"before":0.5,"after":1},"only":{"before":0.5,"after":1},"verdict":"better"}}]}' | base64 | tr -d '=\n' | tr '+/' '-_')"
CHANGED="$(dev run --rm --no-deps -T orgask charters apply "$CODE" all < deploy/org.example.yaml 2>/dev/null | diff deploy/org.example.yaml - || true)"
[ "$(printf '%s\n' "$CHANGED" | grep -c '^[<>]')" = 2 ] && case "$CHANGED" in *"sales forecasts, discounts"*) true ;; *) false ;; esac \
  && pass "a charter change goes into the file, and nothing else does" || fail "applying a charter change printed: $CHANGED"
# The history goes in and comes out before the file, and then the script finds it next to the file and goes back.
KEPT="$WORK/history"; mkdir "$KEPT"
dev run --rm --no-deps -T orgask charters --history 0 2026-12-30T10:00:00+01:00 "$(printf 'Käthe' | base64)" apply "$CODE" all \
  < deploy/org.example.yaml 2>/dev/null > "$KEPT/both"
sed '/^$/,$d' "$KEPT/both" > "$KEPT/org.history.jsonl"
sed '1,/^$/d' "$KEPT/both" > "$KEPT/org.yaml"
case "$(charters "$KEPT/org.yaml" history 2>/dev/null)" in *"Käthe"*"50% → 100%"*"better   Discounts: VP Sales answers"*"first version"*) pass "the history says who, how well and why" ;;
  *) fail "the history in Docker: $(cat "$KEPT/org.history.jsonl")" ;; esac
printf 'Käthe\ny\n' | GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1 charters "$KEPT/org.yaml" restore 1 >/dev/null 2>&1 || true
diff deploy/org.example.yaml "$KEPT/org.yaml" >/dev/null && [ "$(grep -c '"change":' "$KEPT/org.history.jsonl")" = 3 ] \
  && pass "restore brings back the first version, as change 3" || fail "restore left: $(cat "$KEPT/org.history.jsonl")"
# Lines about positions without a charter arrive one by one, also empty ones. Without any words no model is asked.
OPEN="$(sed '/^  answers: strategy/d; /answers: customers/d' deploy/org.example.yaml)"
[ "$(echo "$OPEN" | dev run --rm --no-deps -T orgask charters missing 2>/dev/null)" = "CEO (Maya)
VP Sales (Sam)" ] && pass "positions without a charter are listed" || fail "charters missing"
SAID="$(echo "$OPEN" | dev run --rm --no-deps -T -e MODEL_API_KEY=none orgask charters draft "" "IA==" 2>&1 >/dev/null || true)"
case "$SAID" in *"nobody said what they answer: CEO and VP Sales.") pass "every line arrives, also an empty one" ;; *) fail "charters draft said: $SAID" ;; esac
SAID="$(dev run --rm --no-deps -T -e MODEL_API_KEY=none orgask charters know Ym90 aG93Pw== "IA==" < deploy/org.example.yaml 2>&1 >/dev/null || true)"
case "$SAID" in *"There is no answer to write down.") pass "answers arrive as well" ;; *) fail "charters know said: $SAID" ;; esac
# A decision goes on in another container. Nobody is chosen here, so no model is asked.
STATE="$(printf '%s' '{"decisions":[{"finding":1,"topic":"prices","candidates":[{"title":"CEO","words":""}],"anyoneElse":[],"questions":[{"question":"Q?","meantFor":"CEO","wentTo":"CEO"}]}],"more":0,"others":[],"questions":[],"used":{"calls":1,"tokens":{"inputTokens":1,"outputTokens":1,"reasoningTokens":0}}}' | base64 | tr -d '=\n' | tr '+/' '-_')"
SAID="$(dev run --rm --no-deps -T -e MODEL_API_KEY=none orgask charters suggest "$STATE" "" < deploy/org.example.yaml 2>&1 || true)"
case "$SAID" in *"No change to suggest: "*) pass "a decision to leave it as it is arrives" ;; *) fail "charters suggest with a decision said: $SAID" ;; esac
# A new file starts without any org, and its missing addresses go in without a model.
START="$(printf 'company: Käse\nmodel: { url: "https://llm.test/v1", key: "env:MODEL_API_KEY", routing: small }\n')"
SAID="$(echo "$START" | dev run --rm --no-deps -T -e MODEL_API_KEY=none orgask charters org 2>/dev/null || true)"
case "$SAID" in "Everything you paste goes to your model provider, llm.test, except email addresses."*) pass "a new file can start from a list" ;; *) fail "charters org said: $SAID" ;; esac
SAID="$(sed 's/email: sam@acme.test/email:/' deploy/org.example.yaml | dev run --rm --no-deps -T orgask charters emails "$(printf sam@acme.test | base64)" 2>/dev/null | diff deploy/org.example.yaml - || true)"
[ -z "$SAID" ] && pass "a missing address goes into the file, and nothing else changes" || fail "charters emails printed: $SAID"
[ -z "$(dev ps -q)" ] || fail "the charter review started or left something behind"
dev up -d --wait --wait-timeout 300
dev stop orgask >/dev/null 2>&1
for _ in $(seq 5); do   # after "down", Temporal needs up to a minute
  FOUND="$(check || true)"
  case "$FOUND" in *"Temporal has only just started"*) sleep 5 ;; *) break ;; esac
done
case "$FOUND" in "WRONG  OrgAsk "*"ok     Permissions "*"Temporal keeps them until OrgAsk is running"*) pass "the check also works while OrgAsk is stopped" ;;
  *) fail "with OrgAsk stopped the check says: $FOUND" ;; esac
dev up -d --wait --wait-timeout 300
REQUEST="$(wait_for "Sam's question after the restart" "$SAM" inbox 'd[0]["requestId"] if d else None')"
api "$SAM" "inbox/$REQUEST/answer" -d '{"answer": "Yes, Friday."}' >/dev/null
ANSWER="$(wait_for "Maya's answer" "$MAYA" "cases/$CASE" 'd["finalAnswer"]')"
case "$ANSWER" in *Friday*) pass "after down and up, Sam answers and Maya reads: $ANSWER" ;; *) fail "wrong answer: $ANSWER" ;; esac

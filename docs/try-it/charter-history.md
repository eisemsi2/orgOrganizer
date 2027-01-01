# Try it: what changed, and back again

Hands-on check of [ADR-0034](../adr/0034-charter-history.md), [ADR-0035](../adr/0035-charter-versions-in-the-database.md),
[ADR-0036](../adr/0036-erasing-what-a-charter-says.md) and [ADR-0037](../adr/0037-edits-by-hand-are-tested.md). You let OrgAsk change a charter, break one
yourself and see it noticed, look at both in the history, and go back. Then you load it, see which charters a question was routed with, and erase a phone
number that should never have been there. About 20 minutes and 5 cents.

## 0. What you need

The key of your model provider in `.env`, as in `MODEL_API_KEY=…`. OrgAsk doesn't have to run before section 4. Without Docker, do this first:

```bash
./gradlew :app:bootJar
set -a; source .env; set +a
export ORGASK_JAR=app/build/libs/app.jar
```

## 1. A change by OrgAsk

Two positions here claim the same topic:

```bash
cat > bakery.yaml <<'Y'
company: Bakery
people:
  ida: { name: Ida, email: ida@bakery.test }
  max: { name: Max, email: max@bakery.test }
model:
  url: https://api.meta.ai/v1
  key: env:MODEL_API_KEY
  agents: muse-spark-1.3
  routing: muse-ember-1.1
org:
  title: Owner
  held by: ida
  answers: strategy, opening hours, new shops
  reports:
    - title: Kitchen
      held by: max
      answers: bread, cakes, ingredients, delivery times
    - title: Office
      held by: ida
      answers: orders, delivery times, invoices
Y
./deploy/charters.sh bakery.yaml
```

Say `y`. If Git doesn't know your name, you're asked for it once. When it asks who answers questions about deliveries, choose the Office. Then take
all changes with `all`, and look at what is there now:

```bash
ls bakery*
./deploy/charters.sh bakery.yaml history
```

*Expect:* `bakery.history.jsonl` next to the file, with two changes. Change 1 is the file as you wrote it, "first version". Change 2 says what you
decided, how the questions went before and after, and the verdict.

```bash
./deploy/charters.sh bakery.yaml history 2
```

*Expect:* the words that went and came, below them the test results and the model.

*To think about:* the questions of change 1 reached the right position in, say, 100%, and those of change 2 in 97%. Did change 2 make it worse? Only the
two numbers within one line can tell you, because they come from the same questions. [ADR-0034, 4](../adr/0034-charter-history.md) says why.

## 2. A change by hand

You tidy up the Office, and a topic goes missing:

```bash
sed -i.bak 's/answers: orders, /answers: /' bakery.yaml
./deploy/charters.sh bakery.yaml history
```

*Prediction:* is it in the history already? No, but the last line says that the Office was edited by hand.

Nobody else answers questions about orders. *Prediction:* would a review of the new file notice? Say `y` and see. If it suggests something, press Enter for none:

```bash
./deploy/charters.sh bakery.yaml
```

*Expect:*
- Before you say `y`, it names the Office, and says that its old charter goes to your model provider for this.
- The review itself finds nothing about orders. It writes its questions from the charters, and none of them names orders any more.
- Right after it: `Your edits by hand since change 2: Office`, and `WORSE`, with questions about orders that don't reach the Office any more, or less often.
- At the end, the command that brings the old charters back.

*To think about:* it can't know whether you meant it. Perhaps the bakery takes no more orders. That's why it only tells you
([ADR-0037](../adr/0037-edits-by-hand-are-tested.md), 6).

## 3. Back

```bash
./deploy/charters.sh bakery.yaml restore 2
```

*Expect:* your own edit is change 3 already, and change 4 brings `orders` back. After `y`:

```bash
./deploy/charters.sh bakery.yaml history
```

*Expect:* four changes. Change 3 is "edited by hand", with its numbers before and after, and "worse". Nothing was removed: `restore 3` would bring your
edit back. This time no model was asked.

## 4. In the running OrgAsk

**Only with an empty installation:** the bakery would replace your own org. Start it with a port for questions
([README](../../README.md#running-it-with-docker)), and give the Kitchen a new topic by hand:

```bash
unset ORGASK_JAR      # if you set it in section 0: here Docker does it
[ -f .env ] || ./deploy/init-env.sh
docker compose -f compose.yaml -f compose.dev.yaml up -d --build --wait
sed -i.bak 's/answers: bread/answers: recipes, bread/' bakery.yaml
./deploy/org.sh bakery.yaml
```

*Expect:* below the positions, it says where their charters come from: that of the Owner from change 1, that of the Office from
change 4, and that of the Kitchen from no change yet. After `y`, your edit is change 5, though you never ran `charters.sh`.

Now ask something, and look at what the decision was made with:

```bash
sleep 5       # until the permissions know the new org
sql() { docker compose exec -T postgres psql -U postgres orgask -c "$1"; }
id() { docker compose exec -T postgres psql -U postgres -At orgask -c "select id from $1"; }
curl -s -H "X-OrgAsk-Tenant: $(id tenants)" -H "X-OrgAsk-User: $(id "users where display_name = 'Ida'")" -H "Content-Type: application/json" \
  localhost:8080/api/v0/cases -d "{\"originNodeId\": \"$(id "nodes where title = 'Owner'")\", \"question\": \"Who has the recipe for rye bread?\"}"
sleep 10
sql "select n.title, v.version, c.number as change, c.made_by, c.how, c.reasons
     from tasks t, jsonb_each_text(t.routing_decision -> 'charters') seen
     join nodes n on n.id = seen.key::uuid join charter_versions v on v.node_id = n.id and v.version = seen.value::int
     left join charter_changes c on c.id = v.change_id where t.depth = 0"
```

*Expect:* three rows: the Owner's charter and those of the two positions that it could ask, each with its change. The Kitchen's is the one that you
just edited. (If `curl` says "Not Found", the permissions don't know the new org yet. Try again after a few seconds.)

```bash
sql "update charter_versions set summary = 'everything'"
```

*Prediction:* you're the database's superuser here. Does it work? No: a stored version never changes.

## 5. Something that must go

This goes on with the running OrgAsk of section 4. Somebody writes a private number into a charter, and you load it:

```bash
sed -i.bak 's/answers: orders/answers: orders (or ring Ida at 0151 234)/' bakery.yaml
./deploy/org.sh bakery.yaml
```

Ida doesn't like that. So take it out again, and erase it. When it asks what has to go, type `0151 234`:

```bash
sed -i.bak 's/ (or ring Ida at 0151 234)//' bakery.yaml
./deploy/org.sh bakery.yaml erase
```

*Prediction:* does it work? Not yet: you have changed the file, but OrgAsk still routes questions with the charter that has the number. Load the file,
and try again:

```bash
./deploy/org.sh bakery.yaml
./deploy/org.sh bakery.yaml erase
```

*Expect:* a list with one version in the database and one change in the history, each with a quote. After `y`, both are empty. At the end it names a file that still has the
number, `bakery.yaml.bak`: your own copy, from `sed`.

```bash
./deploy/charters.sh bakery.yaml history 6
sql "select n.title, v.version, v.summary, v.erased_at is not null as erased from charter_versions v join nodes n on n.id = v.node_id order by 1, 2"
sql "select action, details from audit_events where action like '%erased%'"
```

*Expect:* change 6 is still there, with who and when, but "what it said after this change was erased". The audit log says which version was erased, and not what it said.

*To think about:* why does the whole charter go, and not only the number? [ADR-0036, 3](../adr/0036-erasing-what-a-charter-says.md) says why. What would you miss?

## 6. When something is wrong with the file

```bash
echo "<<<<<<< HEAD" >> bakery.history.jsonl      # what Git leaves behind after a conflict
./deploy/charters.sh bakery.yaml
```

*Expect:* it stops before it costs anything, and names the last line.

## 7. Clean up

```bash
rm bakery.yaml* bakery.history.jsonl
docker compose down -v       # only if you started section 4: this deletes the whole database
```

## Not built yet

The running OrgAsk doesn't point out a change that goes wrong with real questions (#51).

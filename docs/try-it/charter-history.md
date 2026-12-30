# Try it: what changed, and back again

Hands-on check of [ADR-0034](../adr/0034-charter-history.md). You let OrgAsk change a charter, change one yourself, look at both in the history,
and go back. About 10 minutes and 3 cents.

## 0. What you need

The key of your model provider in `.env`, as in `MODEL_API_KEY=…`. OrgAsk doesn't have to run. Without Docker, do this first:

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

You know better, and give the Kitchen a topic that makes no sense there:

```bash
sed -i.bak 's/answers: bread/answers: invoices, bread/' bakery.yaml
./deploy/charters.sh bakery.yaml history
```

*Prediction:* is it in the history already? No, but the last line says that the Kitchen was edited by hand.

## 3. Back

```bash
./deploy/charters.sh bakery.yaml restore 2
```

*Expect:* it says that your own edit becomes change 3 first, and that change 4 takes `invoices` away again. After `y`:

```bash
./deploy/charters.sh bakery.yaml history
```

*Expect:* four changes. Nothing was removed: `restore 3` would bring your edit back. No model was asked.

## 4. When something is wrong with the file

```bash
echo "<<<<<<< HEAD" >> bakery.history.jsonl      # what Git leaves behind after a conflict
./deploy/charters.sh bakery.yaml
```

*Expect:* it stops before it costs anything, and names line 5.

## 5. Clean up

```bash
rm bakery.yaml* bakery.history.jsonl
```

## Not built yet

An edit by hand isn't compared with the charters before it, only reviewed. The history isn't taken along by `org.sh`, so the running OrgAsk knows
nothing about it (#51).

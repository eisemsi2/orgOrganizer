# Try it: what is my installation missing?

Hands-on check of [ADR-0038](../adr/0038-setup-check.md). You break an installation in five ways, and each time `check.sh` says what's wrong
and how to fix it. You need Docker and a model key. About 15 minutes, and less than a cent.

**Use a trial installation**, in a folder of its own. With one that people use, sections 3 and 4 would stop their questions for a moment.

## 0. Start

```bash
./deploy/init-env.sh
docker compose up -d --build --wait
```

## 1. Nothing is set up yet

```bash
./deploy/check.sh; echo "exit code $?"
```

*Prediction:* the database, the permissions and the questions are `ok`. `Your org` is `WRONG`, because there is none yet, and the line below it says
which commands make one. Model shows a `?`: without an org nobody knows which model. Slack is a `note`: it's off, and that may be what you
want. The exit code is 1.

## 2. A key that OrgAsk doesn't know yet

Set up the example, without a key in `.env`:

```bash
cp deploy/org.example.yaml org.yaml
./deploy/org.sh org.yaml        # y
./deploy/check.sh
```

*Prediction:* only `Model` is wrong now: `MODEL_API_KEY isn't set`. Now add `MODEL_API_KEY=…` to `.env` with an editor, and **don't** restart:

```bash
./deploy/check.sh               # still wrong
docker compose up -d --wait
./deploy/check.sh               # fine, and exit code 0
```

*Why is it still wrong the first time?* The OrgAsk that's running has the settings from when it started. So `check.sh` looks from inside it
and sees what it sees. Reading `.env` again would have said "fine" while every question fails.

## 3. A model that doesn't exist

In `org.yaml`, change `routing: muse-ember-1.1` to `routing: muse-amber-1.1`, load it with `./deploy/org.sh org.yaml`, and check again.

*Prediction:* the line names the model with the typing mistake, and not the other one. Change it back and load it again.

## 4. Something isn't running

```bash
docker compose stop spicedb
./deploy/check.sh               # Permissions is wrong, everything else is checked anyway
docker compose stop orgask
./deploy/check.sh               # the first line says that OrgAsk isn't running
docker compose up -d --wait
```

*Prediction:* the second time, `Questions` is still `ok`: Temporal keeps them until OrgAsk is back.

## 5. OrgAsk doesn't start

Add three lines to `.env`. The tokens are made up, and that's the point:

```
ORGASK_SLACK_ENABLED=true
SLACK_BOT_TOKEN=xapp-made-up
SLACK_APP_TOKEN=xoxb-made-up
```

```bash
docker compose up -d            # without --wait: it never gets ready
./deploy/check.sh
```

*Prediction:* OrgAsk isn't ready, and the two lines for `Slack` say why: the tokens are in each other's place. Swap them, run both commands
again, and now Slack itself refuses them.

With real tokens, `People` comes as well: one line for everybody who holds or covers a position and has no full account in your Slack with the
address from `org.yaml`. The [Slack guide](slack.md) explains how to get the tokens.

## 6. Clean up

```bash
docker compose down -v          # deletes this installation with everything in it
```

## What it doesn't tell you

- **What a tool's token may read:** if an agent has tools, the check connects to their servers and compares the names, but it reads nothing. A token
  that GitHub accepts may still not reach the one repository. The [tools guide](agent-tools.md#experiments) has an experiment for it.
- **Next week:** it finds what's wrong now. Nothing reports a key that stops working later.
- **In a big company it takes a while:** Slack answers about 50 address questions a minute.

# Try it: from a list of people to an org file

Hands-on check of [ADR-0033](../adr/0033-org-from-a-list.md). You paste a list, correct what OrgAsk understood, and get an org file with the
first charters. Nobody is asked. About 10 minutes and 5 cents.

## 0. What you need

The key of your model provider in `.env`, as in `MODEL_API_KEY=…`. OrgAsk doesn't have to run. Without Docker, do this first:

```bash
./gradlew :app:bootJar
set -a; source .env; set +a
export ORGASK_JAR=app/build/libs/app.jar
```

## 1. Paste a list

```bash
./deploy/charters.sh workshop.yaml
```

There is no such file yet, so it asks for your company's name (`Workshop`) and the model (Enter). Then paste your own list, or this one, and
type a line with only a dot:

```
Uma Stone - runs the workshop (uma@workshop.test)
Rob - head of production, rob@workshop.test
	Kim - assembly: machines, night shifts. On holiday until Monday.
	Sales rep: Ann
	Sales rep: Lou
	Repairs: an AI agent
Office - Pat, invoices and holidays
```

*Before you type the dot:* what doesn't the list say? Which two titles can't stay as they are?

*Prediction:* seven positions as a tree.

- A `?` behind Rob and Pat: the list doesn't say that they report to Uma.
- "Sales rep - Ann" and "Sales rep - Lou", because a title can be there only once.
- "On holiday until Monday." under "Not used from your list".
- Below the tree, charters for assembly and office in the words of the list.

## 2. Say what's wrong

It asks whether something is wrong. Type:

> The sales reps report to Pat, and Rob is called Rob Hill

*Prediction:* the same tree with these changes, and Rob's address is still there. Press Enter.

## 3. The rest

- **Addresses:** it asks for the ones that are missing, four in all. Type `kim`, and Enter for the others. It asks again, because that isn't
  an address. Now press Enter four times. They can come later.
- **Go on?** Answer `y`. It asks what people come to each position for that the list says nothing about. Type `strategy` for Uma, `prices, orders` for both
  sales reps, `broken chairs. Repairs take a week` for the agent, and just Enter for Rob.
- Press Enter to write the charters. The review follows, as in [its own guide](charter-review.md). It finds that both sales reps answer the same, and
  asks who should answer about prices and orders. Pick one, or press Enter to leave it.

```bash
cat workshop.yaml
```

*Look at Rob's `answers`:* he typed nothing. Where does it come from?

## 4. What it refuses

- `./deploy/charters.sh workshop.yaml list.txt`, with any file as `list.txt`: a list doesn't replace a file with charters in it.
- `./deploy/org.sh workshop.yaml`, if OrgAsk is running: the file still lacks addresses, and it names the lines.

## What to look at in the code

- `orchestration/.../charters/PeopleList.java`: what goes to the model, and how its answer always becomes one tree
- `org-setup/.../setup/OrgFileWriter.java`: writes a new file; `OrgFileEditor.java` changes one that exists
- `start` in `deploy/charters.sh`: nothing is written before you've seen it

*Two questions to think about:* the names go to the model and the addresses don't. What would get worse without the names? And why does code
decide who is at the top, although the model was told to name exactly one?

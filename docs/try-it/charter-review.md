# Try it: are my charters clear?

Hands-on check of [ADR-0028](../adr/0028-charter-review.md), [ADR-0029](../adr/0029-charter-suggestions.md) and
[ADR-0032](../adr/0032-who-answers.md). You review an org with five planted problems, decide who answers, let OrgAsk suggest and
test changes, pick some, and fix the rest yourself. Nobody else is asked. About 15 minutes and 35 cents.

## 0. What you need

The key of your model provider in `.env`, as in `MODEL_API_KEY=…`. OrgAsk doesn't have to run. Without Docker, do this first:

```bash
./gradlew :app:bootJar
set -a; source .env; set +a
export ORGASK_JAR=app/build/libs/app.jar
```

## 1. An org with problems

```bash
cat > coffee.yaml <<'Y'
company: Coffee machines
people:
  mia: { name: Mia, email: mia@coffee.test }
  tom: { name: Tom, email: tom@coffee.test }
  lea: { name: Lea, email: lea@coffee.test }
model:
  url: https://api.meta.ai/v1
  key: env:MODEL_API_KEY
  agents: muse-spark-1.3
  routing: muse-ember-1.1
org:
  title: Founder
  held by: mia
  answers: strategy, funding
  reports:
    - title: Head of Customers
      held by: tom
      answers: customers, their orders, complaints and payments
      reports:
        - title: Support
          held by: lea
          answers: customer questions, returns, refunds, broken machines
          knows: Customers can return a machine within 14 days.
        - title: Billing
          answered by: agent
          answers: invoices, payment problems, refunds, discounts
          knows: |
            Invoices are due after 30 days. Customers can return a machine within 30 days.
            Discounts above 10% need Tom's approval.
    - title: Head of Product
      held by: tom
      answers: the roadmap, coffee machines, new features
      reports:
        - title: App
          answered by: agent
          answers: the mobile app, app releases, outages of the cloud service
        - title: Special projects
          held by: lea
          answers: Owns several topics.
Y
```

*Before you run anything:* find the five problems yourself. Which question would get stuck, and at whose charter?

**One question.** Follow a single question first. This takes a few seconds and less than a cent:

```bash
./deploy/charters.sh coffee.yaml where "The cloud service is down. Who is on it?"
./deploy/charters.sh coffee.yaml where "Can I get my money back?"
```

*Prediction:* the first one ends at the Founder, 5 of 5 times, although App answers "outages of the cloud service". The router says why: no report's
charter covers it. The second one goes to Support and Billing.

**All of them.** Now the review, which writes its own questions:

```bash
./deploy/charters.sh coffee.yaml
```

Answer `y`. *Prediction for the first part, after about a minute:*

1. **Billing or Support: who should answer?** Both answer refunds.
2. **The charter of Head of Product** doesn't name outages. The founder's router sees only that charter, not App's below it.
3. **Special projects** names nothing to ask about.
4. **Different facts:** 14 against 30 days.
5. **The agent of App** has no facts, so it can't answer even what reaches it.

The questions are new every time, so yours differ, and there can be up to three more findings.

## 2. Decide who answers

*Prediction:* it asks **"Who should answer questions about refunds?"**, with Support and Billing below, because both charters say
"refunds". It may also ask about the time to return a machine. It doesn't ask about outages: only App's charter names them.

- Type `9`, then `Head of Customers`. It asks again both times. Why can't the head of both be chosen?
- Type `Billing`, or its number. For another topic, press Enter.

## 3. Pick from the changes

It needs one to three more minutes. *Prediction:* one is called something like "Refunds: Billing answers", as you decided. In all, two to five changes, for the first two problems and perhaps for
broken machines. Each one names a topic, who answers it, the words that change, and how new questions about it went before and
after.

*Before you pick:* outages should be BETTER, from about 0% to more than 80%. Why was it 0%? And if there's a change that says CAN'T TELL:
how high was its number before?

- Type `9`. It asks again, because there is no change 9.
- Type `all`, or only the numbers you agree with.
- Then it asks for facts that the agents lack ([ADR-0031](../adr/0031-facts-for-agents.md)). Press Enter each time: in step 4 you add
  some to the file yourself.

```bash
diff coffee.yaml.2* coffee.yaml     # only the lines you picked
```

To go back, copy the old file over the new one. OrgAsk itself still knows nothing of this, until you run `org.sh`.

## 4. What only you can fix

A model would have to make these up, so it doesn't suggest anything. In `coffee.yaml`:

- **Support and Billing:** decide between 14 and 30 days, and delete the other sentence
- **App:** add `knows: Version 4.2 comes out on 12 January. The cloud service is up. The last outage was on 3 December.`
- **Special projects:** delete the position

Run `./deploy/charters.sh coffee.yaml` again, and press Enter whenever it asks something. *Prediction:* most of the five are gone, and
more questions reach the right position and nobody else. One to four other points remain, and they differ from run to run:

- **"Can you help a customer with a question?"** goes to several, because "customer questions" is a vague topic.
- **An agent still lacks an answer:** Billing doesn't know how a refund works, and three facts don't cover every question about an
  app.

Ask your first question again: `./deploy/charters.sh coffee.yaml where "The cloud service is down. Who is on it?"`. If you picked the change for Head of
Product, it now gets to App.

You don't have to get to zero. If two positions get a question, the asker still gets an answer. Fix what would go wrong often, or
where the wrong position would answer.

## 5. What it refuses

- `held by: tim` under Support: the mistake is listed with its line, and nothing is sent.
- Delete the line with `routing:`. Without a routing model OrgAsk asks everyone, so there's nothing to review.

## What to look at in the code

- `orchestration/.../charters/Chart.java`: the way down the org with the product's `LlmRouter`
- `orchestration/.../charters/RoutePreview.java`: one question, five times
- `orchestration/.../charters/CharterReview.java`: what becomes a finding, and what doesn't
- `orchestration/.../charters/Decider.java`: when a person has to decide, and when the charters already settle it
- `orchestration/.../charters/Trials.java` and `Comparison.java`: how a change is tested, and when it's better or worse
- `org-setup/.../setup/OrgFileEditor.java`: how a change gets into the file while your comments stay
- `ArchitectureTest.theCharterReviewCannotAskAnyone`: why it can't write to anybody

*Two questions to think about:* why does the review stop when the provider fails, although a real question goes on without it? And
why may the model that suggests a change not see the questions that test it?

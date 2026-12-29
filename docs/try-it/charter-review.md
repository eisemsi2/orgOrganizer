# Try it: are my charters clear?

Hands-on check of [ADR-0028](../adr/0028-charter-review.md). You review an org with five planted problems, fix them, and review
it again. Nobody is asked and nothing is changed. About 10 minutes and 5 cents.

## 0. What you need

The key of your model provider in `.env`, as in `MODEL_API_KEY=…`. OrgAsk doesn't have to run.

With Docker, use `./deploy/charters.sh coffee.yaml` wherever this guide says `charters`. Without Docker:

```bash
./gradlew :app:bootJar
set -a; source .env; set +a
charters() {   # what deploy/charters.sh does, without Docker
  java -jar app/build/libs/app.jar charters estimate < coffee.yaml || return 1
  printf 'Go on? [y/N] '; read -r answer
  [ "$answer" = y ] && java -jar app/build/libs/app.jar charters review < coffee.yaml
}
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

*Before you run it:* find the five problems yourself. Which question would get stuck, and at whose charter?

```bash
charters
```

*Prediction:*

1. **Billing or Support: who should answer?** Both answer refunds.
2. **The charter of Head of Product** doesn't name outages. The founder's router sees only that charter, not App's below it.
3. **Special projects** names nothing to ask about.
4. **Different facts:** 14 against 30 days.
5. **The agent of App** has no facts, so it can't answer even what reaches it.

The questions are new every time, so yours differ, and there can be one or two more findings.

## 2. Fix them

In `coffee.yaml`:

- **Support:** `answers: customer questions, returns, broken machines`, and below it `leaves to others: refunds (Billing)`
- **Billing:** `answers: invoices, payment problems, all refunds, discounts`, and delete the sentence with "within 30 days"
- **Head of Product:** `answers: the roadmap, coffee machines, new features, the mobile app and its cloud service with outages`
- **App:** add `knows: Version 4.2 comes out on 12 January. The cloud service is up. The last outage was on 3 December.`
- **Special projects:** delete the position

Run `charters` again. *Prediction:* the first four are gone. Three or four other points remain, and they differ from run to
run:

- **"A customer's machine is broken"** also goes to Billing, App or Head of Product. Nobody under Head of Product answers for the
  machines themselves. That's a real gap, and only a person can decide who fills it.
- **"Can you help a customer with a question?"** goes to several, because "customer questions" is a vague topic.
- **An agent still lacks an answer:** Billing doesn't know how a refund works, and three facts don't cover every question about an
  app.

You don't have to get to zero. If two positions get a question, the asker still gets an answer. Fix what would go wrong often, or
where the wrong position would answer.

## 3. What it refuses

- `held by: tim` under Support: the mistake is listed with its line, and nothing is sent.
- Delete the line with `routing:`. Without a routing model OrgAsk asks everyone, so there's nothing to review.

## What to look at in the code

- `orchestration/.../charters/Chart.java`: the way down the org with the product's `LlmRouter`
- `orchestration/.../charters/CharterReview.java`: what becomes a finding, and what doesn't
- `ArchitectureTest.theCharterReviewCannotAskAnyone`: why it can't write to anybody

*A question to think about:* why does the review stop when the provider fails, although a real question goes on without it?

# ADR-0032: When two positions get the same question, a person decides who answers

- **Status:** Accepted (2026-12-30). Decided by the user on 2026-12-28 (#47): people decide who should answer, instead of approving wording.
- **Date:** 2026-12-30

## Context
The most frequent finding between two charters is an overlap: "Billing or Support: who should answer?" Until now the model that
suggests changes also picked the position (ADR-0029). It picks the one whose charter fits best, but both charters say "refunds", so
that's a guess about how the company works. Whoever wanted the other position had to say no and change the file by hand.

This is about writing charters, before anybody asks a real question. Once OrgAsk runs, an overlap stops nothing: both positions are
asked, their manager's position merges the answers, and its holder reviews them if they contradict each other (ADR-0022).

## Decision

**1. The same command asks, after the review and before any change is written.** Whoever runs it decides, and nobody else in the
company is asked. It shows the topic, the test questions with where
they went, and who could answer:

```
1 of 2. Who should answer questions about refunds?

     "How do I arrange a refund for a customer?"
        went to Billing, Support

   1  Support  its charter says "refunds"
   2  Billing  its charter says "refunds"
  >
```

A number picks one of them. The title of another position works too. Enter leaves it as it is, and then no change is suggested for
this topic.

**2. It asks only if the charters leave it open.** If exactly one of the positions that got the question names the topic, it's settled:
the others only need clearer words. If several name it, or none, a person decides. A manager's "refunds (Billing)" is Billing's claim, not
a second one.

**3. A model sorts, code decides what counts.** One call sorts all shared questions by topic, over all findings, and quotes the words of each charter.
Everything else is code: the candidates are the positions that got the questions, and a quote counts only if it's really in
"answers" or "knows" of that charter. If the call fails, everything goes on as in ADR-0029, and the output says so.

**4. The decision binds the model.** For a decided topic, only suggestions with this owner and this topic are accepted. The wording is
still tested on new questions, and still goes into the file only if the person picks it. Decided and settled topics come before all other
suggestions, and one without a usable change is named. A question that belongs to a topic is taken out of every other finding too.
Otherwise a change for "Head keeps it" could give refunds to Support after the person said Billing.

**5. At most five decisions per run,** those with the most questions first. The rest come up in the next run.

**6. Two processes.** The org file arrives on standard input, so the program can't ask anything while it runs. `charters suggest`
prints what is open as one word, the script asks, and `charters suggest <state> <who answers>…` goes on. The second one checks every
position against the file again. If the provider fails, the decisions are kept.

## What was measured
With `muse-ember-1.1`, on 2026-12-30:

| Org | Runs | Asked |
|---|---|---|
| the guide's six positions, two of them with "refunds" | 9 | about refunds in 9 of 9, about the return period in 6 |
| four positions in German, two of them with "Liefertermine" | 6 | about these in 6 of 6 |
| ten positions with long charters that name what they leave to others | 5 | once, in 1 of 5. Everything else was settled |

What the decision did to new questions about the topic, which reached only the chosen position:

| Decision | Before | After |
|---|---|---|
| refunds: Billing | 25% | 100% |
| return period: Billing | 0% | 100% |
| return period: App, which has nothing to do with it | 0% | 100% |
| refunds: App | 0% | 8%, "can't tell" |
| Liefertermine: Werkstatt | 0% | 100% |

These are single runs. The fourth line shows why the test stays: a decision alone doesn't make the router follow it.

**Languages:** the German org first got the topic "delivery dates" and the change `leaves to others: delivery dates (Werkstatt)`. The model
is now told to use the language of the charters. Since then the topic was German in 5 of 5 runs.

**Cost:** about 0.2 cents for sorting in the org of ten. The second process has to follow the review's other questions again,
an estimated 1 cent for six positions.

## Consequences
- The topic's label comes from the model and can be off. In one of eleven sortings, a question about what may be *said in public*
  about a topic got the topic itself as its label. The person sees the label in the change before picking it. A stricter
  instruction was tried and left out, because it hid a real decision in 4 of 4 tries.
- A position above one of the candidates can't be chosen. It gets the question first anyway, so no test could show a difference.
- The state is one argument. Linux allows 128 KB, enough for about 200 positions (600 bytes each in the guide's org). A command for one team at a time would lift that.
- The decision isn't kept as a lasting test question yet. That comes with versions (#51).

## Alternatives
- **Asking about every overlap:** simple, but many are settled by the charters already, and people stop reading.
- **Asking about each question instead of each topic:** several questions with the same answer, and no name for the topic.
- **The model proposes, the person confirms:** a default gets a yes without thinking. The list has no recommendation on purpose.
- **Keeping the program open to ask:** needs the file by another way than standard input, which would tie it to paths inside
  the container (ADR-0026).

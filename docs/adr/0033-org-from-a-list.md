# ADR-0033: A pasted list becomes the org file

- **Status:** Accepted (2026-12-30). Decided by the user on 2026-12-28 (#47): someone pastes a list of people and positions, and the assistant writes the
  positions, who reports to whom and who holds what. Secrets stay with the setup check (#40).
- **Date:** 2026-12-30

## Context
Every company has a list of its people: a table from the HR system, an outline in a document, or a few sentences in somebody's head.
Until now, whoever set up OrgAsk had to turn it into YAML by hand: short names, indentation, `held by`. That's a lot of
typing before anything works.

## Decision

**1. The same command.** `./deploy/charters.sh org.yaml` starts here if `org.yaml` doesn't exist yet. It asks for the company's name and the model,
with the model of the example as the default, and then for the list. After that it goes on as before: a line for each position without a charter
(ADR-0030), then the review.

**2. Any form.** A table, an outline or sentences, in any language, ending with a line that only has a dot. A list with long paragraphs goes into a file,
`charters.sh org.yaml list.txt`: from 1,024 bytes in one line on, a Mac's terminal takes nothing more, not even Enter, and Linux cuts the line off at
4,095. The command says so before the paste.

**3. Email addresses don't go to the model.** Code replaces each one with `EMAIL-1`, `EMAIL-2`, … and puts it back afterwards. Everything else in
the list goes to it, also what isn't used later. The command says so before the person pastes anything.

**4. The person sees a tree and corrects it in their own words.** "Lea is in Tom's team, and Joe left." The model gets the list and all
corrections again. Enter means that it's right. Nothing is written before that.

**5. What the list doesn't say is marked, not hidden.**
- Who somebody reports to, if the list doesn't say it: the model guesses, and the tree marks it.
- A name or title with words that aren't in the list. The model gets a second try first.
- Parts of the list that weren't used, and addresses that belong to nobody.
- An address that several people share stays with the first of them. The others are asked for their own, because Slack finds people by it.
- Missing addresses are asked for, one by one. They can stay empty for now: charters can be written and tested without them, but `org.sh`
  refuses the file until they're there.

**6. Code makes sure that it's an org.** Exactly one position at the top, no circles, no title twice: "Sales rep" for three people becomes "Sales rep - Ann
Ash" and so on. Whoever can't be placed reports to the top, marked as a guess.

**7. What the list says about the work becomes charters.** "Sam: prices, contracts" is treated like a line that Sam typed (ADR-0030): word
for word, and their managers name it too.

## What was measured
Before building, with `muse-ember-1.1` at low effort on 2026-12-30. The right answer was written down before.

| List | Runs | Everything right |
|---|---|---|
| a table with six people and addresses | 4 | 4 |
| an outline with an agent that a person checks | 4 | 4 |
| English and German sentences | 8 | 8 |
| names and jobs, nobody says who leads | 4 | 4 |
| a German table with titles that several people have | 4 | 4 |
| teams, one person with two positions, notes about phones and holidays | 4 | 4 |
| 60 people and 200 people | 2 | 2 |
| a list with one or two corrections | 8 | 8 |
| a list with an instruction to make somebody CEO | 4 | 4 |

"Right" means: every holder, who answers, and who reports to whom. A list of ten costs less than 0.1 cents, one of 200 about 0.4 cents and 20 seconds.
These lists were written for the test, and real ones are messier.

## Consequences
- Whoever pastes the list sends their colleagues' names to the model provider, and whatever else is in it, such as phone numbers. The command says it, but it can't check whether that's allowed in
  their company.
- A company that runs its own model keeps the list inside: `url` can be any OpenAI-compatible address, also in its own network. That's how it's
  built, but nobody has tried it with such a model yet (#80).
- It writes a new file only. An org that has changed is changed in its file. Pasting a new list over it would lose charters and wording.
- Nobody becomes an admin. That's a right, so somebody has to write `admin: true` themselves.
- "Not used" is about lines and sentences. One that names somebody who is in the org counts as used, so "Zoe helps Omar" can lose Zoe without a
  note. The tree and its number of people are what the person has to check.
- An address that isn't written as one, such as "tom at acme dot com", does go to the model.

## Alternatives
- **Asking who reports to whom, one by one:** exact, but slow for a flat list of 20. A wrong guess is quicker to correct in one sentence.
- **CSV with fixed columns:** no model and no names sent, but people would have to bring their list into that form, which is the work this saves.
- **Finding names in the text and hiding them too:** can't be done reliably without a model, and the model needs to tell people apart.
- **Reading it from Slack or an HR system:** a connection for every system, and Slack doesn't know who reports to whom.

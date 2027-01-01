# ADR-0038: One command says what an installation is missing

- **Status:** Accepted (2027-01-01)
- **Date:** 2027-01-01

## Context
Many things have to fit together before the first question gets an answer: four programs, a model key, two Slack tokens with the right scopes, and everybody's address.
If one doesn't, OrgAsk often says nothing. The worst case is a wrong address. Max should answer, Slack doesn't know Max's address, and so Max never hears about the
question. The only trace is a line in the log. Whoever asked just waits.

## Decision

**1. `./deploy/check.sh` checks everything and prints one line for each item:** fine, or what's wrong and how to fix it, in words that need no knowledge of OrgAsk's
parts. It exits with an error if something is wrong, so scripts can use it.

**2. It looks from inside the OrgAsk that's running.** Somebody corrects a key in `.env` and forgets to restart. A check that reads `.env` again would say "fine", while
the running OrgAsk still has the old key. Inside the running container it sees what OrgAsk sees. Only if OrgAsk isn't running or never gets ready, for example
because of a wrong Slack token, it starts a container of its own, which ends with the check.

**3. It tries things out, in the way OrgAsk uses them.** It doesn't just look whether a setting is there:

| Item | Wrong if |
|---|---|
| Database | it can't be reached, its tables are missing, changed or newer than this OrgAsk, or its user can bypass row-level security |
| Permissions | SpiceDB can't be reached, doesn't have the rules of this version, or knows something else about the org than the database |
| Questions | Temporal can't be reached, the namespace is missing, or no OrgAsk is there to work on questions |
| Your org | there is no company yet |
| Model | the key is missing or refused, a model doesn't exist, or it can't answer in the form that OrgAsk needs |
| Slack | a token is missing or refused, or the app lacks a scope |
| People | somebody holds or covers a position, and Slack has no full member with their address, or that account belongs to somebody else in OrgAsk |
| Tools *(9)* | an agent doesn't get a tool that somebody switched on for it |
| Safety | OrgAsk believes whoever says who they are (`ORGASK_DEV_IDENTITY`) |

**4. It asks each model one tiny question.** Only that shows that the key, the name and the answer format are right, and a list of models isn't something every
provider has. With Muse Ember 1.1 and Muse Spark 1.3 a check costs
about a tenth of a cent (measured), and the question says nothing about your company.

**5. It changes nothing.** No message in Slack, no row in the database, and no link between a person and a Slack account. That happens when the first question
comes. It opens no second Slack connection, because Slack would send it a part of the real questions.

**6. One broken item doesn't hide the others.** If the database is down, it still checks the Slack tokens, and says which items it couldn't check. Those get a `?`
and not a `WRONG`, and the check doesn't pass. The same goes for what only needs a moment: after `docker compose down` and `up`, Temporal is there but can't say
anything about questions for up to a minute. The check looks three times within some seconds before it reports anything like that.

**7. It never prints a secret.** It names the setting, such as `SLACK_BOT_TOKEN`, and never its value. It does print names and addresses of people it can't reach, for
whoever runs it has the org file anyway.

**8. Slack that is off isn't an error.** Somebody may want to try the REST API first. It's said, but the check passes.

**9. The tools of agents** *(amendment 2027-01-01, #40, Proposed).* When a tool server refuses the token, an agent answers from its charter alone. Whoever asked
gets a poorer answer, and nobody is told why. So the check does what the agent does first: it connects to each server with the token of the position's holder and
lists the tools.
- **It calls no tool,** so it reads nothing from GitHub or anywhere else. The price: it can't see whether the token may read the one repository that was allowed.
- **It asks for the tools in the same place as the agent** (`AgentToolQueries`), so the two can't disagree about who may use what.
- **`WRONG`** is whatever somebody switched on and the agent doesn't get: the token is missing, expired or refused, the server can't be used, it doesn't have the
  tool, or the tool can't be limited to what the holder allowed.
- **A `note`** is a tool whose holder has changed. That it stops working is the rule (ADR-0025 §1): the new holder decides again, with a token of their own.
- Without any tools there's no line, because most companies have none. Servers and tools have the names that people gave them in OrgAsk. Nothing that a server says
  is printed.

## Consequences
- What it says how to fix is written for Docker (`docker compose up -d`). Without Docker the same things are wrong, but you restart OrgAsk your own way.
- It can take a while in a big company: Slack answers about 50 address questions a minute. It waits when Slack asks it to.
- It's most useful when OrgAsk doesn't start: a wrong Slack token fills the log with a stack trace, and the check names the token.
- It finds what is wrong now. Nothing tells you when a key stops working next week.
- Comparing permissions covers the org (company, positions), not every old question, so its length depends on the org and not on its history.
- What it finds can be repaired with a command that it names. If SpiceDB has lost something, that's `deploy/refill-permissions.sql`: it only puts everything on
  OrgAsk's list again, and OrgAsk compares and corrects, as it does after every change.
- It has to follow the same rules as the code that sends messages. A test compares the two, so that they can't drift apart.
- Private graphs never show up, not even as a number or as the name of a model that only they use (FR-D2).

## Alternatives
- **Check at every start, and refuse to start:** one wrong address would stop everybody's questions.
- **A page in the browser:** nobody can log in yet.
- **A health check that reports it all:** Docker asks every five seconds, and each time the model and Slack would be asked as well. It also has nobody who reads it.
- **Only `docker compose run`, as `charters.sh` does:** simple, but it would miss the forgotten restart from 2.

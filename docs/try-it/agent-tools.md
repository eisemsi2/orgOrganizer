# Try it: agents with tools (GitHub over MCP)

Hands-on check of [ADR-0025](../adr/0025-agent-tools-over-mcp.md). By the end, Backend on-call bot reads the issues
of one of your GitHub repositories with **your** token, and nothing it learns reaches Maya until you, as the bot's
holder, approve, rewrite or withhold each statement. You'll also see:
- who may set tools up, and the 404s for everyone else;
- the evidence behind each statement;
- what Maya gets when you withhold, or when you don't decide in time;
- the audit trail.

Time: about 30 minutes, plus 3 minutes of waiting in experiment 3. Cost: around one cent per
question, or 2 to 3 cents when the agent reads a file (measured 2026-12-29). GitHub costs nothing.

## 0. Before you start

You need the org, charters and model from [Try it: LLM routing and agent answers](llm-routing-and-agents.md),
steps 0–2:

```
CEO (Maya)                         ← tenant admin: registers the GitHub server
└── VP Engineering (Priya)
    └── Backend on-call bot        ← agent; Priya becomes its holder and switches GitHub on with her token
```

**A GitHub token, in your own terminal only.** Create a
[fine-grained personal access token](https://github.com/settings/personal-access-tokens/new):
- repository access: **only select repositories**, one repository of yours with a few open issues;
- permissions: **Issues: read-only** and **Contents: read-only**, nothing else;
- a short expiry (7 days).

Never paste the token into a chat, a file in the repo or the database. OrgAsk stores only the name of the
environment variable that holds it (`env:ORGASK_TOOL_GITHUB_TOKEN`) and reads the value when the agent runs. Tool
token variables must start with `ORGASK_TOOL_`: any other name is refused, so an admin can't point a credential at
a server secret such as the database password.

**Coming from an earlier run of this guide?** Your credential still names `env:GITHUB_MCP_TOKEN`, which is no longer
resolved: the bot answers from its charter. Export `ORGASK_TOOL_GITHUB_TOKEN` instead, and bind it again as in step 2.

Start the app on this branch, in the terminal where you export the token:

```bash
git checkout feature/agent-tools
export ORGASK_TOOL_GITHUB_TOKEN=...       # typed or pasted here only; gone when this terminal closes
# same environment as the LLM guide, with MODEL_API_KEY set
./gradlew :app:bootRun
```

Flyway applies two migrations, and your data stays:
- **V13:** servers, credential references, node tool grants, tool calls, the evidence each claim quotes (re-checked
  by a trigger), and per-claim hold decisions;
- **V14:** the scope each call ran under, and suggested summaries.

```bash
T=01900000-0000-7000-8000-000000000001
MAYA=01900000-0000-7000-8000-0000000000a1; PRIYA=01900000-0000-7000-8000-0000000000a3
CAROL=01900000-0000-7000-8000-0000000000a4
BOT=01900000-0000-7000-8000-0000000000c5
H=(-H "X-OrgAsk-Tenant: $T" -H "Content-Type: application/json")
OWNER=your-github-login; REPO=the-repository   # the one the token can read
```

## 1. Give the bot a holder, and make Maya an admin

An agent uses its **holder's** token, so a node without a holder gets no tools ("no holder, no tools"). Priya
becomes the bot's holder. If you did the aggregation-holds guide, Maya is already an admin; the update is harmless.

```sql
-- psql "postgresql://orgask_app:orgask_app@localhost:5432/orgask"
begin;
select set_config('app.tenant_id', '01900000-0000-7000-8000-000000000001', true);
insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at) values
  ('01900000-0000-7000-8000-0000000000d7', '01900000-0000-7000-8000-000000000001',
   '01900000-0000-7000-8000-0000000000c5', '01900000-0000-7000-8000-0000000000a3', 'holder', now());
update users set is_admin = true where id = '01900000-0000-7000-8000-0000000000a1';
commit;
```

Wait 2 seconds for the outbox relay to copy this to SpiceDB.

## 2. Maya registers GitHub and binds Priya's token reference

```bash
SERVER=$(curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" localhost:8080/api/v0/mcp-servers -d '{
  "name": "GitHub", "endpoint": "https://api.githubcopilot.com/mcp/",
  "headers": {"X-MCP-Readonly": "true", "X-MCP-Toolsets": "repos,issues"}}' | jq -r .id)
curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" -X PUT -w '%{http_code}\n' \
     localhost:8080/api/v0/mcp-servers/$SERVER/credentials/$PRIYA -d '{"secretRef": "env:ORGASK_TOOL_GITHUB_TOKEN"}'
```

Expect `204`. `X-MCP-Readonly: true` asks GitHub's server to offer read tools only.

Things that should be refused:

```bash
# a literal token instead of a reference: 400
curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" -X PUT localhost:8080/api/v0/mcp-servers/$SERVER/credentials/$PRIYA \
     -d '{"secretRef": "ghp_abc"}' | jq .detail
# a header that looks like a secret: 400 (tokens go in a reference, never in config)
curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" localhost:8080/api/v0/mcp-servers \
     -d '{"name": "Other", "endpoint": "https://example.com/mcp", "headers": {"Authorization": "Bearer x"}}' | jq .detail
# Priya isn't an admin: 404
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" -o /dev/null -w '%{http_code}\n' localhost:8080/api/v0/mcp-servers
```

`GET /api/v0/mcp-servers` as Maya lists the reference (`env:ORGASK_TOOL_GITHUB_TOKEN`), never a value. OrgAsk never
resolves it here.

## 3. Priya switches GitHub on for her bot, scoped to one repository

Only the holder can: it's her token. Maya, though CEO and admin, gets 404.

```bash
GRANT='{"allowedTools": ["list_issues", "get_file_contents"],
        "allowedScopes": [{"owner": "'$OWNER'", "repo": "'$REPO'"}], "label": "confidential"}'
curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" -X PUT -o /dev/null -w '%{http_code}\n' \
     localhost:8080/api/v0/nodes/$BOT/tools/$SERVER -d "$GRANT"                       # 404
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" -X PUT localhost:8080/api/v0/nodes/$BOT/tools/$SERVER -d "$GRANT" | jq
```

The answer shows `"active": true` (granted by the current holder) and `"holderHasCredential": true`. If either is
false, the agent won't get the tools.

- `allowedScopes`: every call's `owner` and `repo` must match one of these. A call to any other repository is
  refused before it reaches GitHub, even if your token could read it (public repositories too).
- `label`: how sensitive anything from these tools is. Every statement based on it is at least `confidential`.

## 4. Maya asks; nothing reaches her yet

```bash
CASE=$(curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" localhost:8080/api/v0/cases -d '{
  "originNodeId": "'$BOT'", "question": "What are the open issues in '$OWNER'/'$REPO' about, and is anything urgent?",
  "timeout": "PT1H"}' | jq -r .caseId)
sleep 20
curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" localhost:8080/api/v0/cases/$CASE | jq '{status, finalAnswer}'
```

`status` stays `open`, with no final answer: the bot answered, but its statements from GitHub wait at the bot's
node for Priya.

What the bot did, as recorded (run this yourself; it shows tool names and sizes, not the content):

```sql
select ordinal, tool, outcome, output_chars, truncated, label from tool_calls order by created_at desc limit 8;
```

If it read a file (`get_file_contents`), `output_chars` is about the size of that file, and `truncated` is true above
16,000 characters. A value near 100 for every file means the file's text was lost
([#52](https://github.com/eisemsi2/orgOrganizer/issues/52)).

## 5. Priya reviews: each statement with its evidence

```bash
REQUEST=$(curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" localhost:8080/api/v0/inbox | jq -r '.[] | select(.kind == "review") | .requestId')
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" localhost:8080/api/v0/inbox/$REQUEST/review \
  | jq '{perClaim, windowEndsAt, goesUpTo, groups, claims: [.claims[] | {claimId, text, label, held, groupId, summary, evidence}]}'
```

- `perClaim: true`: decided statement by statement.
- `goesUpTo`: the positions the answer passes on its way up (here none: Maya asked at the bot's node, so it goes
  straight to her), who asked, and a note that whoever can view the case at its origin sees it too. A position
  Priya may not see would read "a position you can't see".
- `groups`: held statements whose data came from the same place, e.g. `g2`, `GitHub · you/your-repo`. A repository
  per group, usually. Statements citing nothing are together in a group labelled `No source cited`.
- `summary`: the bot's suggested safe version of a statement, without names, numbers or links. It isn't sent unless
  Priya chooses it, and it's dropped when it quotes the evidence.
- Each held claim's `evidence` names the tool, its arguments and the passage it quotes. The database checked that
  the passage really is in that call's output.
- Every claim is held, including ones from the charter alone: once a tool returned data, the bot could have
  repeated it anywhere, cited or not. They have no evidence to show. A question where the bot's tool calls
  returned nothing (refused, or timed out) isn't held.
- Only Priya sees this. Carol, or Maya, gets 404 for the same request.

## 6. Decide: approve one, rewrite one, withhold the rest

```bash
A=...; B=...   # two held claimIds from step 5
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" -o /dev/null -w '%{http_code}\n' localhost:8080/api/v0/inbox/$REQUEST/claims -d '{
  "claims": [{"claimId": "'$A'", "action": "approve"},
             {"claimId": "'$B'", "action": "rewrite", "text": "One issue needs attention this week."}]}'
sleep 3
curl -s "${H[@]}" -H "X-OrgAsk-User: $MAYA" localhost:8080/api/v0/cases/$CASE | jq '{status, finalAnswer, gaps}'
```

Expect `202`, then Maya sees:
- the approved statement as written;
- the rewrite instead of the original;
- both cited as `(Backend on-call bot, via GitHub)`: the server, never the repository, issue or a link;
- every held statement you left out counted in a `withheld` gap, so the case is `partially_answered`.

The text is rebuilt from your decisions, never the bot's own prose.

**By group.** On a new review, decide a whole group at once and override one statement:

```bash
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" -o /dev/null -w '%{http_code}\n' localhost:8080/api/v0/inbox/$REQUEST/claims -d '{
  "groups": {"g1": "summary"},
  "claims": [{"claimId": "'$A'", "action": "withhold"}]}'
```

Every statement in `g1` goes up as its suggested summary, except `$A`, which is withheld. Use the group ids from
your own review: a `No source cited` group, if there is one, comes wherever its first statement is. A statement without a
summary is withheld too. A group can be `approve`, `summary` or `withhold`, but not `rewrite`: one text can't stand
in for several statements.

## Experiments

1. **Wrong ways to decide.** On a new review (ask again as in step 4):
   - `POST .../approve` or `.../rewrite` is **409**: tool data is never decided as a whole;
   - `/claims` with an unknown action, a rewrite without text, a claim that isn't held, or the same claim twice is
     **400**, with a message saying which.
2. **Withhold everything.** Decide every held claim with `"action": "withhold"`. Maya gets nothing from the bot
   but a gap: "N statements withheld by their reviewer", and the bot's answer goes up as declined.
3. **Don't decide.** Ask with `"timeout": "PT3M"` and leave the review alone. Priya gets a reminder, but it never
   escalates to Maya: she would see data fetched with Priya's token. After about 3 minutes the held statements are
   withheld and the case closes. The gap reads "… not reviewed before the deadline, so withheld"; asked at the bot
   itself, the case ends `unanswered`.
4. **The holder leaves.** Start a review, then end Priya's assignment to the bot (`update node_assignments set
   ends_at = now() where id = '01900000-0000-7000-8000-0000000000d7'`) and decide. The API still answers 202 (the
   request was sent to her), but the workflow refuses the decision and withholds the held statements: only the
   current holder whose token fetched them may release them. Put her back
   with a new assignment row afterwards, then **grant again**: a grant made by a former holder does nothing.
5. **Out of scope.** Ask about another repository, e.g. `octocat/Hello-World`. The bot's calls there are recorded
   as `refused` in `tool_calls` and never sent; how the bot words its answer depends on the model.
6. **Slack** (if it's on, see [Slack](slack.md)): Priya's DM says her agent answered with data fetched with her
   access, and quotes nothing. It offers **Review**, **Approve all** and **Withhold all**, the last two behind a
   confirmation.
   - **Review** opens a modal with each group and its statements, the evidence and suggested summaries (as plain
     text), and where it goes up to.
   - Choose for a group, override single statements, and type your version for a Rewrite. Text without Rewrite, or
     Rewrite without text, is a field error.
   - With more than 10 held statements, the modal points to the web inbox.
7. **Audit.**

   ```sql
   select action, details from audit_events
   where action like 'tool%' or action like 'node_tools%' or action = 'hold.resolved' order by occurred_at;
   ```

   You'll see the registration, the reference bound (no value), the grant, and for each decision how many
   statements were approved, rewritten and withheld (never the statements).

8. **A tool that stops working.** When GitHub refuses a token, the bot just answers from its charter, and nobody is told why. The setup check
   says so. Build the jar once with `./gradlew :app:bootJar`. Then, in the terminal with your settings and the token:

   ```bash
   export ORGASK_JAR=app/build/libs/app.jar ORGASK_DB_URL=jdbc:postgresql://localhost:5432/orgask
   ./deploy/check.sh | grep -A1 Tools                                    # GitHub has every tool that 1 position may use
   ORGASK_TOOL_GITHUB_TOKEN=wrong ./deploy/check.sh | grep -A1 Tools     # Backend on-call bot can't use GitHub: it refuses Priya's token …
   ```

   Now switch on a tool that doesn't exist: repeat step 3 with `"list_isues"` in `allowedTools`. *Prediction:* the check names the tool, and
   the others still work. Add `"search_code"`: GitHub has it, but it takes no `owner` and `repo`, so OrgAsk can't keep it to your repository and
   the bot never gets it. The check says that as well. Repeat step 3 as it was.

## Clean up

```bash
curl -s "${H[@]}" -H "X-OrgAsk-User: $PRIYA" -X DELETE -w '%{http_code}\n' localhost:8080/api/v0/nodes/$BOT/tools/$SERVER
unset ORGASK_TOOL_GITHUB_TOKEN
```

Then revoke the token on GitHub when you're done.

## Optional: the agent against GitHub without the app

The opt-in live test runs the agent loop against GitHub and your model, scoped to one repository, and prints tools,
outcomes and counts, never content:

```bash
ORGASK_LIVE_LLM=true GITHUB_MCP_REPO=$OWNER/$REPO ./gradlew :tools-mcp:test --tests '*AgentWithGithubLiveIT' --rerun -i
```

Without `ORGASK_LIVE_LLM=true`, `MODEL_API_KEY` and `ORGASK_TOOL_GITHUB_TOKEN` it is reported as **skipped**, not passed.

## Not in this milestone

- Suggested summaries on hybrid drafts: a hybrid draft's tool statements are approved or edited as a whole
  ([ADR-0025 §4](../adr/0025-agent-tools-over-mcp.md)).
- Shared service tokens, OAuth, and the asker's own credentials need login.
- Search tools are left out on purpose: a search could reach beyond the allowed scopes.

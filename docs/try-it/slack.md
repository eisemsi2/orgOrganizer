# Try it: OrgAsk in Slack

A hands-on check of [ADR-0020](../adr/0020-slack-channel.md). By the end:
- Maya asks with `/orgask` in Slack.
- Carol gets the question as a DM, and answers it with a button.
- Maya gets the answer back in her DM thread.

No REST calls are needed.

Time: about 30 minutes, most of it creating the Slack app once.

## 0. What you need

- **Everything from the [LLM guide](llm-routing-and-agents.md)** running: Postgres, SpiceDB, Temporal, and its
  seeded org (Maya on CEO, Priya on VP Engineering, Carol on Frontend lead, the backend bot).
- **A Slack workspace where you can install apps.** A free workspace works. You'll create one app in it. Nothing
  is shared with us: the app is yours, and it talks only to your OrgAsk.
- **Two Slack accounts**, so you can be both Maya (who asks) and Carol (who answers). The easy way, if your email
  provider supports plus addresses (Gmail does): invite `you+carol@…` to the workspace and join from a private
  browser window. Invitations arrive in your normal inbox.

## 1. Create the Slack app from the manifest

1. Go to https://api.slack.com/apps, click **Create New App**, choose **From a manifest**, and pick your workspace.
2. Paste the contents of `slack/manifest.yaml` from this repo, then click **Create**.
   - **Socket Mode is on**, so you don't need a URL.
   - **Scopes:** `chat:write`, `commands`, `im:write`, `users:read`, `users:read.email`.
3. **Create the app-level token.** On **Basic Information**, go to **App-Level Tokens**, click **Generate Token
   and Scopes**, and add the scope `connections:write`. Copy the token (`xapp-…`). This is the **app token**.
4. **Get the bot token.** On **Install App**, click **Install to Workspace**, allow it, and copy the **Bot User
   OAuth Token** (`xoxb-…`). This is the **bot token**.
5. Put both tokens in your shell, the same way you did `MODEL_API_KEY`: in `~/.zshrc`, never in the repo or the
   database.

   ```bash
   export SLACK_BOT_TOKEN=xoxb-...
   export SLACK_APP_TOKEN=xapp-...
   ```

6. Find your workspace id, the Slack "team id", which starts with `T`:

   ```bash
   curl -s -H "Authorization: Bearer $SLACK_BOT_TOKEN" https://slack.com/api/auth.test | jq -r .team_id
   ```

## 2. Make the OrgAsk emails match your Slack emails

OrgAsk links a Slack member to the OrgAsk user who has **the same email**. The link is made only for full members,
never for guests. The seed uses made-up `@acme.test` addresses, so switch Maya and Carol to your two Slack accounts:

```sql
-- psql -d orgask   (your superuser)
update users set email = 'you@example.com'       where id = '01900000-0000-7000-8000-0000000000a1';  -- Maya
update users set email = 'you+carol@example.com' where id = '01900000-0000-7000-8000-0000000000a4';  -- Carol
```

## 3. Start OrgAsk with Slack on

Start it the same way as before, with four more settings:

```bash
export ORGASK_SLACK_ENABLED=true
export ORGASK_SLACK_WORKSPACE_ID=T...                                  # from step 1.6
export ORGASK_SLACK_TENANT_ID=01900000-0000-7000-8000-000000000001     # Acme
./gradlew :app:bootRun
```

- **What to expect:** the log shows Bolt connecting in Socket Mode.
- **If a token is missing:** startup stops with a message naming the setting and the variable, for example
  `orgask.slack.app-token-ref: secret reference 'env:SLACK_APP_TOKEN' names an environment variable that is not set`.
  The message never contains a token.

## 4. Ask, answer, get the answer

**As Maya,** type this in any channel, for example `#general`:

```
/orgask Is the checkout ready for Friday's launch, and who is on call?
```

- A modal opens: *"Asking at **CEO**"*, your question, and **Answer within** (leave it on the default, or pick
  a time). Press **Ask**. Nothing is posted in `#general`, so no one else in the channel sees the question.
- A DM from OrgAsk says *"You asked at **CEO**: …"*. Its thread is where the answer will arrive.

**As Carol** (the other window), check your DM from OrgAsk:

- It shows the question written for her node, *"Is the checkout UI ready…"*, a due time in your own time zone, and
  **Answer** / **Decline** buttons.
- Click **Answer**, write something, and press **Send**. The DM changes to **Answered** and the buttons disappear.

**As Maya,** check the thread under your question. It now has *"Here is the answer:"*, combining Carol's answer and
the backend bot's answer. With a routing model set, that's a short list of merged lines, each ending with the nodes
it came from, such as *(Frontend lead; Backend on-call bot)* ([ADR-0021](../adr/0021-llm-aggregation.md)).
Without one, it's the plain "Answers from 2 of 2 nodes" list.

## 5. Look underneath

```sql
-- psql -d orgask
select u.display_name, ci.workspace_id, ci.external_user_id from chat_identities ci join users u on u.id = ci.user_id;
select channel, channel_ref from hitl_requests order by created_at desc limit 3;     -- 'slack' and the DM's {channel, ts}
select status, channel_ref from cases order by created_at desc limit 1;             -- includes answer_ts once delivered
```

The links in `chat_identities` were made on first contact. Nobody set them up by hand.

## 6. Experiments

Predict the outcome of each one before you run it.

1. **Try to mention everyone:** `/orgask <!channel> are we on track? see <https://example.com|this>`.
   *Prediction:* the link shows as raw text, so nothing hides where it points. Slack's own message box turns the
   typed `<!channel>` into `@channel` before OrgAsk gets it; it appears as plain text, with no highlight, and
   nobody is notified.
2. **Decline:** ask again, and as Carol press **Decline** with a reason. Maya's answer lists Carol as declined, with
   the reason.
3. **No longer open:** ask again, then answer as Carol through the REST inbox (the LLM guide's `curl`). Then press
   **Answer** on her Slack DM. *Prediction:* "This question is no longer open." Nothing more is recorded.
4. **Several nodes, so a picker:** give Maya a second node.

   ```sql
   begin;
   select set_config('app.tenant_id', '01900000-0000-7000-8000-000000000001', true);
   insert into nodes (id, tenant_id, graph_id, parent_id, title) values ('01900000-0000-7000-8000-0000000000c6',
     '01900000-0000-7000-8000-000000000001', '01900000-0000-7000-8000-0000000000b1', '01900000-0000-7000-8000-0000000000c1', 'Board liaison');
   insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at) values ('01900000-0000-7000-8000-0000000000d6',
     '01900000-0000-7000-8000-000000000001', '01900000-0000-7000-8000-0000000000c6', '01900000-0000-7000-8000-0000000000a1', 'holder', now() - interval '1 day');
   commit;
   ```

   The `/orgask` modal now has a node picker instead of naming one node.
5. **The link, not the email, decides:** change Maya's email in OrgAsk to something else, then run `/orgask`.
   *Prediction:* it still works. She was linked on first contact, and the email only matters for the first link.
   Now deactivate her: `update users set status = 'deactivated', deactivated_at = now() where id = '…a1'`.
   *Prediction:* "You are not set up in OrgAsk". Revert both changes afterwards.
6. **Someone who isn't in Slack:** set Carol's email to an address that isn't in your workspace, then ask as Maya.
   *Prediction:* Carol gets no DM. The app log says "New question for user …", and her question is still in the REST
   inbox. Answer it there, and Maya still gets the result in Slack.

## What's deliberately not here yet

- Replies in the answer thread aren't follow-up questions yet (FR-B10).
- There is no "show sources" button: provenance drill-down from chat comes later (FR-B5).
- One workspace per installation. Several workspaces is open question Q15.
- Teams comes later.

# Try it: your org in one file

Hands-on check of [ADR-0027](../adr/0027-org-from-one-file.md). By the end you've set up an org, changed it, and seen what
OrgAsk refuses. No SQL, no REST, no model calls, no cost. About 10 minutes.

**Use an empty database.** The file is complete: whoever isn't in it is removed. Applied to a database with your own org,
the example would show your company as renamed and everybody in it as leaving. (It would ask first.)

## 0. An empty database

With Docker, start with the [README](../../README.md#running-it-with-docker), then use `./deploy/org.sh org.yaml` wherever
this guide says `org`. Without Docker:

```bash
createdb -O orgask_app orgask_file
psql -d orgask_file -c "create extension if not exists vector; create extension if not exists btree_gist;"
export ORGASK_DB_URL=jdbc:postgresql://localhost:5432/orgask_file ORGASK_DB_USER=orgask_app ORGASK_DB_PASSWORD=orgask_app
./gradlew :app:bootRun      # with SpiceDB and Temporal, as in the README; stop it once it has started: the tables exist now
./gradlew :app:bootJar
org() {   # what deploy/org.sh does, without Docker
  shown=$(java -jar app/build/libs/app.jar org preview < "$1") || { echo "$shown"; return 1; }
  echo "$shown"; code=$(echo "$shown" | sed -n 's/^Code: //p'); [ -n "$code" ] || return 0
  printf 'Apply this? [y/N] '; read -r answer
  [ "$answer" = y ] && java -jar app/build/libs/app.jar org apply "$code" < "$1"
}
```

## 1. The first org

```bash
cp deploy/org.example.yaml org.yaml
org org.yaml
```

*Prediction:* 11 changes: the company, four people, the model and five positions, each with its charter. Answer `y`.
Run it again: "Nothing to change".

## 2. A change

In `org.yaml`, rename a position, give one to someone else, and let Sam leave:

- under `Frontend lead`: `title: Web lead`, and below it `formerly: Frontend lead`
- under `VP Sales`: `held by: priya`
- delete the line with `sam:`

*Prediction:* three changes. The last one says that Sam leaves and can no longer ask or answer. Answer `y`, then run it
again: `formerly` can stay in the file.

## 3. What it refuses

Make these mistakes at once, and predict which lines are listed:

- `held by: pria`
- `anwsers:` instead of `answers:`
- `key:` followed by any text that isn't `env:…`

*Prediction:* four lines, because the position with the typo now has no charter either. The text you wrote after `key:` isn't
repeated. Nothing was changed.

## 4. Somebody else was faster

Undo the mistakes, change a charter, and run `org org.yaml`, but don't answer yet. In a second terminal, apply another change.
Then answer `y` in the first one.

*Prediction:* nothing is applied, because it would now do something else than what you saw.

## 5. Look inside

```bash
psql -d orgask_file -c "select set_config('app.tenant_id', (select id::text from tenants), false)" \
     -c "select action, count(*) from audit_events group by 1 order by 1" \
     -c "select n.title, v.version, v.spec from charter_versions v join nodes n on n.id = v.node_id order by 1, 2"
```

*Prediction:* every change is there. The audit log has no names of people. The three parts of a charter are apart.

**Clean up:** `dropdb orgask_file`, and close the terminals, because they still point to it.

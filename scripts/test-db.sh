#!/usr/bin/env bash
# Applies db/migration to a fresh database and runs db/tests.
#
# Connection: standard libpq env vars (PGHOST, PGPORT, PGUSER, PGPASSWORD) for a
# SUPERUSER, used only to create the test role, database and extensions.
# Migrations and tests then run as a NON-superuser role, because superusers
# bypass row-level security and would make the RLS tests meaningless.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DB="${TEST_DB:-orgorganizer_test}"
APP_ROLE="${TEST_APP_ROLE:-orgorganizer_app}"
APP_PASSWORD="${TEST_APP_PASSWORD:-orgorganizer_app}"

admin() { psql -X -q -v ON_ERROR_STOP=1 -d postgres "$@"; }

admin -c "set client_min_messages = warning" -c "drop database if exists $DB" \
      -c "do \$\$ begin if not exists (select from pg_roles where rolname = '$APP_ROLE') then create role $APP_ROLE login password '$APP_PASSWORD' nosuperuser nobypassrls; end if; end \$\$" \
      -c "create database $DB owner $APP_ROLE"
psql -X -q -v ON_ERROR_STOP=1 -d "$DB" -c "create extension vector" -c "create extension btree_gist"

app() { PGUSER="$APP_ROLE" PGPASSWORD="$APP_PASSWORD" psql -X -q -v ON_ERROR_STOP=1 -d "$DB" "$@"; }

echo "Applying migrations"
for f in $(ls "$ROOT"/db/migration/V*__*.sql | sort -V); do
  if ! out="$(app --single-transaction -o /dev/null -f "$f" 2>&1)"; then
    echo "FAIL  migration $(basename "$f")"; echo "$out"; exit 1
  fi
  echo "  $(basename "$f")"
done

echo "Running tests"
app -f "$ROOT/db/tests/00_helpers.sql"
status=0
for f in "$ROOT"/db/tests/[1-9]*.sql; do
  if out="$(app -o /dev/null -f "$f" 2>&1)"; then
    echo "PASS  $(basename "$f")"
  else
    echo "FAIL  $(basename "$f")"; echo "$out"; status=1
  fi
done

# Mapping tests: build the org of an authz scenario in Postgres and check that
# authz_relationships produces exactly the scenario's (unexpired) relationships.
for f in "$ROOT"/db/tests/mapping/*.sql; do
  name="$(basename "$f" .sql)"
  yaml="$ROOT/authz/validations/$name.yaml"
  expected="$(python3 "$ROOT/scripts/relationships-from-validation.py" "$yaml" | sort)"
  actual="$(app -A -t -f "$f" 2>&1 | sed '/^$/d' | sort)" || { echo "FAIL  mapping/$name"; echo "$actual"; status=1; continue; }
  if [ "$expected" == "$actual" ]; then
    echo "PASS  mapping/$name ($(echo "$actual" | wc -l | tr -d ' ') relationships match authz/validations/$name.yaml)"
  else
    echo "FAIL  mapping/$name"; diff <(echo "$expected") <(echo "$actual") | sed 's/^</  expected:/; s/^>/  actual:  /'; status=1
  fi
done
exit "$status"

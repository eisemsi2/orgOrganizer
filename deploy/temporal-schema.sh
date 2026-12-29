#!/bin/sh
# Creates or updates Temporal's tables. Runs before every start and does nothing when they are current.
set -eu
for part in temporal:temporal temporal_visibility:visibility; do
  temporal-sql-tool --db "${part%%:*}" setup-schema -v 0.0
  temporal-sql-tool --db "${part%%:*}" update-schema --schema-name "postgresql/v12/${part##*:}"
done

#!/bin/sh
# Writes the passwords that Docker Compose needs into .env, with random values. What is already there stays as it is.
set -eu
umask 077
file="${1:-$(dirname "$0")/../.env}"
touch "$file"
chmod 600 "$file"   # it may be yours already, and readable for everyone
# A last line without a newline would swallow the first name added here.
[ -z "$(tail -c 1 "$file")" ] || echo >> "$file"
for name in ORGASK_DB_PASSWORD ORGASK_SPICEDB_KEY SPICEDB_DB_PASSWORD TEMPORAL_DB_PASSWORD; do
  if grep -Eq "^[[:space:]]*(export[[:space:]]+)?$name=" "$file"; then
    echo "$name: already there"
  else
    echo "$name=$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')" >> "$file"
    echo "$name: created"
  fi
done

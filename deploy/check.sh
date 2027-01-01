#!/bin/sh
# Says what this installation is missing, and how to fix it (ADR-0038). It changes nothing, and asks each model one tiny question.
# It looks from inside the OrgAsk that's running, because that one may not know yet what you changed in .env.
#   ./deploy/check.sh
# It ends with an error if something is wrong or couldn't be checked.
# Without Docker: ORGASK_JAR=app/build/libs/app.jar, and ORGASK_DB_URL and the other settings as for OrgAsk itself.
set -eu
if [ -n "${ORGASK_JAR:-}" ] && [ -n "${ORGASK_DB_URL:-}" ]; then exec java -jar "$ORGASK_JAR" check; fi
state="$(docker compose ps --all --format '{{.Health}}' orgask)"
if [ "$state" = healthy ]; then exec docker compose exec -T orgask java -jar app.jar check; fi
exec docker compose run --rm --no-deps -T orgask check stopped

#!/bin/sh
# Creates OrgAsk's namespace on the first start. The port opens before the server can answer, so it tries for a minute.
set -eu
tries=0
until temporal operator namespace describe -n "$TEMPORAL_NAMESPACE" >/dev/null 2>&1 \
   || temporal operator namespace create -n "$TEMPORAL_NAMESPACE" --retention 7d; do
  tries=$((tries + 1))
  [ "$tries" -lt 30 ] || { echo "Temporal didn't accept the namespace $TEMPORAL_NAMESPACE" >&2; exit 1; }
  sleep 2
done

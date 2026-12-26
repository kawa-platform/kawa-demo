#!/usr/bin/env bash
# Stops a random data flows simulator replica for a while, again and again, so its applications leave the
# graph and rejoin. With one replica the whole scenario pauses. Run it through make flows-chaos.
set -euo pipefail

INTERVAL="${INTERVAL:-120}"
DOWNTIME="${DOWNTIME:-60}"
stopped=""
trap '[ -z "$stopped" ] || docker start "$stopped" >/dev/null' EXIT
trap 'exit 130' INT TERM

while true; do
    sleep "$INTERVAL"
    replicas=($($COMPOSE ps -q flows-simulator))
    [ "${#replicas[@]}" -gt 0 ] || { echo "no simulator running: make flows-up" >&2; exit 1; }
    stopped=${replicas[RANDOM % ${#replicas[@]}]}
    echo "stopping $(docker inspect -f '{{.Name}}' "$stopped") for ${DOWNTIME}s"
    docker stop "$stopped" >/dev/null
    sleep "$DOWNTIME"
    docker start "$stopped" >/dev/null
    stopped=""
done

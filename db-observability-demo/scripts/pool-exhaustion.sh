#!/usr/bin/env bash
# Fires 8 concurrent requests, each holding a DB connection for 3s, at a pool of 5
# with a 2s connection-timeout. Expect: 5 x HTTP 200, 3 x HTTP 500, and the Hikari
# gauges to show active=5 / pending=3 while it runs, timeout_total=3 afterwards.
set -euo pipefail
BASE="${BASE:-localhost:8089}"
CALLERS="${CALLERS:-8}"
HOLD_MS="${HOLD_MS:-3000}"

hikari() { curl -s "$BASE/actuator/prometheus" | grep -E "^hikaricp_connections_(active|pending|idle|timeout_total)\{" | sed -E 's/\{.*\}//' | paste -sd' ' -; }

for i in $(seq 1 "$CALLERS"); do
  curl -s -o /dev/null -w "caller $i -> HTTP %{http_code} in %{time_total}s\n" \
    "$BASE/api/postgres/pool/hold?ms=$HOLD_MS" &
done
sleep 1.2
echo "while running: $(hikari)"
wait
echo "afterwards:    $(hikari)"

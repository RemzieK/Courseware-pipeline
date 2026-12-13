#!/usr/bin/env bash
# UC-78: Пуска k6 сценария "material-download-cdn" (повторно теглене на същия материал) с един
# скрипт, по същия модел като scripts/run-k6-scenario.sh (UC-45). Резултатите - в
# docs/LOAD_TEST_REPORT.md.
#
# Опции чрез env:
#   BASE_URL   - адрес на вече работещ стек (ако е зададен, скриптът НЕ вдига docker compose)
#   KEEP_STACK=1 - не спира стека след теста
#   PEAK_VUS, RAMP_UP, HOLD, RAMP_DOWN - по-тежък профил при нужда
set -euo pipefail
cd "$(dirname "$0")/.."

COMPOSE="docker compose -f docker-compose.yml -f docker-compose.k6.yml"
STARTED_STACK=0

if [ -z "${BASE_URL:-}" ]; then
  BASE_URL="http://localhost:8080"
  if [ ! -f .env ]; then
    echo "No .env found - copying .env.example (change the defaults for anything but local testing)."
    cp .env.example .env
  fi
  echo "== Starting stack (docker-compose.yml + demo profile) =="
  $COMPOSE up -d --build
  STARTED_STACK=1
fi

echo "== Waiting for $BASE_URL/actuator/health =="
for i in $(seq 1 60); do
  if curl -fsS "$BASE_URL/actuator/health" 2>/dev/null | grep -q '"status":"UP"'; then
    echo "Backend is healthy."
    break
  fi
  sleep 2
  if [ "$i" -eq 60 ]; then
    echo "Backend never became healthy after 120s." >&2
    [ "$STARTED_STACK" = "1" ] && $COMPOSE logs --tail=50 backend1
    exit 1
  fi
done

K6_BASE_URL=$(echo "$BASE_URL" | sed -E 's#://(localhost|127\.0\.0\.1)([:/]|$)#://host.docker.internal\2#')

echo "== Running k6 material-download-cdn scenario against $BASE_URL (as $K6_BASE_URL from inside the k6 container) =="
set +e
MSYS_NO_PATHCONV=1 docker run --rm \
  --add-host=host.docker.internal:host-gateway \
  -e BASE_URL="$K6_BASE_URL" \
  -e PEAK_VUS="${PEAK_VUS:-}" \
  -e RAMP_UP="${RAMP_UP:-}" \
  -e HOLD="${HOLD:-}" \
  -e RAMP_DOWN="${RAMP_DOWN:-}" \
  -v "$(pwd)/k6:/scripts" \
  grafana/k6:latest run /scripts/scenarios/material-download-cdn.js
K6_EXIT=$?
set -e

if [ "$STARTED_STACK" = "1" ] && [ "${KEEP_STACK:-0}" != "1" ]; then
  echo "== Stopping stack (set KEEP_STACK=1 to leave it running) =="
  $COMPOSE down
fi

exit $K6_EXIT

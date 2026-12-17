#!/usr/bin/env bash
# Post-deploy check of the live Noad Worker (needs NOAD_SERVER_URL and DDOE_GPS_KEY). Uses a throwaway device that is deleted again.
set -euo pipefail
BASE="${NOAD_SERVER_URL:?}"; : "${DDOE_GPS_KEY:?}"
fail() { echo "SMOKE FAIL: $*"; exit 1; }
code() { curl -sS -m 30 -o /dev/null -w '%{http_code}' "$@"; }
post() { curl -sS -m 30 -X POST -H 'content-type: application/json' -H "x-gps-key: $DDOE_GPS_KEY" -d "$2" "$BASE/api/gps/$1"; }

# a brand-new workers.dev hostname can take a few minutes before DNS/TLS answer: retry for up to ~5 min
ok=""; for i in $(seq 1 30); do if [ "$(code "$BASE/" 2>/dev/null || true)" = 200 ]; then ok=1; break; fi; sleep 10; done
[ -n "$ok" ] || fail "health"
[ "$(code "$BASE/gps")" = 200 ] || fail "web page"
[ "$(code -X POST -H 'content-type: application/json' -d '{}' "$BASE/api/gps/ping")" = 401 ] || fail "ping without key must be 401"
post ping '{}' | jq -e .ok >/dev/null || fail "ping with key"
ID="smoke$(date +%s)$RANDOM"
post device/ping "{\"id\":\"$ID\",\"name\":\"smoke\",\"lat\":13.7,\"lng\":100.5,\"batt\":50}" | jq -e '.ok and (.ring == false)' >/dev/null || fail "device/ping"
post devices '{}' | jq -e --arg id "$ID" '.devices | map(.id) | index($id) != null' >/dev/null || fail "devices list"
post device/ring "{\"id\":\"$ID\"}" | jq -e .ok >/dev/null || fail "device/ring"
post device/ping "{\"id\":\"$ID\"}" | jq -e '.ring == true' >/dev/null || fail "ring must reach the next ping"
post device/ping "{\"id\":\"$ID\"}" | jq -e '.ring == false' >/dev/null || fail "ring must be consumed"
post device/delete "{\"id\":\"$ID\"}" | jq -e .ok >/dev/null || fail "device/delete"
FID="smokefence$RANDOM$RANDOM"
post fence "{\"id\":\"$FID\",\"name\":\"smoke\",\"lat\":13.7,\"lng\":100.5,\"radius\":100}" | jq -e .ok >/dev/null || fail "fence"
post fences '{}' | jq -e --arg id "$FID" '.fences | map(.id) | index($id) != null' >/dev/null || fail "fences list"
post fence/delete "{\"id\":\"$FID\"}" | jq -e .ok >/dev/null || fail "fence/delete"
echo "smoke ok"

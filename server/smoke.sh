#!/usr/bin/env bash
# Post-deploy check of the account + search-history API on the live Worker (uses a throwaway account
# that is deleted again). Fails the build if the server is not behaving, before any APK is published.
set -euo pipefail
BASE="${DDOE_BASE:-https://ddoe.nutvicecity.workers.dev}"
: "${DDOE_ADMIN_KEY:?}"
U="smoke$(date +%s)$RANDOM"
derive() { python3 -c 'import sys,hashlib,base64;print(base64.urlsafe_b64encode(hashlib.pbkdf2_hmac("sha256",sys.argv[1].encode(),("ddoe-account-v1:"+sys.argv[2]).encode(),100000,32)).rstrip(b"=").decode())' "$1" "$2"; }
K1="$(derive 'smoke-pass-1' "$U")"; K2="$(derive 'wrong-pass-1' "$U")"
H=(-H "content-type: application/json" -H "x-app: admin" -H "x-admin-key: $DDOE_ADMIN_KEY")
post() { curl -sS -m 30 -X POST "${H[@]}" "${@:3}" -d "$2" "$BASE$1"; }
code() { curl -sS -m 30 -o /dev/null -w '%{http_code}' -X POST "${H[@]}" "${@:3}" -d "$2" "$BASE$1"; }
fail() { echo "SMOKE FAIL: $*"; exit 1; }

for i in 1 2 3 4 5 6; do
  REG="$(post /api/account/register "{\"username\":\"$U\",\"key\":\"$K1\"}" || true)"
  echo "$REG" | jq -e .token >/dev/null 2>&1 && break
  [ "$i" = 6 ] && fail "register: $REG"
  sleep 10
done
TOK="$(echo "$REG" | jq -r .token)"; A=(-H "authorization: Bearer $TOK")
[ "$(code /api/account/login "{\"username\":\"$U\",\"key\":\"$K2\"}")" = 401 ] || fail "wrong password accepted"
LOGIN="$(post /api/account/login "{\"username\":\"$U\",\"key\":\"$K1\"}")"; echo "$LOGIN" | jq -e .token >/dev/null || fail "login: $LOGIN"
for q in "luk thung" "karaoke" "Karaoke" "karaoke"; do post /api/history/add "{\"q\":\"$q\"}" "${A[@]}" >/dev/null; done
LIST="$(post /api/history/list '{}' "${A[@]}")"
[ "$(echo "$LIST" | jq -r '.items[0].n')" = 3 ] && [ "$(echo "$LIST" | jq -r '.items[0].q | ascii_downcase')" = karaoke ] || fail "ranking: $LIST"
[ "$(code /api/history/list '{}')" = 401 ] || fail "history without session accepted"
post /api/account/logout '{}' "${A[@]}" >/dev/null
[ "$(code /api/account/me '{}' "${A[@]}")" = 401 ] || fail "session survived logout"
# cleanup through the admin endpoint
ID="$(curl -sS -m 30 -H "x-admin-key: $DDOE_ADMIN_KEY" "$BASE/api/admin/accounts" | jq -r --arg u "$U" '.accounts[] | select(.username==$u) | .id')"
[ -n "$ID" ] || fail "account not listed for admin"
curl -sS -m 30 -X POST -H "content-type: application/json" -H "x-admin-key: $DDOE_ADMIN_KEY" -d "{\"id\":\"$ID\"}" "$BASE/api/admin/accounts/delete" >/dev/null
# there is no tracker and no web finder any more
[ "$(code /api/admin/track/devices '{}')" = 404 ] || fail "tracker endpoints should not exist"
[ "$(curl -sS -m 30 -o /dev/null -w '%{http_code}' "$BASE/finder")" = 404 ] || fail "web finder should not exist"
# GPS tags app: key required, owner key works, web app is served
[ "$(code /api/gps/tags '{}')" = 401 ] || fail "gps api open without key"
[ "$(curl -sS -m 30 -o /dev/null -w '%{http_code}' -X POST -H "x-gps-key: $DDOE_GPS_KEY" -H 'content-type: application/json' -d '{}' "$BASE/api/gps/ping")" = 200 ] || fail "gps key rejected"
[ "$(curl -sS -m 30 -o /dev/null -w '%{http_code}' "$BASE/gps")" = 200 ] || fail "gps web app missing"
echo "smoke test OK (accounts + history, gps, no tracker)"

#!/usr/bin/env bash
# Run in CI (needs CLOUDFLARE_API_TOKEN, CLOUDFLARE_ACCOUNT_ID) from .github/workflows/noad-server.yml.
# Creates / reuses the Noad server's own resources in the Cloudflare account:
#   KV namespace "noad-files", D1 database "noad-db", Worker "noad"
# - first run: creates the secrets (GPS key, private download-link token, APK signing keystore) and keeps them in KV key "cfg"
#   (never overwritten afterwards)
# - NOAD_REUSE_SIGNING_KEY=1 (first run only): copy the keystore of the existing "ddoe" server so apps already installed can be
#   updated over; read-only on the "ddoe" side. Without it a new keystore is made (installed Noad apps must then be reinstalled).
# - applies the D1 schema, deploys the Worker, exports build settings to $GITHUB_ENV (masked)
set -euo pipefail
cd "$(dirname "$0")"
W="npx --yes wrangler@4"
pick_json() { node json_pick.js; }

kv_find() { $W kv namespace list | pick_json | node -e '
  const a = JSON.parse(require("fs").readFileSync(0, "utf8"));
  const n = a.find(x => x.title === process.argv[1] || x.title.endsWith("-" + process.argv[1]));
  process.stdout.write(n ? n.id : "");' "$1"; }
d1_id() { $W d1 list --json | pick_json | node -e '
  const a = JSON.parse(require("fs").readFileSync(0, "utf8"));
  const n = a.find(x => x.name === "noad-db");
  process.stdout.write(n ? (n.uuid || n.id) : "");'; }

KV_ID="$(kv_find noad-files)"
if [ -z "$KV_ID" ]; then $W kv namespace create noad-files; KV_ID="$(kv_find noad-files)"; fi
D1_ID="$(d1_id)"
if [ -z "$D1_ID" ]; then $W d1 create noad-db; D1_ID="$(d1_id)"; fi
[ -n "$KV_ID" ] && [ -n "$D1_ID" ] || { echo "could not create KV/D1"; exit 1; }
echo "KV=$KV_ID D1=$D1_ID"
sed -e "s/__KV_ID__/$KV_ID/" -e "s/__D1_ID__/$D1_ID/" wrangler.template.toml > wrangler.toml

WORK="$(mktemp -d)"
HAS_CFG="$($W kv key list --namespace-id "$KV_ID" --prefix cfg --remote | pick_json | node -e '
  const a = JSON.parse(require("fs").readFileSync(0, "utf8")); process.stdout.write(a.some(k => k.name === "cfg") ? "1" : "");')"
if [ -z "$HAS_CFG" ]; then
  echo "First run: generating secrets"
  GK="$(openssl rand -hex 24)"; DL="$(openssl rand -hex 16)"
  if [ "${NOAD_REUSE_SIGNING_KEY:-}" = 1 ]; then
    OLD_KV="$(kv_find ddoe-files)"
    [ -n "$OLD_KV" ] || { echo "NOAD_REUSE_SIGNING_KEY=1 but the ddoe KV namespace was not found"; exit 1; }
    $W kv key get cfg --namespace-id "$OLD_KV" --remote | pick_json > "$WORK/old.json"
    KS_PASS="$(node -e 'process.stdout.write(JSON.parse(require("fs").readFileSync(process.argv[1], "utf8")).ks_pass)' "$WORK/old.json")"
    KEYSTORE="$(node -e 'process.stdout.write(JSON.parse(require("fs").readFileSync(process.argv[1], "utf8")).keystore)' "$WORK/old.json")"
    rm -f "$WORK/old.json"
    echo "Signing key copied from the ddoe server"
  else
    KS_PASS="$(openssl rand -hex 16)"
    keytool -genkeypair -keystore "$WORK/app.p12" -storetype PKCS12 -alias ddoe -keyalg RSA -keysize 2048 \
      -validity 10000 -storepass "$KS_PASS" -keypass "$KS_PASS" -dname "CN=Noad" >/dev/null 2>&1
    KEYSTORE="$(base64 -w0 "$WORK/app.p12")"
  fi
  GK="$GK" DL="$DL" KS_PASS="$KS_PASS" KEYSTORE="$KEYSTORE" node -e '
    const e = process.env;
    process.stdout.write(JSON.stringify({ gps_key: e.GK, gps_dl: e.DL, ks_pass: e.KS_PASS, keystore: e.KEYSTORE, created: new Date().toISOString() }));' > "$WORK/cfg.json"
  $W kv key put cfg --path "$WORK/cfg.json" --namespace-id "$KV_ID" --remote
else
  $W kv key get cfg --namespace-id "$KV_ID" --remote | pick_json > "$WORK/cfg.json"
fi

field() { node -e 'process.stdout.write(JSON.parse(require("fs").readFileSync(process.argv[1], "utf8"))[process.argv[2]])' "$WORK/cfg.json" "$1"; }
GPS_KEY="$(field gps_key)"; KS_PASS="$(field ks_pass)"; DL="$(field gps_dl)"
field keystore | base64 -d > "${RUNNER_TEMP:-/tmp}/noad.p12"
rm -rf "$WORK"

$W d1 execute noad-db --remote --file schema.sql
$W deploy 2>&1 | tee deploy.log
URL="$(grep -oE 'https://noad[A-Za-z0-9.-]*\.workers\.dev' deploy.log | head -1 || true)"
[ -n "$URL" ] || { echo "could not find the Worker URL in the deploy output"; exit 1; }
echo "NOAD_SERVER_URL=$URL"
echo "NOAD_DOWNLOAD_LINK=$URL/g/$DL"

if [ -n "${GITHUB_ENV:-}" ]; then
  echo "::add-mask::$GPS_KEY"; echo "::add-mask::$KS_PASS"; echo "::add-mask::$DL"
  {
    echo "DDOE_GPS_KEY=$GPS_KEY"
    echo "DDOE_KS_PASS=$KS_PASS"
    echo "DDOE_KEYSTORE=${RUNNER_TEMP:-/tmp}/noad.p12"
    echo "NOAD_KV_ID=$KV_ID"
    echo "NOAD_SERVER_URL=$URL"
  } >> "$GITHUB_ENV"
fi

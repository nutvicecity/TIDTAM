#!/usr/bin/env bash
# Run in CI (needs CLOUDFLARE_API_TOKEN, CLOUDFLARE_ACCOUNT_ID).
# - creates the KV namespace + D1 database on first run
# - creates the secrets on first run (admin key, license signing key, APK keystore)
#   and keeps them in KV key "cfg" so every later build uses the same ones
# - writes wrangler.toml, applies the D1 schema, deploys the Worker
# - exports build settings to $GITHUB_ENV (masked) for the Android build
set -euo pipefail
cd "$(dirname "$0")"
W="npx --yes wrangler@4"

# Pull the first JSON value (object or array) out of wrangler output.
pick_json() { node json_pick.js; }

kv_id() { $W kv namespace list | pick_json | node -e '
  const a = JSON.parse(require("fs").readFileSync(0, "utf8"));
  const n = a.find(x => x.title === "ddoe-files" || x.title.endsWith("-ddoe-files"));
  process.stdout.write(n ? n.id : "");'; }
d1_id() { $W d1 list --json | pick_json | node -e '
  const a = JSON.parse(require("fs").readFileSync(0, "utf8"));
  const n = a.find(x => x.name === "ddoe-db");
  process.stdout.write(n ? (n.uuid || n.id) : "");'; }

KV_ID="$(kv_id)"
if [ -z "$KV_ID" ]; then $W kv namespace create ddoe-files; KV_ID="$(kv_id)"; fi
D1_ID="$(d1_id)"
if [ -z "$D1_ID" ]; then $W d1 create ddoe-db; D1_ID="$(d1_id)"; fi
[ -n "$KV_ID" ] && [ -n "$D1_ID" ] || { echo "could not create KV/D1"; exit 1; }
echo "KV=$KV_ID D1=$D1_ID"

sed -e "s/__KV_ID__/$KV_ID/" -e "s/__D1_ID__/$D1_ID/" wrangler.template.toml > wrangler.toml

# Secrets: generate only when no "cfg" key exists at all (never overwrite).
WORK="$(mktemp -d)"
HAS_CFG="$($W kv key list --namespace-id "$KV_ID" --prefix cfg --remote | pick_json | node -e '
  const a = JSON.parse(require("fs").readFileSync(0, "utf8")); process.stdout.write(a.some(k => k.name === "cfg") ? "1" : "");')"
if [ -z "$HAS_CFG" ]; then
  echo "First run: generating secrets"
  ADMIN_KEY="$(openssl rand -hex 32)"
  KS_PASS="$(openssl rand -hex 16)"
  openssl ecparam -name prime256v1 -genkey -noout -out "$WORK/ec.pem"
  SIGN_PKCS8="$(openssl pkcs8 -topk8 -nocrypt -in "$WORK/ec.pem" -outform DER | base64 -w0)"
  SIGN_SPKI="$(openssl ec -in "$WORK/ec.pem" -pubout -outform DER 2>/dev/null | base64 -w0)"
  keytool -genkeypair -keystore "$WORK/app.p12" -storetype PKCS12 -alias ddoe -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass "$KS_PASS" -keypass "$KS_PASS" -dname "CN=DownloadDer" >/dev/null 2>&1
  KEYSTORE="$(base64 -w0 "$WORK/app.p12")"
  ADMIN_KEY="$ADMIN_KEY" KS_PASS="$KS_PASS" SIGN_PKCS8="$SIGN_PKCS8" SIGN_SPKI="$SIGN_SPKI" KEYSTORE="$KEYSTORE" node -e '
    const e = process.env;
    process.stdout.write(JSON.stringify({ admin_key: e.ADMIN_KEY, ks_pass: e.KS_PASS, sign_pkcs8: e.SIGN_PKCS8,
      sign_spki: e.SIGN_SPKI, keystore: e.KEYSTORE, created: new Date().toISOString() }));' > "$WORK/cfg.json"
  $W kv key put cfg --path "$WORK/cfg.json" --namespace-id "$KV_ID" --remote
else
  $W kv key get cfg --namespace-id "$KV_ID" --remote | pick_json > "$WORK/cfg.json"
fi

# Secrets added after the first run (never replaces existing ones).
if ! node -e 'process.exit(JSON.parse(require("fs").readFileSync(process.argv[1], "utf8")).barber_key ? 0 : 1)' "$WORK/cfg.json"; then
  echo "Adding barber update-channel key"
  BK="$(openssl rand -hex 24)" node -e '
    const fs = require("fs"); const f = process.argv[1]; const c = JSON.parse(fs.readFileSync(f, "utf8"));
    c.barber_key = process.env.BK; fs.writeFileSync(f, JSON.stringify(c));' "$WORK/cfg.json"
  $W kv key put cfg --path "$WORK/cfg.json" --namespace-id "$KV_ID" --remote
fi

if ! node -e 'process.exit(JSON.parse(require("fs").readFileSync(process.argv[1], "utf8")).gps_key ? 0 : 1)' "$WORK/cfg.json"; then
  echo "Adding GPS app key"
  GK="$(openssl rand -hex 24)" node -e '
    const fs = require("fs"); const f = process.argv[1]; const c = JSON.parse(fs.readFileSync(f, "utf8"));
    c.gps_key = process.env.GK; fs.writeFileSync(f, JSON.stringify(c));' "$WORK/cfg.json"
  $W kv key put cfg --path "$WORK/cfg.json" --namespace-id "$KV_ID" --remote
fi

if ! node -e 'process.exit(JSON.parse(require("fs").readFileSync(process.argv[1], "utf8")).barber_dl ? 0 : 1)' "$WORK/cfg.json"; then
  echo "Adding barber download link token"
  DL="$(openssl rand -hex 16)" node -e '
    const fs = require("fs"); const f = process.argv[1]; const c = JSON.parse(fs.readFileSync(f, "utf8"));
    c.barber_dl = process.env.DL; fs.writeFileSync(f, JSON.stringify(c));' "$WORK/cfg.json"
  $W kv key put cfg --path "$WORK/cfg.json" --namespace-id "$KV_ID" --remote
fi

field() { node -e 'process.stdout.write(JSON.parse(require("fs").readFileSync(process.argv[1], "utf8"))[process.argv[2]])' "$WORK/cfg.json" "$1"; }
ADMIN_KEY="$(field admin_key)"; KS_PASS="$(field ks_pass)"; SIGN_SPKI="$(field sign_spki)"; BARBER_KEY="$(field barber_key)"; GPS_KEY="$(field gps_key)"
field keystore | base64 -d > "$RUNNER_TEMP/app.p12"
BARBER_DL="$(field barber_dl)"
rm -rf "$WORK"

$W d1 execute ddoe-db --remote --file schema.sql
$W deploy
echo "BARBER_DOWNLOAD_LINK=https://ddoe.nutvicecity.workers.dev/b/$BARBER_DL"
echo "PERSONAL_DOWNLOAD_LINK=https://ddoe.nutvicecity.workers.dev/p/$BARBER_DL"
echo "GPS_DOWNLOAD_LINK=https://ddoe.nutvicecity.workers.dev/g/$BARBER_DL"
echo "FBDL_DOWNLOAD_LINK=https://ddoe.nutvicecity.workers.dev/q/$BARBER_DL"

if [ -n "${GITHUB_ENV:-}" ]; then
  echo "::add-mask::$ADMIN_KEY"; echo "::add-mask::$KS_PASS"; echo "::add-mask::$BARBER_KEY"; echo "::add-mask::$GPS_KEY"
  {
    echo "DDOE_ADMIN_KEY=$ADMIN_KEY"
    echo "DDOE_BARBER_KEY=$BARBER_KEY"
    echo "DDOE_GPS_KEY=$GPS_KEY"
    echo "DDOE_PUBKEY=$SIGN_SPKI"
    echo "DDOE_KS_PASS=$KS_PASS"
    echo "DDOE_KEYSTORE=$RUNNER_TEMP/app.p12"
    echo "DDOE_KV_ID=$KV_ID"
  } >> "$GITHUB_ENV"
fi

#!/usr/bin/env bash
# Usage: upload_apk.sh <flavor> <apk> <ver> <versionCode> <versionName>
# Uploads the APK to KV in <=20 MiB chunks under apk:<flavor>:<ver>:<i>, switches
# apk:<flavor>:meta to it (with notes/mandatory from release.json), then deletes
# older chunks of this flavor (keeps current + previous) and legacy keys.
set -euo pipefail
FLAVOR="$1"; APK="$2"; VER="$3"; CODE="$4"; NAME="$5"
cd "$(dirname "$0")"
W="npx --yes wrangler@4"
WORK="$(mktemp -d)"
split -b 20m -d -a 2 "$APK" "$WORK/part"
N=0
for f in "$WORK"/part*; do
  $W kv key put "apk:$FLAVOR:$VER:$N" --path "$f" --namespace-id "$DDOE_KV_ID" --remote
  N=$((N + 1))
done
SIZE=$(stat -c %s "$APK")
PREV="$($W kv key get "apk:$FLAVOR:meta" --namespace-id "$DDOE_KV_ID" --remote 2>/dev/null | node json_pick.js | node -e '
  try { process.stdout.write(JSON.parse(require("fs").readFileSync(0, "utf8")).ver || ""); } catch { }' || true)"
VER="$VER" SIZE="$SIZE" N="$N" CODE="$CODE" NAME="$NAME" node -e '
  const fs = require("fs"); const e = process.env;
  let rel = {}; try { rel = JSON.parse(fs.readFileSync(process.env.RELEASE_JSON || "../release.json", "utf8")); } catch { }
  process.stdout.write(JSON.stringify({ ver: e.VER, size: +e.SIZE, chunks: +e.N,
    versionCode: +e.CODE, versionName: e.NAME, notes: String(rel.notes || ""), mandatory: !!rel.mandatory }));' > "$WORK/meta.json"
$W kv key put "apk:$FLAVOR:meta" --path "$WORK/meta.json" --namespace-id "$DDOE_KV_ID" --remote
echo "apk:$FLAVOR:meta -> $(cat "$WORK/meta.json") (previous: ${PREV:-none})"

# Only the guest app keeps its previous build (for rollback): KV storage is limited to 1 GB.
KEEP=""
[ "$FLAVOR" = guest ] && KEEP="${PREV:-}"

# Delete this flavor's older versions, plus legacy single-channel keys (apk:meta, apk:<sha>:<i>).
$W kv key list --namespace-id "$DDOE_KV_ID" --prefix "apk:" --remote | node json_pick.js | node -e '
  const [flavor, cur, prev] = process.argv.slice(1);
  const flavors = ["guest", "admin", "barber", "win", "personal", "finder", "fbdl", "gps"];
  for (const { name } of JSON.parse(require("fs").readFileSync(0, "utf8"))) {
    const p = name.split(":");
    if (!flavors.includes(p[1])) { console.log(name); continue; }           // legacy
    if (p[1] === flavor && p[2] !== "meta" && p[2] !== cur && p[2] !== prev) console.log(name);
  }' "$FLAVOR" "$VER" "$KEEP" | while read -r key; do
    $W kv key delete "$key" --namespace-id "$DDOE_KV_ID" --remote || true
  done
rm -rf "$WORK"

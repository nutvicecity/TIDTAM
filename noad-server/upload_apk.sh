#!/usr/bin/env bash
# Usage: upload_apk.sh <apk> <ver> <versionCode> <versionName>     (needs NOAD_KV_ID)
# Uploads the APK to KV in <=20 MiB chunks under apk:gps:<ver>:<i>, switches apk:gps:meta to it
# (notes/mandatory from release.json) and deletes older chunks.
set -euo pipefail
APK="$1"; VER="$2"; CODE="$3"; NAME="$4"
cd "$(dirname "$0")"
W="npx --yes wrangler@4"
WORK="$(mktemp -d)"
split -b 20m -d -a 2 "$APK" "$WORK/part"
N=0
for f in "$WORK"/part*; do
  $W kv key put "apk:gps:$VER:$N" --path "$f" --namespace-id "$NOAD_KV_ID" --remote
  N=$((N + 1))
done
SIZE=$(stat -c %s "$APK")
VER="$VER" SIZE="$SIZE" N="$N" CODE="$CODE" NAME="$NAME" node -e '
  const fs = require("fs"); const e = process.env;
  let rel = {}; try { rel = JSON.parse(fs.readFileSync(process.env.RELEASE_JSON || "../release.json", "utf8")); } catch { }
  process.stdout.write(JSON.stringify({ ver: e.VER, size: +e.SIZE, chunks: +e.N,
    versionCode: +e.CODE, versionName: e.NAME, notes: String(rel.notes || ""), mandatory: !!rel.mandatory }));' > "$WORK/meta.json"
$W kv key put "apk:gps:meta" --path "$WORK/meta.json" --namespace-id "$NOAD_KV_ID" --remote
echo "apk:gps:meta -> $(cat "$WORK/meta.json")"

$W kv key list --namespace-id "$NOAD_KV_ID" --prefix "apk:gps:" --remote | node json_pick.js | node -e '
  const cur = process.argv[1];
  for (const { name } of JSON.parse(require("fs").readFileSync(0, "utf8"))) {
    const p = name.split(":");
    if (p[2] !== "meta" && p[2] !== cur) console.log(name);
  }' "$VER" | while read -r key; do
    $W kv key delete "$key" --namespace-id "$NOAD_KV_ID" --remote || true
  done
rm -rf "$WORK"

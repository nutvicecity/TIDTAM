#!/usr/bin/env bash
# Frees KV space (limit 1 GB): every build except the guest app keeps only its current version.
# Needs DDOE_KV_ID and the Cloudflare credentials in the environment.
set -euo pipefail
cd "$(dirname "$0")"
W="npx --yes wrangler@4"
LIST="$($W kv key list --namespace-id "$DDOE_KV_ID" --prefix "apk:" --remote | node json_pick.js)"
for F in admin barber win personal finder fbdl gps; do
  CUR="$($W kv key get "apk:$F:meta" --namespace-id "$DDOE_KV_ID" --remote 2>/dev/null | node json_pick.js | node -e '
    try { process.stdout.write(JSON.parse(require("fs").readFileSync(0, "utf8")).ver || ""); } catch { }' || true)"
  [ -n "$CUR" ] || continue
  echo "$LIST" | node -e '
    const [f, cur] = process.argv.slice(1);
    for (const { name } of JSON.parse(require("fs").readFileSync(0, "utf8"))) {
      const p = name.split(":");
      if (p[1] === f && p[2] !== "meta" && p[2] !== cur) console.log(name);
    }' "$F" "$CUR" | while read -r key; do
      echo "prune $key"
      $W kv key delete "$key" --namespace-id "$DDOE_KV_ID" --remote || true
    done
done

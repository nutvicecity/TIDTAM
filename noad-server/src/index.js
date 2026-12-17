// Noad server (Cloudflare Worker "noad"): the GPS / find-my-device API, its web page and the app's own update channel.
// Separate from the "ddoe" server: its own Worker, KV namespace ("noad-files") and D1 database ("noad-db").
//
// KV  "cfg"                      JSON: { gps_key, gps_dl, keystore, ks_pass, created } (created by bootstrap.sh)
// KV  "apk:gps:meta"             JSON: { ver, size, chunks, versionCode, versionName, notes, mandatory }
// KV  "apk:gps:<ver>:<i>"        APK chunks (KV values are limited to 25 MiB)
//
// Routes
//   GET  /gps, /gps/*                  web app (PWA)
//   POST /api/gps/*                    API, see gps.js (header x-gps-key from the phone, or a web token)
//   GET  /api/update/gps               latest version info
//   GET  /api/update/gps/apk           APK for the in-app update (header x-gps-key)
//   GET  /g/:token                     private download link of the APK (token = cfg.gps_dl)
//   GET  /                             plain text "Noad" (health check)

import { gpsApi } from "./gps.js";
import { gpsAsset } from "./gps_web.js";

let cfgCache = null;
async function cfg(env) {
  if (!cfgCache) cfgCache = JSON.parse(await env.KV.get("cfg"));
  return cfgCache;
}

const json = (obj, status = 200) =>
  new Response(JSON.stringify(obj), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" },
  });

const bytesToB64 = (bytes) => btoa(String.fromCharCode(...new Uint8Array(bytes)));
const b64u = (bytes) => bytesToB64(bytes).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
const sha256b64u = async (text) => b64u(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text)));
const now = () => Date.now();

function randomToken(n = 10) {
  const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
  const bytes = crypto.getRandomValues(new Uint8Array(n));
  return Array.from(bytes, (b) => alphabet[b % alphabet.length]).join("");
}

function sameSecret(a, b) {
  const x = new TextEncoder().encode(a || "");
  const y = new TextEncoder().encode(b || "");
  if (!y.length || x.length !== y.length) return false;
  return crypto.subtle.timingSafeEqual(x, y);
}

const apkMeta = async (env) => JSON.parse((await env.KV.get("apk:gps:meta")) || "null");

/** Streams the chunks back-to-back (piped streams don't count against CPU time). */
function streamApk(env, ctx, meta, filename) {
  const { readable, writable } = new FixedLengthStream(meta.size);
  ctx.waitUntil((async () => {
    for (let i = 0; i < meta.chunks; i++) {
      const part = await env.KV.get(`apk:gps:${meta.ver}:${i}`, { type: "stream" });
      if (!part) { await writable.abort("missing chunk"); return; }
      await part.pipeTo(writable, { preventClose: true });
    }
    await writable.close();
  })());
  return new Response(readable, {
    headers: {
      "content-type": "application/vnd.android.package-archive",
      "content-disposition": `attachment; filename="${filename}"`,
      "cache-control": "no-store",
    },
  });
}

export default {
  async fetch(req, env, ctx) {
    const url = new URL(req.url);
    const path = url.pathname;
    try {
      let m;
      if (path === "/gps" || path.startsWith("/gps/")) { const r = gpsAsset(path); if (r) return r; }
      if (path.startsWith("/api/gps/") && req.method === "POST") return gpsApi(req, env, path, { cfg, json, sameSecret, randomToken, sha256b64u, now });

      if (path === "/api/update/gps" && req.method === "GET") {
        const meta = await apkMeta(env);
        if (!meta) return json({ error: "none" }, 404);
        const { versionCode, versionName, notes, mandatory, size } = meta;
        return json({ versionCode, versionName, notes, mandatory, size });
      }
      if (path === "/api/update/gps/apk" && req.method === "GET") {
        if (!sameSecret(req.headers.get("x-gps-key"), (await cfg(env)).gps_key)) return json({ error: "unauthorized" }, 401);
        const meta = await apkMeta(env);
        if (!meta) return json({ error: "none" }, 404);
        return streamApk(env, ctx, meta, "Noad.apk");
      }
      if ((m = path.match(/^\/g\/([A-Za-z0-9]{16,64})\/?$/)) && req.method === "GET") {
        const c = await cfg(env);
        if (!c.gps_dl || !sameSecret(m[1], c.gps_dl)) return new Response("ลิงก์ใช้ไม่ได้", { status: 404 });
        const meta = await apkMeta(env);
        if (!meta) return new Response("ยังไม่มีไฟล์ติดตั้ง", { status: 503 });
        return streamApk(env, ctx, meta, "Noad.apk");
      }
      if (path === "/") return new Response("Noad", { headers: { "content-type": "text/plain; charset=utf-8" } });
      return new Response("not found", { status: 404 });
    } catch (e) {
      return json({ error: "server error" }, 500);
    }
  },
};

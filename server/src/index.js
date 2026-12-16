// ดาวน์โหลดเด้อ — invite / install / activation server (Cloudflare Worker).
//
// KV  "cfg"            JSON: { admin_key, sign_pkcs8, sign_spki, ... } (created by bootstrap.sh)
// KV  "apk:<flavor>:meta"        JSON: { ver, size, chunks, versionCode, versionName, notes, mandatory }
// KV  "apk:<flavor>:<ver>:<i>"   APK chunks (KV values are limited to 25 MiB)
//     flavor = guest | admin | barber  (uploaded by CI)
// D1  invites          one row per invite link
//
// Accounts / search history (POST, app credentials in headers: x-app + admin key / channel key / license):
//   /api/account/{register,login,reset}            no session needed
//   /api/account/{me,logout,password,delete}       Authorization: Bearer <session>
//   /api/history/{add,list,merge,remove,clear}     Authorization: Bearer <session>
//   GET /api/admin/accounts, POST /api/admin/accounts/{reset-code,delete}   (X-Admin-Key)
//
// Routes
//   GET  /i/:token            install page for the invite
//   GET  /w/:token            Windows installer (private link, same token)
//   GET  /i/:token/win        Windows installer through a live invite
//   GET  /b/:token            barber APK (private link, token = cfg.barber_dl)
//   GET  /i/:token/apk        guest APK (only through a live invite, max 10 completed downloads)
//   POST /api/activate        { t, device, model } -> signed license (binds the invite to one device)
//   POST /api/check           { t, device }        -> { valid }
//   POST /api/admin/invites   { hours, note }      -> { token, url }      (X-Admin-Key)
//   GET  /api/admin/invites                         -> { invites: [...] }  (X-Admin-Key)
//   POST /api/admin/revoke    { t }                                       (X-Admin-Key)
//   GET  /a/:token            add-on unlock page
//   POST /api/addon/redeem    { t, device, model } -> signed entitlement (binds link to one device)
//   POST /api/addon/sync      { device }           -> all active entitlements of this device
//   POST /api/admin/addons    { addons, hours, note } -> { token, url }   (X-Admin-Key)
//   GET  /api/admin/addons                            -> { addons: [...] } (X-Admin-Key)
//   POST /api/admin/addons/revoke { t }                                   (X-Admin-Key)
//   GET  /api/update/:flavor                        -> latest version info
//   GET  /api/update/:flavor/apk                    -> APK for in-app update
//        guest: X-License-Token + X-Device of an activated, non-revoked invite
//        admin: X-Admin-Key     barber: X-Channel-Key


import { gpsApi } from "./gps.js";
import { gpsAsset } from "./gps_web.js";

const MAX_DOWNLOADS = 10;
const GUEST_PACKAGE = "com.example.ytmp3.guest";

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

const b64ToBytes = (b64) => Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
const bytesToB64 = (bytes) => btoa(String.fromCharCode(...new Uint8Array(bytes)));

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

async function isAdmin(req, env) {
  return sameSecret(req.headers.get("x-admin-key"), (await cfg(env)).admin_key);
}

const FLAVORS = ["guest", "admin", "barber", "win", "personal", "finder", "fbdl", "gps"];
const apkMeta = async (env, flavor) => JSON.parse((await env.KV.get(`apk:${flavor}:meta`)) || "null");

let signKey = null;
async function sign(env, text) {
  if (!signKey) {
    signKey = await crypto.subtle.importKey(
      "pkcs8", b64ToBytes((await cfg(env)).sign_pkcs8),
      { name: "ECDSA", namedCurve: "P-256" }, false, ["sign"]
    );
  }
  // WebCrypto returns the raw r||s form (64 bytes); the app converts it to DER.
  const sig = await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, signKey, new TextEncoder().encode(text));
  return bytesToB64(sig);
}

const getInvite = (env, t) => env.DB.prepare("SELECT * FROM invites WHERE token = ?").bind(t).first();
const now = () => Date.now();

function inviteState(inv) {
  if (!inv) return "invalid";
  if (inv.revoked) return "revoked";
  if (inv.activated) return "used";
  if (inv.expires < now()) return "expired";
  return "open";
}

export default {
  async fetch(req, env, ctx) {
    const url = new URL(req.url);
    const path = url.pathname;
    try {
      let m;
      if ((m = path.match(/^\/b\/([A-Za-z0-9]{16,64})\/?$/)) && req.method === "GET") return barberDownload(env, ctx, m[1]);
      if ((m = path.match(/^\/w\/([A-Za-z0-9]{16,64})\/?$/)) && req.method === "GET") return barberDownload(env, ctx, m[1], "win");
      if ((m = path.match(/^\/p\/([A-Za-z0-9]{16,64})\/?$/)) && req.method === "GET") return barberDownload(env, ctx, m[1], "personal");
      if ((m = path.match(/^\/q\/([A-Za-z0-9]{16,64})\/?$/)) && req.method === "GET") return barberDownload(env, ctx, m[1], "fbdl");
      if ((m = path.match(/^\/g\/([A-Za-z0-9]{16,64})\/?$/)) && req.method === "GET") return barberDownload(env, ctx, m[1], "gps");
      if (path === "/gps" || path.startsWith("/gps/")) { const r = gpsAsset(path); if (r) return r; }
      if (path.startsWith("/api/gps/") && req.method === "POST") return gpsApi(req, env, path, { cfg, json, sameSecret, randomToken, sha256b64u, now });
      if ((m = path.match(/^\/i\/([A-Za-z0-9]{6,32})\/win$/)) && req.method === "GET") return apk(env, ctx, m[1], "win");
      if ((m = path.match(/^\/i\/([A-Za-z0-9]{6,32})\/apk$/)) && req.method === "GET") return apk(env, ctx, m[1]);
      if ((m = path.match(/^\/i\/([A-Za-z0-9]{6,32})\/?$/)) && req.method === "GET") return page(env, m[1], url.origin);
      if ((m = path.match(/^\/a\/([A-Za-z0-9]{6,32})\/?$/)) && req.method === "GET") return addonPage(env, m[1]);
      if (path === "/api/addon/redeem" && req.method === "POST") return addonRedeem(req, env);
      if (path === "/api/addon/sync" && req.method === "POST") return addonSync(req, env);
      if (path.startsWith("/api/account/") || path.startsWith("/api/history/")) return accountRoutes(req, env, path);
      if (path === "/api/activate" && req.method === "POST") return activate(req, env);
      if (path === "/api/check" && req.method === "POST") return check(req, env);
      if (path === "/api/ref/invite" && req.method === "POST") return refInvite(req, env, url.origin);
      if (path === "/api/ref/me" && req.method === "POST") return refMe(req, env, url.origin);
      if (path === "/api/ref/revoke" && req.method === "POST") return refRevoke(req, env);
      if (path === "/api/ref/withdraw" && req.method === "POST") return refWithdraw(req, env);
      if ((m = path.match(/^\/api\/update\/([a-z]+)$/)) && req.method === "GET") return updateInfo(env, m[1]);
      if ((m = path.match(/^\/api\/update\/([a-z]+)\/apk$/)) && req.method === "GET") return updateApk(req, env, ctx, m[1]);
      if (path.startsWith("/api/admin/")) {
        if (!(await isAdmin(req, env))) return json({ error: "unauthorized" }, 401);
        if (path === "/api/admin/invites" && req.method === "POST") return createInvite(req, env, url.origin);
        if (path === "/api/admin/invites" && req.method === "GET") return listInvites(env);
        if (path === "/api/admin/revoke" && req.method === "POST") return revoke(req, env);
        if (path === "/api/admin/reset-downloads" && req.method === "POST") return resetDownloads(req, env);
        if (path === "/api/admin/ref/pending" && req.method === "GET") return refPending(env);
        if (path === "/api/admin/ref/approve" && req.method === "POST") return refApprove(req, env);
        if (path === "/api/admin/ref/reject" && req.method === "POST") return refReject(req, env);
        if (path === "/api/admin/ref/withdrawals" && req.method === "GET") return wdList(env);
        if (path === "/api/admin/ref/withdrawals/decide" && req.method === "POST") return wdDecide(req, env);
        if (path === "/api/admin/accounts" && req.method === "GET") return adminAccounts(env);
        if (path === "/api/admin/accounts/reset-code" && req.method === "POST") return adminResetCode(req, env);
        if (path === "/api/admin/accounts/delete" && req.method === "POST") return adminDeleteAccount(req, env);
        if (path === "/api/admin/addons" && req.method === "POST") return createAddon(req, env, url.origin);
        if (path === "/api/admin/addons" && req.method === "GET") return listAddons(env);
        if (path === "/api/admin/addons/revoke" && req.method === "POST") return revokeAddon(req, env);
      }
      return new Response("Not found", { status: 404 });
    } catch (e) {
      return json({ error: "server error" }, 500);
    }
  },
};

// ---- admin ------------------------------------------------------------------

async function createInvite(req, env, origin) {
  const body = await req.json().catch(() => ({}));
  const hours = Math.min(Math.max(Number(body.hours) || 24, 1), 24 * 30);
  const note = String(body.note || "").slice(0, 60);
  const token = randomToken();
  await env.DB.prepare("INSERT INTO invites (token, note, created, expires) VALUES (?, ?, ?, ?)")
    .bind(token, note, now(), now() + hours * 3600 * 1000).run();
  return json({ token, url: `${origin}/i/${token}` });
}

async function listInvites(env) {
  const { results } = await env.DB.prepare(
    "SELECT token, note, created, expires, downloads, model, activated, revoked, (SELECT friend_name FROM ref_names n WHERE n.token = invites.token) AS friend_name FROM invites ORDER BY created DESC LIMIT 100"
  ).all();
  return json({ invites: results.map((r) => ({ ...r, state: inviteState(r) })) });
}

async function revoke(req, env) {
  const { t } = await req.json();
  await env.DB.prepare("UPDATE invites SET revoked = 1 WHERE token = ?").bind(String(t)).run();
  return json({ ok: true });
}

async function resetDownloads(req, env) {
  const { t } = await req.json();
  await env.DB.prepare("UPDATE invites SET downloads = 0 WHERE token = ?").bind(String(t)).run();
  return json({ ok: true });
}

// ---- app --------------------------------------------------------------------

async function activate(req, env) {
  const { t, device, model, name } = await req.json();
  if (!t || !device) return json({ error: "bad request" }, 400);
  const inv = await getInvite(env, String(t));
  const state = inviteState(inv);
  if (state === "invalid" || state === "revoked" || state === "expired") {
    return json({ error: "ลิงก์เชิญไม่ถูกต้องหรือหมดอายุ" }, 410);
  }
  if (state === "used" && inv.device !== device) {
    return json({ error: "ลิงก์เชิญนี้ถูกใช้กับเครื่องอื่นแล้ว" }, 409);
  }
  if (state === "open") {
    // Bind only if still unbound (guards against two devices racing).
    const r = await env.DB.prepare(
      "UPDATE invites SET device = ?, model = ?, activated = ? WHERE token = ? AND activated IS NULL"
    ).bind(String(device), String(model || "").slice(0, 60), now(), inv.token).run();
    if (!r.meta.changes) {
      const again = await getInvite(env, inv.token);
      if (again.device !== device) return json({ error: "ลิงก์เชิญนี้ถูกใช้กับเครื่องอื่นแล้ว" }, 409);
    }
  }
  // Referral link: remember who activated it (never the referrer's own device).
  await env.DB.prepare(
    "UPDATE referrals SET referee = ?, activated = ?, last_seen = ? WHERE token = ? AND referee IS NULL AND referrer <> ?"
  ).bind(String(device), now(), now(), inv.token, String(device)).run();
  // Optional name typed by the friend on the activation screen (kept for the referrer / admin).
  const typed = cleanName(name);
  if (typed) {
    await env.DB.prepare(
      "INSERT INTO ref_names (token, friend_name) VALUES (?, ?) ON CONFLICT(token) DO UPDATE SET friend_name = excluded.friend_name"
    ).bind(inv.token, typed).run();
  }
  const payload = `${inv.token}|${device}`;
  return json({ token: inv.token, payload, sig: await sign(env, payload) });
}

async function check(req, env) {
  const { t, device } = await req.json();
  const inv = await getInvite(env, String(t || ""));
  const valid = !!inv && !inv.revoked && inv.device === device;
  // Each app start counts as "used"; this is what qualifies a referred friend.
  if (valid) {
    await env.DB.prepare("UPDATE referrals SET last_seen = ? WHERE token = ? AND referee = ?")
      .bind(now(), inv.token, String(device)).run();
  }
  return json({ valid });
}

// ---- referral program -------------------------------------------------------
// 3 levels: direct inviter +30, their inviter +3, the one above +1. Credits are only
// granted by the main (admin) app approving a qualified referral.

const NAME_ANIMALS = ["แมวส้ม", "หมีน้อย", "กระต่าย", "นกฮูก", "แพนด้า", "โลมา", "ปลาทอง", "เสือโคร่ง", "ช้างน้อย", "เต่าทอง",
  "ลิงน้อย", "จิ้งจอก", "เพนกวิน", "ฮิปโป", "นากน้อย", "กวางน้อย", "ม้าลาย", "แรคคูน", "แมวน้ำ", "ลูกเจี๊ยบ"];
const NAME_TRAITS = ["ใจดี", "ร่าเริง", "ขี้เล่น", "สดใส", "ใจเย็น", "ขยัน", "ซุกซน", "มีสไตล์", "อารมณ์ดี", "ตัวจิ๋ว", "นักฟัง", "ขี้อาย"];

/** Random friendly name, e.g. "แมวส้มใจดี 27". */
function randomName() {
  const r = crypto.getRandomValues(new Uint32Array(3));
  return `${NAME_ANIMALS[r[0] % NAME_ANIMALS.length]}${NAME_TRAITS[r[1] % NAME_TRAITS.length]} ${10 + (r[2] % 90)}`;
}

/** Trims, drops control characters and limits to 30 chars. */
function cleanName(v) {
  return String(v ?? "").replace(/[\u0000-\u001f\u007f]/g, " ").replace(/\s+/g, " ").trim().slice(0, 30);
}

/** A random label not yet used by this referrer's other friends. */
async function uniqueLabel(env, referrer, also = []) {
  const { results } = await env.DB.prepare(
    "SELECT n.label FROM ref_names n JOIN referrals r ON r.token = n.token WHERE r.referrer = ?"
  ).bind(referrer).all();
  const taken = new Set([...results.map((x) => x.label), ...also]);
  for (let i = 0; i < 30; i++) {
    const n = randomName();
    if (!taken.has(n)) return n;
  }
  return randomName();
}

const REF_LEVELS = [30, 3, 1];
const REF_QUALIFY_MS = 2 * 24 * 3600 * 1000; // friend must still be using the app 2 days after activating
const REF_MAX_OPEN_LINKS = 5;

/** Returns the invite row when (t, device) is an activated, non-revoked guest license. */
async function licensed(env, t, device) {
  const inv = await getInvite(env, String(t || ""));
  return inv && !inv.revoked && inv.device && inv.device === String(device || "") ? inv : null;
}

async function balance(env, device) {
  const earned = await env.DB.prepare("SELECT COALESCE(SUM(delta),0) AS v FROM credit_ledger WHERE device = ?").bind(device).first();
  const wd = await env.DB.prepare("SELECT COALESCE(SUM(amount),0) AS v FROM withdrawals WHERE device = ? AND status <> 'rejected'").bind(device).first();
  return { earned: earned.v, withdrawn: wd.v, available: earned.v - wd.v };
}

async function refInvite(req, env, origin) {
  const { t, device, label: wanted } = await req.json();
  const me = await licensed(env, t, device);
  if (!me) return json({ error: "unauthorized" }, 401);
  const open = await env.DB.prepare(
    "SELECT COUNT(*) AS n FROM referrals r JOIN invites i ON i.token = r.token WHERE r.referrer = ? AND i.activated IS NULL AND i.revoked = 0 AND i.expires > ?"
  ).bind(me.device, now()).first();
  if (open.n >= REF_MAX_OPEN_LINKS) return json({ error: `มีลิงก์ที่ยังไม่ถูกใช้ครบ ${REF_MAX_OPEN_LINKS} ลิงก์แล้ว` }, 429);
  const token = randomToken();
  // Name the friend: what the referrer typed, otherwise a random name.
  const typed = cleanName(wanted);
  const label = typed || (await uniqueLabel(env, me.device));
  await env.DB.batch([
    env.DB.prepare("INSERT INTO invites (token, note, created, expires) VALUES (?, ?, ?, ?)")
      .bind(token, label, now(), now() + 7 * 24 * 3600 * 1000),
    env.DB.prepare("INSERT INTO referrals (token, referrer) VALUES (?, ?)").bind(token, me.device),
    env.DB.prepare("INSERT INTO ref_names (token, label, label_auto) VALUES (?, ?, ?)").bind(token, label, typed ? 0 : 1),
  ]);
  return json({ token, url: `${origin}/i/${token}`, label });
}

/** Referrer cancels a link that nobody has used yet. */
async function refRevoke(req, env) {
  const { t, device, link } = await req.json();
  const me = await licensed(env, t, device);
  if (!me) return json({ error: "unauthorized" }, 401);
  const r = await env.DB.prepare(
    "SELECT r.token, i.activated FROM referrals r JOIN invites i ON i.token = r.token WHERE r.token = ? AND r.referrer = ?"
  ).bind(String(link || ""), me.device).first();
  if (!r) return json({ error: "ไม่พบลิงก์" }, 404);
  if (r.activated) return json({ error: "ลิงก์นี้ถูกใช้แล้ว ยกเลิกไม่ได้" }, 409);
  await env.DB.prepare("UPDATE invites SET revoked = 1 WHERE token = ? AND activated IS NULL").bind(r.token).run();
  return json({ ok: true });
}

async function refMe(req, env, origin) {
  const { t, device } = await req.json();
  const me = await licensed(env, t, device);
  if (!me) return json({ error: "unauthorized" }, 401);
  const { results: friends } = await env.DB.prepare(
    "SELECT r.token, r.status, r.referee, r.activated, r.last_seen, i.model, i.expires, n.label, n.friend_name " +
    "FROM referrals r JOIN invites i ON i.token = r.token LEFT JOIN ref_names n ON n.token = r.token " +
    "WHERE r.referrer = ? AND NOT (i.revoked = 1 AND i.activated IS NULL) ORDER BY i.created DESC LIMIT 50"
  ).bind(me.device).all();
  // Links made before names existed get a random label now.
  const fresh = [];
  for (const f of friends) {
    if (!f.label) {
      f.label = await uniqueLabel(env, me.device, fresh);
      fresh.push(f.label);
      await env.DB.prepare("INSERT INTO ref_names (token, label, label_auto) VALUES (?, ?, 1) ON CONFLICT(token) DO UPDATE SET label = excluded.label, label_auto = 1 WHERE ref_names.label IS NULL")
        .bind(f.token, f.label).run();
    }
  }
  const { results: ledger } = await env.DB.prepare(
    "SELECT delta, level, created FROM credit_ledger WHERE device = ? ORDER BY id DESC LIMIT 30"
  ).bind(me.device).all();
  const { results: wds } = await env.DB.prepare(
    "SELECT amount, status, created FROM withdrawals WHERE device = ? ORDER BY id DESC LIMIT 10"
  ).bind(me.device).all();
  return json({
    ...(await balance(env, me.device)),
    levels: REF_LEVELS,
    friends: friends.map((f) => {
      const name = f.friend_name || f.label;
      return {
        // "model" is kept for older app versions (they show it as the friend's title).
        model: f.model || name, name, phone: f.model || "", label: f.label, friend_name: f.friend_name || "",
        expires: f.expires, expired: !f.referee && f.expires < now(),
        // Link to share again / cancel: only while nobody has used it.
        token: f.referee ? undefined : f.token, url: f.referee ? undefined : `${origin}/i/${f.token}`,
        state: !f.referee ? "waiting" : f.status === "approved" ? "approved" : f.status === "rejected" ? "rejected"
          : f.last_seen - f.activated >= REF_QUALIFY_MS ? "review" : "using",
      };
    }),
    ledger, withdrawals: wds,
  });
}

async function refWithdraw(req, env) {
  const { t, device, amount } = await req.json();
  const me = await licensed(env, t, device);
  if (!me) return json({ error: "unauthorized" }, 401);
  const n = Math.floor(Number(amount));
  if (!(n >= 1)) return json({ error: "จำนวนไม่ถูกต้อง" }, 400);
  // Check and insert in ONE statement: two requests sent at the same moment can't both pass
  // a separate balance check (that let a balance of 30 be withdrawn twice as 20).
  const r = await env.DB.prepare(
    "INSERT INTO withdrawals (device, amount, created) SELECT ?1, ?2, ?3 WHERE " +
    "(SELECT COALESCE(SUM(delta), 0) FROM credit_ledger WHERE device = ?1) - " +
    "(SELECT COALESCE(SUM(amount), 0) FROM withdrawals WHERE device = ?1 AND status <> 'rejected') >= ?2"
  ).bind(me.device, n, now()).run();
  if (!r.meta.changes) return json({ error: "เครดิตไม่พอ" }, 400);
  return json({ ok: true });
}

/** inviter chain of a device: [level1 device, level2 device, level3 device] (stops at the end / on loops). */
async function chainFor(env, firstInviter, referee) {
  const chain = [];
  const seen = new Set([referee]);
  let dev = firstInviter;
  while (dev && !seen.has(dev) && chain.length < REF_LEVELS.length) {
    chain.push(dev);
    seen.add(dev);
    const up = await env.DB.prepare("SELECT referrer FROM referrals WHERE referee = ? AND status <> 'rejected' ORDER BY activated LIMIT 1").bind(dev).first();
    dev = up && up.referrer;
  }
  return chain;
}

const modelOf = async (env, device) =>
  (await env.DB.prepare("SELECT model FROM invites WHERE device = ? LIMIT 1").bind(device).first())?.model || "?";

/** Best known name of a device: what it typed itself, else the label it was given, else the owner's note. */
async function nameOf(env, device) {
  const r = await env.DB.prepare(
    "SELECT i.note, n.friend_name, n.label FROM invites i LEFT JOIN ref_names n ON n.token = i.token WHERE i.device = ? ORDER BY i.activated DESC LIMIT 1"
  ).bind(device).first();
  return (r && (r.friend_name || r.label || r.note)) || "";
}

async function refPending(env) {
  const { results } = await env.DB.prepare(
    "SELECT token, referrer, referee, activated, last_seen FROM referrals WHERE status = 'new' AND referee IS NOT NULL AND last_seen - activated >= ? ORDER BY activated LIMIT 50"
  ).bind(REF_QUALIFY_MS).all();
  const items = [];
  for (const r of results) {
    const chain = await chainFor(env, r.referrer, r.referee);
    const nm = await env.DB.prepare("SELECT label, label_auto, friend_name FROM ref_names WHERE token = ?").bind(r.token).first();
    items.push({
      token: r.token, model: await modelOf(env, r.referee), activated: r.activated,
      // Names so the admin can compare: what the referrer called the friend vs what the friend typed.
      name: (nm && (nm.friend_name || nm.label)) || "", label: (nm && nm.label) || "", label_auto: !!(nm && nm.label_auto),
      friend_name: (nm && nm.friend_name) || "",
      payouts: await Promise.all(chain.map(async (d, i) => ({
        level: i + 1, credits: REF_LEVELS[i], model: await modelOf(env, d), name: await nameOf(env, d),
      }))),
    });
  }
  const { results: recent } = await env.DB.prepare(
    "SELECT token, status, decided FROM referrals WHERE status <> 'new' ORDER BY decided DESC LIMIT 5"
  ).all();
  return json({ pending: items, recent });
}

async function refApprove(req, env) {
  const { t } = await req.json();
  const r = await env.DB.prepare(
    "SELECT * FROM referrals WHERE token = ? AND status = 'new' AND referee IS NOT NULL AND last_seen - activated >= ?"
  ).bind(String(t), REF_QUALIFY_MS).first();
  if (!r) return json({ error: "อนุมัติไม่ได้ (ไม่พบหรือยังไม่ครบเงื่อนไข)" }, 409);
  const chain = await chainFor(env, r.referrer, r.referee);
  const ts = now();
  // One transaction; UNIQUE(token, level) makes a repeated approval a no-op.
  await env.DB.batch([
    env.DB.prepare("UPDATE referrals SET status = 'approved', decided = ? WHERE token = ? AND status = 'new'").bind(ts, r.token),
    ...chain.map((d, i) =>
      env.DB.prepare("INSERT OR IGNORE INTO credit_ledger (device, delta, token, level, created) VALUES (?, ?, ?, ?, ?)")
        .bind(d, REF_LEVELS[i], r.token, i + 1, ts)),
  ]);
  return json({ ok: true, paid: chain.map((_, i) => REF_LEVELS[i]) });
}

async function refReject(req, env) {
  const { t } = await req.json();
  await env.DB.prepare("UPDATE referrals SET status = 'rejected', decided = ? WHERE token = ? AND status = 'new'").bind(now(), String(t)).run();
  return json({ ok: true });
}

async function wdList(env) {
  const { results } = await env.DB.prepare(
    "SELECT id, device, amount, status, created FROM withdrawals WHERE status = 'pending' ORDER BY id LIMIT 50"
  ).all();
  return json({ withdrawals: await Promise.all(results.map(async (w) => ({
    id: w.id, amount: w.amount, created: w.created, model: await modelOf(env, w.device), name: await nameOf(env, w.device),
  }))) });
}

async function wdDecide(req, env) {
  const { id, approve } = await req.json();
  await env.DB.prepare("UPDATE withdrawals SET status = ?, decided = ? WHERE id = ? AND status = 'pending'")
    .bind(approve ? "approved" : "rejected", now(), Number(id)).run();
  return json({ ok: true });
}

// ---- install ----------------------------------------------------------------

async function apk(env, ctx, token, flavor = "guest") {
  const inv = await getInvite(env, token);
  if (inviteState(inv) !== "open") return new Response("ลิงก์ใช้ไม่ได้แล้ว", { status: 410 });
  if (inv.downloads >= MAX_DOWNLOADS) return new Response("ดาวน์โหลดครบจำนวนแล้ว", { status: 410 });
  const meta = await apkMeta(env, flavor);
  if (!meta) return new Response("ยังไม่มีไฟล์ติดตั้ง", { status: 503 });
  // Count a download only once it has been sent completely, so retries / cancelled or
  // dropped transfers (100 MB over mobile data) don't use up the allowance.
  return streamApk(env, ctx, flavor, meta, () =>
    env.DB.prepare("UPDATE invites SET downloads = downloads + 1 WHERE token = ?").bind(token).run(),
    flavor === "win" ? "DownloadDer-Setup.exe" : "DownloadDer.apk");
}

/** Private download link for the barber app: /b/<barber_dl from cfg>. Rotate by deleting barber_dl from cfg and redeploying. */
async function barberDownload(env, ctx, token, flavor = "barber") {
  const c = await cfg(env);
  if (!c.barber_dl || !sameSecret(token, c.barber_dl)) return new Response("ลิงก์ใช้ไม่ได้", { status: 404 });
  const meta = await apkMeta(env, flavor);
  if (!meta) return new Response("ยังไม่มีไฟล์ติดตั้ง", { status: 503 });
  return streamApk(env, ctx, flavor, meta, null, flavor === "win" ? "DownloadDer-Setup.exe" : flavor === "personal" ? "DownloadDer-Personal.apk" : flavor === "finder" ? "DownloadDer-Finder.apk" : flavor === "fbdl" ? "DownloadDer-FB.apk" : flavor === "gps" ? "PikatDoe.apk" : "DownloadDer-Barber.apk");
}

/** Streams the chunks back-to-back (piped streams don't count against CPU time). */
function streamApk(env, ctx, flavor, meta, onComplete, filename = "DownloadDer.apk") {
  const { readable, writable } = new FixedLengthStream(meta.size);
  ctx.waitUntil((async () => {
    for (let i = 0; i < meta.chunks; i++) {
      const part = await env.KV.get(`apk:${flavor}:${meta.ver}:${i}`, { type: "stream" });
      if (!part) { await writable.abort("missing chunk"); return; }
      await part.pipeTo(writable, { preventClose: true });
    }
    await writable.close();
    if (onComplete) await onComplete();
  })());
  return new Response(readable, {
    headers: {
      "content-type": filename.endsWith(".exe") ? "application/octet-stream" : "application/vnd.android.package-archive",
      "content-disposition": `attachment; filename="${filename}"`,
      "cache-control": "no-store",
    },
  });
}

// ---- add-ons --------------------------------------------------------------------

const ADDONS = { skip_intro: "ข้ามต้นคลิป GMM Karaoke 14 วินาที", key_control: "ปรับคีย์เพลง ♭ / ♯", mp3_convert: "แปลงวีดีโอในเครื่องเป็น MP3" };
const getAddonLink = (env, t) => env.DB.prepare("SELECT * FROM addons WHERE token = ?").bind(t).first();

async function createAddon(req, env, origin) {
  const body = await req.json().catch(() => ({}));
  const list = String(body.addons || "").split(",").map((x) => x.trim()).filter((x) => x in ADDONS);
  if (!list.length) return json({ error: "no add-on" }, 400);
  const hours = Math.min(Math.max(Number(body.hours) || 24 * 7, 1), 24 * 30);
  const token = randomToken();
  await env.DB.prepare("INSERT INTO addons (token, addons, note, created, expires) VALUES (?, ?, ?, ?, ?)")
    .bind(token, list.join(","), String(body.note || "").slice(0, 60), now(), now() + hours * 3600 * 1000).run();
  return json({ token, url: `${origin}/a/${token}` });
}

async function listAddons(env) {
  const { results } = await env.DB.prepare(
    "SELECT token, addons, note, created, expires, model, activated, revoked FROM addons ORDER BY created DESC LIMIT 100"
  ).all();
  return json({ addons: results.map((r) => ({ ...r, state: inviteState(r) })) });
}

async function revokeAddon(req, env) {
  const { t } = await req.json();
  await env.DB.prepare("UPDATE addons SET revoked = 1 WHERE token = ?").bind(String(t)).run();
  return json({ ok: true });
}

/** Entitlement = signature over "addon|<token>|<addons>|<device>" (checked offline by the app). */
async function entitlement(env, row) {
  const payload = `addon|${row.token}|${row.addons}|${row.device}`;
  return { token: row.token, addons: row.addons, payload, sig: await sign(env, payload) };
}

async function addonRedeem(req, env) {
  const { t, device, model } = await req.json();
  if (!t || !device) return json({ error: "bad request" }, 400);
  const row = await getAddonLink(env, String(t));
  const state = inviteState(row);
  if (state === "invalid" || state === "revoked" || state === "expired") {
    return json({ error: "ลิงก์ส่วนเสริมไม่ถูกต้องหรือหมดอายุ" }, 410);
  }
  if (state === "used" && row.device !== device) return json({ error: "ลิงก์นี้ถูกใช้กับเครื่องอื่นแล้ว" }, 409);
  if (state === "open") {
    const r = await env.DB.prepare(
      "UPDATE addons SET device = ?, model = ?, activated = ? WHERE token = ? AND activated IS NULL"
    ).bind(String(device), String(model || "").slice(0, 60), now(), row.token).run();
    if (!r.meta.changes && (await getAddonLink(env, row.token)).device !== device) {
      return json({ error: "ลิงก์นี้ถูกใช้กับเครื่องอื่นแล้ว" }, 409);
    }
  }
  const fresh = await getAddonLink(env, row.token);
  return json(await entitlement(env, fresh));
}

async function addonSync(req, env) {
  const { device } = await req.json();
  if (!device) return json({ error: "bad request" }, 400);
  const { results } = await env.DB.prepare("SELECT * FROM addons WHERE device = ? AND revoked = 0").bind(String(device)).all();
  return json({ entitlements: await Promise.all(results.map((r) => entitlement(env, r))) });
}

async function addonPage(env, token) {
  const row = await getAddonLink(env, token);
  const state = inviteState(row);
  let body;
  if (state === "open") {
    const names = row.addons.split(",").map((a) => `<li>${ADDONS[a] || a}</li>`).join("");
    body = `
      <div class="step"><span class="n">✦</span><div>
        <b>ส่วนเสริม</b><ul style="margin:6px 0;padding-left:18px;color:#E6E6EE">${names}</ul>
        <p>กดปุ่มด้านล่าง แอปจะเปิดขึ้นมาและปลดล็อกให้เครื่องนี้ถาวร (ลิงก์นี้ใช้ได้กับเครื่องเดียว)</p>
        <a class="btn red" href="intent://addon?t=${token}#Intent;scheme=ddoe;end">ปลดล็อกในแอป</a>
        <p class="dim">หรือเปิดแอป → หน้าดาวน์โหลด → “ส่วนเสริม” แล้วพิมพ์รหัส <code>${token}</code></p>
      </div></div>
      <p class="dim">ลิงก์หมดอายุ ${new Date(row.expires).toLocaleString("th-TH", { timeZone: "Asia/Bangkok" })}</p>`;
  } else {
    const msg = { used: "ลิงก์นี้ถูกใช้แล้ว", expired: "ลิงก์นี้หมดอายุแล้ว", revoked: "ลิงก์นี้ถูกยกเลิกแล้ว", invalid: "ลิงก์ไม่ถูกต้อง" }[state];
    body = `<p class="warn big">${msg}</p>`;
  }
  return new Response(html(body).replace("<title>ติดตั้ง ดาวน์โหลดเด้อ</title>", "<title>ส่วนเสริม ดาวน์โหลดเด้อ</title>").replace('>INVITE<', '>ADD-ON<'), {
    status: state === "open" ? 200 : 410,
    headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store", "x-robots-tag": "noindex" },
  });
}

// ---- accounts + search history ---------------------------------------------------------

const KEY_RE = /^[A-Za-z0-9_-]{43}$/;          // base64url of the 32-byte key the app derives from the password
const USER_RE = /^[a-z0-9_.]{3,20}$/;
const SESSION_MS = 180 * 24 * 3600 * 1000;
const LOGIN_WINDOW_MS = 15 * 60 * 1000;
const HISTORY_MAX = 500;

const b64u = (bytes) => bytesToB64(bytes).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
const sha256b64u = async (text) => b64u(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text)));
const clientIp = (req) => req.headers.get("cf-connecting-ip") || "?";

/** Which app is calling: only real installs may use accounts (admin key / barber channel key / activated guest license). */
async function appAuth(req, env) {
  const flavor = req.headers.get("x-app") || "";
  if (flavor === "admin" || flavor === "personal") return (await isAdmin(req, env)) ? "admin" : null;
  if (flavor === "barber") return sameSecret(req.headers.get("x-channel-key"), (await cfg(env)).barber_key) ? "barber" : null;
  if (flavor === "guest") {
    const inv = await getInvite(env, String(req.headers.get("x-license-token") || ""));
    return inv && !inv.revoked && inv.device && inv.device === req.headers.get("x-device") ? "guest" : null;
  }
  return null;
}

async function attemptsExceeded(env, checks) {
  const since = now() - LOGIN_WINDOW_MS;
  for (const [k, max] of checks) {
    const r = await env.DB.prepare("SELECT COUNT(*) AS n FROM login_attempts WHERE k = ? AND ts > ?").bind(k, since).first();
    if (r.n >= max) return true;
  }
  return false;
}

const noteAttempt = (env, keys) =>
  env.DB.batch([
    ...keys.map((k) => env.DB.prepare("INSERT INTO login_attempts (k, ts) VALUES (?, ?)").bind(k, now())),
    env.DB.prepare("DELETE FROM login_attempts WHERE ts < ?").bind(now() - 3600 * 1000),
  ]);

/** Account of the Bearer session token, or null. */
async function sessionAccount(req, env) {
  const m = (req.headers.get("authorization") || "").match(/^Bearer ([A-Za-z0-9_-]{20,64})$/);
  if (!m) return null;
  const th = await sha256b64u(m[1]);
  const row = await env.DB.prepare(
    "SELECT s.last_used AS s_last, a.* FROM sessions s JOIN accounts a ON a.id = s.account_id WHERE s.token_hash = ?"
  ).bind(th).first();
  if (!row) return null;
  if (now() - row.s_last > SESSION_MS) {
    await env.DB.prepare("DELETE FROM sessions WHERE token_hash = ?").bind(th).run();
    return null;
  }
  if (now() - row.s_last > 24 * 3600 * 1000) {
    await env.DB.prepare("UPDATE sessions SET last_used = ? WHERE token_hash = ?").bind(now(), th).run();
  }
  row.th = th;
  return row;
}

async function startSession(env, acct, device) {
  const token = b64u(crypto.getRandomValues(new Uint8Array(32)));
  const th = await sha256b64u(token);
  await env.DB.batch([
    env.DB.prepare("INSERT INTO sessions (token_hash, account_id, created, last_used, device) VALUES (?, ?, ?, ?, ?)")
      .bind(th, acct.id, now(), now(), String(device || "").slice(0, 40)),
    env.DB.prepare("UPDATE accounts SET last_login = ? WHERE id = ?").bind(now(), acct.id),
    // keep the 20 most recently used sessions
    env.DB.prepare(
      "DELETE FROM sessions WHERE account_id = ?1 AND token_hash NOT IN (SELECT token_hash FROM sessions WHERE account_id = ?1 ORDER BY last_used DESC LIMIT 20)"
    ).bind(acct.id),
  ]);
  return { token, username: acct.username, name: acct.display_name || "" };
}

const hashKey = (salt, key) => sha256b64u(`${salt}|${key}`);

async function keyMatches(acct, key) {
  const given = await hashKey(acct ? acct.salt : "none", key);
  return !!acct && sameSecret(given, acct.hash);
}

async function accountRoutes(req, env, path) {
  if (req.method !== "POST") return new Response("Method not allowed", { status: 405 });
  if (!(await appAuth(req, env))) return json({ error: "unauthorized" }, 401);
  const body = await req.json().catch(() => ({}));
  const device = req.headers.get("x-device") || "";

  if (path === "/api/account/register") return accRegister(req, env, body, device);
  if (path === "/api/account/login") return accLogin(req, env, body, device);
  if (path === "/api/account/reset") return accReset(req, env, body, device);

  const acct = await sessionAccount(req, env);
  if (!acct) return json({ error: "ต้องเข้าสู่ระบบใหม่", session: false }, 401);
  switch (path) {
    case "/api/account/me": return accMe(env, acct);
    case "/api/account/logout":
      await env.DB.prepare("DELETE FROM sessions WHERE token_hash = ?").bind(acct.th).run();
      return json({ ok: true });
    case "/api/account/password": return accPassword(req, env, body, acct);
    case "/api/account/delete": return accDelete(req, env, body, acct);
    case "/api/history/add": return histAdd(env, body, acct);
    case "/api/history/list": return json({ items: await histList(env, acct.id) });
    case "/api/history/merge": return histMerge(env, body, acct);
    case "/api/history/remove": return histRemove(env, body, acct);
    case "/api/history/clear":
      await env.DB.prepare("DELETE FROM search_history WHERE account_id = ?").bind(acct.id).run();
      return json({ ok: true });
  }
  return new Response("Not found", { status: 404 });
}

async function accRegister(req, env, body, device) {
  const username = String(body.username || "").trim().toLowerCase();
  const key = String(body.key || "");
  if (!USER_RE.test(username)) return json({ error: "ชื่อผู้ใช้ใช้ได้เฉพาะ a-z 0-9 _ . ยาว 3–20 ตัว" }, 400);
  if (!KEY_RE.test(key)) return json({ error: "ข้อมูลรหัสผ่านไม่ถูกต้อง" }, 400);
  const ip = clientIp(req);
  const reg = await env.DB.prepare("SELECT COUNT(*) AS n FROM login_attempts WHERE k = ? AND ts > ?").bind("reg:" + ip, now() - 3600 * 1000).first();
  if (reg.n >= 10) return json({ error: "สมัครบ่อยเกินไป ลองใหม่ภายหลัง" }, 429);
  const taken = await env.DB.prepare("SELECT 1 AS x FROM accounts WHERE username = ?").bind(username).first();
  if (taken) return json({ error: "ชื่อผู้ใช้นี้ถูกใช้แล้ว" }, 409);
  const id = randomToken(12), salt = randomToken(16), name = cleanName(body.name);
  try {
    await env.DB.prepare("INSERT INTO accounts (id, username, display_name, salt, hash, created) VALUES (?, ?, ?, ?, ?, ?)")
      .bind(id, username, name, salt, await hashKey(salt, key), now()).run();
  } catch {
    return json({ error: "ชื่อผู้ใช้นี้ถูกใช้แล้ว" }, 409); // lost a race on the unique index
  }
  await noteAttempt(env, ["reg:" + ip]);
  return json(await startSession(env, { id, username, display_name: name }, device));
}

async function accLogin(req, env, body, device) {
  const username = String(body.username || "").trim().toLowerCase();
  const key = String(body.key || "");
  if (!USER_RE.test(username) || !KEY_RE.test(key)) return json({ error: "ชื่อผู้ใช้หรือรหัสผ่านไม่ถูกต้อง" }, 401);
  const ip = clientIp(req);
  if (await attemptsExceeded(env, [["u:" + username, 8], ["ip:" + ip, 40]])) {
    return json({ error: "ลองผิดหลายครั้ง กรุณารอ 15 นาทีแล้วลองใหม่" }, 429);
  }
  const acct = await env.DB.prepare("SELECT * FROM accounts WHERE username = ?").bind(username).first();
  if (!(await keyMatches(acct, key))) {
    await noteAttempt(env, ["u:" + username, "ip:" + ip]);
    return json({ error: "ชื่อผู้ใช้หรือรหัสผ่านไม่ถูกต้อง" }, 401);
  }
  await env.DB.prepare("DELETE FROM login_attempts WHERE k = ?").bind("u:" + username).run();
  return json(await startSession(env, acct, device));
}

/** Forgot password: the admin hands out a one-time code (24 h); with it the user sets a new password. */
async function accReset(req, env, body, device) {
  const username = String(body.username || "").trim().toLowerCase();
  const code = String(body.code || "").trim();
  const key = String(body.key || "");
  if (!USER_RE.test(username) || !KEY_RE.test(key) || code.length < 6) return json({ error: "ข้อมูลไม่ถูกต้อง" }, 400);
  const ip = clientIp(req);
  if (await attemptsExceeded(env, [["r:" + username, 5], ["ip:" + ip, 40]])) {
    return json({ error: "ลองผิดหลายครั้ง กรุณารอ 15 นาทีแล้วลองใหม่" }, 429);
  }
  const acct = await env.DB.prepare("SELECT * FROM accounts WHERE username = ?").bind(username).first();
  const ok = acct && acct.reset_hash && acct.reset_exp > now() && sameSecret(await sha256b64u(code), acct.reset_hash);
  if (!ok) {
    await noteAttempt(env, ["r:" + username, "ip:" + ip]);
    return json({ error: "รหัสรีเซ็ตไม่ถูกต้องหรือหมดอายุ" }, 401);
  }
  const salt = randomToken(16);
  await env.DB.batch([
    env.DB.prepare("UPDATE accounts SET salt = ?, hash = ?, reset_hash = NULL, reset_exp = NULL WHERE id = ?")
      .bind(salt, await hashKey(salt, key), acct.id),
    env.DB.prepare("DELETE FROM sessions WHERE account_id = ?").bind(acct.id),
  ]);
  return json(await startSession(env, acct, device));
}

async function accMe(env, acct) {
  const h = await env.DB.prepare("SELECT COUNT(*) AS n FROM search_history WHERE account_id = ?").bind(acct.id).first();
  return json({ username: acct.username, name: acct.display_name || "", created: acct.created, history: h.n });
}

async function accPassword(req, env, body, acct) {
  const key = String(body.key || ""), newKey = String(body.newKey || "");
  if (!KEY_RE.test(key) || !KEY_RE.test(newKey)) return json({ error: "ข้อมูลรหัสผ่านไม่ถูกต้อง" }, 400);
  const ip = clientIp(req);
  if (await attemptsExceeded(env, [["u:" + acct.username, 8], ["ip:" + ip, 40]])) {
    return json({ error: "ลองผิดหลายครั้ง กรุณารอ 15 นาทีแล้วลองใหม่" }, 429);
  }
  if (!(await keyMatches(acct, key))) {
    await noteAttempt(env, ["u:" + acct.username, "ip:" + ip]);
    return json({ error: "รหัสผ่านเดิมไม่ถูกต้อง" }, 401);
  }
  const salt = randomToken(16);
  await env.DB.batch([
    env.DB.prepare("UPDATE accounts SET salt = ?, hash = ? WHERE id = ?").bind(salt, await hashKey(salt, newKey), acct.id),
    env.DB.prepare("DELETE FROM sessions WHERE account_id = ? AND token_hash <> ?").bind(acct.id, acct.th),
  ]);
  return json({ ok: true });
}

async function accDelete(req, env, body, acct) {
  const key = String(body.key || "");
  if (!KEY_RE.test(key)) return json({ error: "ข้อมูลรหัสผ่านไม่ถูกต้อง" }, 400);
  const ip = clientIp(req);
  if (await attemptsExceeded(env, [["u:" + acct.username, 8], ["ip:" + ip, 40]])) {
    return json({ error: "ลองผิดหลายครั้ง กรุณารอ 15 นาทีแล้วลองใหม่" }, 429);
  }
  if (!(await keyMatches(acct, key))) {
    await noteAttempt(env, ["u:" + acct.username, "ip:" + ip]);
    return json({ error: "รหัสผ่านไม่ถูกต้อง" }, 401);
  }
  await deleteAccount(env, acct.id);
  return json({ ok: true });
}

const deleteAccount = (env, id) =>
  env.DB.batch([
    env.DB.prepare("DELETE FROM search_history WHERE account_id = ?").bind(id),
    env.DB.prepare("DELETE FROM sessions WHERE account_id = ?").bind(id),
    env.DB.prepare("DELETE FROM accounts WHERE id = ?").bind(id),
  ]);

// ---- search history (ranked: most searched first, then most recent) ---------------------------

/** Lower-case, single spaces, max 80 chars. */
const normQuery = (v) => String(v ?? "").replace(/[\u0000-\u001f\u007f]/g, " ").replace(/\s+/g, " ").trim().toLowerCase().slice(0, 80);
const shownQuery = (v) => String(v ?? "").replace(/[\u0000-\u001f\u007f]/g, " ").replace(/\s+/g, " ").trim().slice(0, 80);

async function histList(env, accountId) {
  const { results } = await env.DB.prepare(
    "SELECT shown AS q, cnt AS n, last_used AS t FROM search_history WHERE account_id = ? ORDER BY cnt DESC, last_used DESC LIMIT 100"
  ).bind(accountId).all();
  return results;
}

const trimHistory = (env, accountId) =>
  env.DB.prepare(
    "DELETE FROM search_history WHERE account_id = ?1 AND q NOT IN (SELECT q FROM search_history WHERE account_id = ?1 ORDER BY cnt DESC, last_used DESC LIMIT " + HISTORY_MAX + ")"
  ).bind(accountId).run();

async function histAdd(env, body, acct) {
  const q = normQuery(body.q);
  if (!q) return json({ error: "empty" }, 400);
  await env.DB.prepare(
    "INSERT INTO search_history (account_id, q, shown, cnt, last_used) VALUES (?, ?, ?, 1, ?) " +
    "ON CONFLICT(account_id, q) DO UPDATE SET cnt = cnt + 1, last_used = excluded.last_used, shown = excluded.shown"
  ).bind(acct.id, q, shownQuery(body.q), now()).run();
  await trimHistory(env, acct.id);
  return json({ ok: true });
}

/** Merge the device's list into the account's: counts and times take the larger value, so syncing twice never double-counts. */
async function histMerge(env, body, acct) {
  const byKey = new Map();
  for (const it of Array.isArray(body.items) ? body.items.slice(0, 600) : []) {
    const q = normQuery(it && it.q);
    if (!q) continue;
    const n = Math.min(Math.max(Math.floor(Number(it.n)) || 1, 1), 100000);
    const t = Math.min(Math.max(Math.floor(Number(it.t)) || now(), 0), now() + 86400000);
    const prev = byKey.get(q);
    if (!prev || n > prev.n) byKey.set(q, { q, s: shownQuery(it.q), n, t: Math.max(t, prev ? prev.t : 0) });
  }
  if (byKey.size) {
    await env.DB.prepare(
      "INSERT INTO search_history (account_id, q, shown, cnt, last_used) " +
      "SELECT ?1, json_extract(value, '$.q'), json_extract(value, '$.s'), json_extract(value, '$.n'), json_extract(value, '$.t') FROM json_each(?2) WHERE true " +
      "ON CONFLICT(account_id, q) DO UPDATE SET cnt = MAX(cnt, excluded.cnt), " +
      "shown = CASE WHEN excluded.last_used >= last_used THEN excluded.shown ELSE shown END, " +
      "last_used = MAX(last_used, excluded.last_used)"
    ).bind(acct.id, JSON.stringify([...byKey.values()])).run();
    await trimHistory(env, acct.id);
  }
  return json({ items: await histList(env, acct.id) });
}

async function histRemove(env, body, acct) {
  await env.DB.prepare("DELETE FROM search_history WHERE account_id = ? AND q = ?").bind(acct.id, normQuery(body.q)).run();
  return json({ ok: true });
}

// ---- admin: accounts ------------------------------------------------------------------------

async function adminAccounts(env) {
  const { results } = await env.DB.prepare(
    "SELECT id, username, display_name AS name, created, last_login, " +
    "(SELECT COUNT(*) FROM search_history h WHERE h.account_id = accounts.id) AS history FROM accounts ORDER BY created DESC LIMIT 200"
  ).all();
  return json({ accounts: results });
}

async function adminResetCode(req, env) {
  const { id } = await req.json();
  const code = randomToken(8);
  const r = await env.DB.prepare("UPDATE accounts SET reset_hash = ?, reset_exp = ? WHERE id = ?")
    .bind(await sha256b64u(code), now() + 24 * 3600 * 1000, String(id || "")).run();
  if (!r.meta.changes) return json({ error: "ไม่พบบัญชี" }, 404);
  return json({ code, expires: now() + 24 * 3600 * 1000 });
}

async function adminDeleteAccount(req, env) {
  const { id } = await req.json();
  await deleteAccount(env, String(id || ""));
  return json({ ok: true });
}

// ---- in-app updates -----------------------------------------------------------

async function updateInfo(env, flavor) {
  if (!FLAVORS.includes(flavor)) return json({ error: "unknown" }, 404);
  const meta = await apkMeta(env, flavor);
  if (!meta) return json({ error: "none" }, 404);
  const { versionCode, versionName, notes, mandatory, size } = meta;
  return json({ versionCode, versionName, notes, mandatory, size });
}

async function updateApk(req, env, ctx, flavor) {
  if (!FLAVORS.includes(flavor)) return json({ error: "unknown" }, 404);
  let ok = false;
  if (flavor === "admin" || flavor === "personal" || flavor === "finder") ok = await isAdmin(req, env);
  else if (flavor === "gps") ok = sameSecret(req.headers.get("x-gps-key"), (await cfg(env)).gps_key);
  else if (flavor === "barber" || flavor === "fbdl") ok = sameSecret(req.headers.get("x-channel-key"), (await cfg(env)).barber_key);
  else {
    const inv = await getInvite(env, String(req.headers.get("x-license-token") || ""));
    ok = !!inv && !inv.revoked && !!inv.device && inv.device === req.headers.get("x-device");
  }
  if (!ok) return json({ error: "unauthorized" }, 401);
  const meta = await apkMeta(env, flavor);
  if (!meta) return json({ error: "none" }, 404);
  return streamApk(env, ctx, flavor, meta, null, flavor === "win" ? "DownloadDer-Setup.exe" : "DownloadDer.apk");
}

function page(env, token, origin) {
  return getInvite(env, token).then((inv) => {
    const state = inviteState(inv);
    const left = inv ? Math.max(0, MAX_DOWNLOADS - inv.downloads) : 0;
    let body;
    if (state === "open") {
      const intent = `intent://activate?t=${token}#Intent;scheme=ddoe;package=${GUEST_PACKAGE};end`;
      body = `
        <div class="step"><span class="n">1</span><div>
          <b>ติดตั้งแอป</b><p>กดปุ่มแล้วรอดาวน์โหลด จากนั้นกด "ติดตั้ง" (ถ้าเครื่องถาม ให้อนุญาตการติดตั้งจากเบราว์เซอร์นี้)</p>
          ${left > 0 ? `<a class="btn red" href="/i/${token}/apk" onclick="this.textContent='กำลังดาวน์โหลด…'">ติดตั้งแอป</a>
          <p class="dim">ดาวน์โหลดได้อีก ${left} ครั้ง</p>` : `<p class="warn">ดาวน์โหลดครบจำนวนแล้ว</p>`}
        </div></div>
        <div class="step"><span class="n">2</span><div>
          <b>เปิดใช้งาน</b><p>ติดตั้งเสร็จแล้วกดปุ่มนี้ แอปจะเปิดและผูกกับเครื่องนี้ (ลิงก์นี้ใช้ได้กับเครื่องเดียว)</p>
          <a class="btn glass" href="${intent}">เปิดใช้งาน</a>
          <p class="dim">หรือเปิดแอปแล้วพิมพ์รหัส <code>${token}</code></p>
        </div></div>
        <div class="step"><span class="n">PC</span><div>
          <b>ใช้บนคอมพิวเตอร์ (Windows)</b><p>ดาวน์โหลดตัวติดตั้ง ติดตั้ง แล้วเปิดโปรแกรม วางลิงก์นี้หรือพิมพ์รหัส <code>${token}</code> (ลิงก์ใช้ได้กับเครื่องเดียว ถ้าจะใช้ทั้งมือถือและคอมพิวเตอร์ ขอลิงก์แยกกัน)</p>
          ${left > 0 ? `<a class="btn glass" href="/i/${token}/win">ดาวน์โหลดสำหรับ Windows</a>` : ``}
        </div></div>
        <p class="dim">ลิงก์หมดอายุ ${new Date(inv.expires).toLocaleString("th-TH", { timeZone: "Asia/Bangkok" })}</p>`;
    } else {
      const msg = {
        used: "ลิงก์นี้ถูกใช้แล้ว",
        expired: "ลิงก์นี้หมดอายุแล้ว",
        revoked: "ลิงก์นี้ถูกยกเลิกแล้ว",
        invalid: "ลิงก์ไม่ถูกต้อง",
      }[state];
      body = `<p class="warn big">${msg}</p><p class="dim">ขอลิงก์เชิญใหม่จากผู้ส่ง</p>`;
    }
    return new Response(html(body), {
      status: state === "open" ? 200 : 410,
      headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store", "x-robots-tag": "noindex" },
    });
  });
}

function html(body) {
  return `<!doctype html><html lang="th"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><meta name="robots" content="noindex">
<title>ติดตั้ง ดาวน์โหลดเด้อ</title>
<style>
:root{color-scheme:dark}
*{box-sizing:border-box}
body{margin:0;min-height:100vh;font-family:system-ui,"Noto Sans Thai",sans-serif;color:#fff;
 background:radial-gradient(circle at 95% 5%,rgba(229,57,53,.35),transparent 60%),radial-gradient(circle at 0 55%,rgba(255,45,117,.2),transparent 55%),linear-gradient(#0B0B14,#120810);}
main{max-width:440px;margin:0 auto;padding:28px 18px 40px}
h1{font-size:26px;margin:14px 0 2px;background:linear-gradient(90deg,#FF8A65,#FF4D6D,#E53935);-webkit-background-clip:text;color:transparent}
.lbl{color:#FF8A9E;font-size:11px;letter-spacing:.14em}
.logo{width:72px;height:72px;border-radius:20px;background:radial-gradient(circle at 50% 35%,#3A0F1E,#07070C);display:flex;align-items:center;justify-content:center;box-shadow:0 10px 30px rgba(255,45,85,.45);border:1.5px solid #FF4D6D}
.logo svg{width:40px;height:40px}
.step{display:flex;gap:14px;margin-top:22px;padding:16px;border-radius:18px;background:linear-gradient(rgba(28,26,38,.95),rgba(16,14,22,.95));border:1px solid rgba(255,77,109,.35);box-shadow:0 8px 24px rgba(0,0,0,.5)}
.n{flex:none;width:30px;height:30px;border-radius:50%;display:flex;align-items:center;justify-content:center;font-weight:700;background:linear-gradient(#FF7A5C,#C2185B)}
p{margin:6px 0;color:#B0B0BC;font-size:14px;line-height:1.5}
.btn{display:block;text-align:center;margin-top:12px;padding:15px;border-radius:14px;color:#fff;font-weight:700;text-decoration:none;font-size:16px}
.red{background:linear-gradient(#FF7A5C,#E53935,#C2185B);box-shadow:0 5px 0 #7A0F22,0 10px 24px rgba(255,45,85,.45)}
.glass{background:linear-gradient(#2E2C3A,#17151F);border:1px solid rgba(255,77,109,.4);box-shadow:0 5px 0 #07070B}
.dim{color:#7A7A86;font-size:12px}.warn{color:#FF5370}.big{font-size:20px;font-weight:700;margin-top:28px}
code{color:#FF8A9E}
</style></head><body><main>
<div class="logo"><svg viewBox="0 0 24 24"><path fill="#fff" d="M19,9h-4V3H9v6H5l7,7 7,-7zM5,18v2h14v-2H5z"/></svg></div>
<div class="lbl" style="margin-top:16px">INVITE</div><h1>ดาวน์โหลดเด้อ</h1>
${body}
</main></body></html>`;
}

// Noad — GPS tags + trips API. Used by the Android app (header x-gps-key) and the web app
// (Authorization: Bearer <web token>). Only the owner's own devices send data here.
//
//   POST /api/gps/ping                          -> { ok, now }
//   POST /api/gps/tag          { id, t, lat, lng, acc?, alt?, name?, note?, color?, device? }   (create / update)
//   POST /api/gps/tags         { limit? }                       -> { tags, now }
//   POST /api/gps/tag/delete   { id }
//   POST /api/gps/trip/start   { id, name?, t?, device? }
//   POST /api/gps/trip/points  { id, points: [[t, lat, lng, acc, alt, speed], ...], distance?, batt? }
//   POST /api/gps/trip/end     { id, t?, distance?, name? }
//   POST /api/gps/trips        { limit? }                       -> { trips, now }
//   POST /api/gps/trip         { id }                           -> { trip, points: [{t, lat, lng, acc, alt, speed}] }
//   POST /api/gps/trip/rename  { id, name }
//   POST /api/gps/trip/delete  { id }
//   POST /api/gps/fence       { id, name?, lat, lng, radius, color?, on_enter?, on_exit?, active?, device? }   (create / update)
//   POST /api/gps/fences      {}                               -> { fences, now }
//   POST /api/gps/fence/delete { id }                          (also removes its events)
//   POST /api/gps/fence/event { id, fence, kind: "enter"|"exit", t?, lat?, lng?, name?, device? }
//   POST /api/gps/fence/events { limit?, fence? }              -> { events, now }
//   POST /api/gps/device/ping { id, name?, t?, lat?, lng?, acc?, batt? }   (phone, while "find my device" is on) -> { ok, ring }
//   POST /api/gps/devices     {}                               -> { devices, now }
//   POST /api/gps/device/ring { id }                           ask the phone to sound an alarm at its next ping
//   POST /api/gps/device/delete { id }
//   POST /api/gps/live         {}                               -> { trips (recording now), now }
//   POST /api/gps/purge        { days }                         delete data older than N days
//   POST /api/gps/wipe         { confirm: "DELETE" }            delete everything
//   POST /api/gps/webtoken     {}  (phone key only)             -> { token, url }
//   POST /api/gps/webtoken/revoke {}  (phone key only)

const clip = (v, n) => String(v ?? "").replace(/[\u0000-\u001f\u007f]/g, " ").trim().slice(0, n);
const num = (v, lo, hi) => { if (v === null || v === undefined || v === "") return null; const n = Number(v); return Number.isFinite(n) && n >= lo && n <= hi ? n : null; };
const ID_RE = /^[A-Za-z0-9_-]{8,64}$/;
const COLORS = ["red", "orange", "yellow", "green", "teal", "blue", "purple", "pink", "gray"];
const DAY = 24 * 3600 * 1000;
const MAX_POINTS_PER_CALL = 300;
const MAX_POINTS_RETURNED = 6000;

async function authenticate(req, env, h) {
  const key = req.headers.get("x-gps-key");
  if (key && h.sameSecret(key, (await h.cfg(env)).gps_key)) return "device";
  const m = /^Bearer ([A-Za-z0-9]{20,64})$/.exec(req.headers.get("authorization") || "");
  if (m) {
    const row = await env.DB.prepare("SELECT expires FROM gps_web_tokens WHERE token_hash = ?").bind(await h.sha256b64u(m[1])).first();
    if (row && row.expires > h.now()) return "web";
  }
  return null;
}

export async function gpsApi(req, env, path, h) {
  const who = await authenticate(req, env, h);
  if (!who) return h.json({ error: "unauthorized" }, 401);
  const op = path.slice("/api/gps/".length);
  const b = await req.json().catch(() => ({}));
  const t0 = h.now();
  const id = clip(b.id, 64);
  const bad = (m = "bad request") => h.json({ error: m }, 400);

  switch (op) {
    case "ping":
      return h.json({ ok: true, role: who, now: t0 });

    case "tag": {
      const lat = num(b.lat, -90, 90), lng = num(b.lng, -180, 180);
      if (!ID_RE.test(id) || lat === null || lng === null) return bad();
      const color = COLORS.includes(b.color) ? b.color : "green";
      const t = num(b.t, 1e12, t0 + DAY) ?? t0;
      await env.DB.prepare(
        "INSERT INTO gps_tags (id, device, t, lat, lng, acc, alt, name, note, color, created) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11) " +
        "ON CONFLICT(id) DO UPDATE SET device = ?2, t = ?3, lat = ?4, lng = ?5, acc = ?6, alt = ?7, name = ?8, note = ?9, color = ?10"
      ).bind(id, clip(b.device, 40) || null, t, lat, lng, num(b.acc, 0, 1e6), num(b.alt, -1000, 100000), clip(b.name, 80), clip(b.note, 500), color, t0).run();
      return h.json({ ok: true });
    }
    case "tags": {
      const limit = Math.min(Math.max(Number(b.limit) || 500, 1), 2000);
      const { results } = await env.DB.prepare("SELECT id, device, t, lat, lng, acc, alt, name, note, color FROM gps_tags ORDER BY t DESC LIMIT ?").bind(limit).all();
      return h.json({ tags: results, now: t0 });
    }
    case "tag/delete":
      if (!id) return bad();
      await env.DB.prepare("DELETE FROM gps_tags WHERE id = ?").bind(id).run();
      return h.json({ ok: true });

    case "trip/start": {
      if (!ID_RE.test(id)) return bad();
      const t = num(b.t, 1e12, t0 + DAY) ?? t0;
      await env.DB.prepare("INSERT OR IGNORE INTO gps_trips (id, device, name, started, live) VALUES (?, ?, ?, ?, 1)")
        .bind(id, clip(b.device, 40) || null, clip(b.name, 80) || "เส้นทาง", t).run();
      return h.json({ ok: true });
    }
    case "trip/points": {
      if (!ID_RE.test(id) || !Array.isArray(b.points)) return bad();
      const clean = [];
      for (const p of b.points.slice(0, MAX_POINTS_PER_CALL)) {
        if (!Array.isArray(p)) continue;
        const t = num(p[0], 1e12, t0 + DAY), lat = num(p[1], -90, 90), lng = num(p[2], -180, 180);
        if (t === null || lat === null || lng === null) continue;
        clean.push([t, lat, lng, num(p[3], 0, 1e6), num(p[4], -1000, 100000), num(p[5], 0, 1000)]);
      }
      const trip = await env.DB.prepare("SELECT id FROM gps_trips WHERE id = ?").bind(id).first();
      if (!trip) return h.json({ error: "no such trip" }, 404);
      if (!clean.length) return h.json({ ok: true, saved: 0 });
      const last = clean.reduce((a, p) => (p[0] >= a[0] ? p : a));
      const dist = num(b.distance, 0, 1e9);
      const batt = num(b.batt, 0, 100);
      await env.DB.batch([
        env.DB.prepare(
          "INSERT OR IGNORE INTO gps_points (trip, t, lat, lng, acc, alt, speed) " +
          "SELECT ?1, json_extract(value, '$[0]'), json_extract(value, '$[1]'), json_extract(value, '$[2]'), json_extract(value, '$[3]'), json_extract(value, '$[4]'), json_extract(value, '$[5]') FROM json_each(?2)"
        ).bind(id, JSON.stringify(clean)),
        env.DB.prepare(
          "UPDATE gps_trips SET points = (SELECT COUNT(*) FROM gps_points WHERE trip = ?1), " +
          "distance = MAX(distance, COALESCE(?2, 0)), last_batt = COALESCE(?3, last_batt) WHERE id = ?1"
        ).bind(id, dist, batt === null ? null : Math.round(batt)),
        env.DB.prepare("UPDATE gps_trips SET last_t = ?2, last_lat = ?3, last_lng = ?4, last_acc = ?5 WHERE id = ?1 AND (last_t IS NULL OR last_t <= ?2)")
          .bind(id, last[0], last[1], last[2], last[3]),
      ]);
      return h.json({ ok: true, saved: clean.length });
    }
    case "trip/end": {
      if (!ID_RE.test(id)) return bad();
      const t = num(b.t, 1e12, t0 + DAY) ?? t0;
      const name = clip(b.name, 80);
      await env.DB.prepare("UPDATE gps_trips SET ended = ?2, live = 0, distance = MAX(distance, COALESCE(?3, 0)), name = CASE WHEN ?4 = '' THEN name ELSE ?4 END WHERE id = ?1")
        .bind(id, t, num(b.distance, 0, 1e9), name).run();
      return h.json({ ok: true });
    }
    case "trips": {
      const limit = Math.min(Math.max(Number(b.limit) || 100, 1), 500);
      const { results } = await env.DB.prepare("SELECT * FROM gps_trips ORDER BY started DESC LIMIT ?").bind(limit).all();
      return h.json({ trips: results, now: t0 });
    }
    case "trip": {
      if (!id) return bad();
      const trip = await env.DB.prepare("SELECT * FROM gps_trips WHERE id = ?").bind(id).first();
      if (!trip) return h.json({ error: "not found" }, 404);
      const n = trip.points || 0;
      const step = Math.max(1, Math.ceil(n / MAX_POINTS_RETURNED));
      const { results } = await env.DB.prepare(
        "SELECT t, lat, lng, acc, alt, speed FROM (SELECT t, lat, lng, acc, alt, speed, ROW_NUMBER() OVER (ORDER BY t) AS rn FROM gps_points WHERE trip = ?1) " +
        "WHERE rn % ?2 = 1 OR ?2 = 1 OR rn = ?3 ORDER BY t"
      ).bind(id, step, n).all();
      return h.json({ trip, points: results, step });
    }
    case "trip/rename": {
      const name = clip(b.name, 80);
      if (!id || !name) return bad();
      await env.DB.prepare("UPDATE gps_trips SET name = ? WHERE id = ?").bind(name, id).run();
      return h.json({ ok: true });
    }
    case "trip/delete":
      if (!id) return bad();
      await env.DB.batch([env.DB.prepare("DELETE FROM gps_points WHERE trip = ?").bind(id), env.DB.prepare("DELETE FROM gps_trips WHERE id = ?").bind(id)]);
      return h.json({ ok: true });
    case "fence": {
      const lat = num(b.lat, -90, 90), lng = num(b.lng, -180, 180), radius = num(b.radius, 20, 50000);
      if (!ID_RE.test(id) || lat === null || lng === null || radius === null) return bad();
      const color = COLORS.includes(b.color) ? b.color : "blue";
      const flag = (v, d) => (v === undefined || v === null ? d : v ? 1 : 0);
      await env.DB.prepare(
        "INSERT INTO gps_fences (id, device, name, lat, lng, radius, color, on_enter, on_exit, active, created) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11) " +
        "ON CONFLICT(id) DO UPDATE SET device = ?2, name = ?3, lat = ?4, lng = ?5, radius = ?6, color = ?7, on_enter = ?8, on_exit = ?9, active = ?10"
      ).bind(id, clip(b.device, 40) || null, clip(b.name, 80), lat, lng, radius, color, flag(b.on_enter, 1), flag(b.on_exit, 1), flag(b.active, 1), t0).run();
      return h.json({ ok: true });
    }
    case "fences": {
      const { results } = await env.DB.prepare("SELECT id, device, name, lat, lng, radius, color, on_enter, on_exit, active FROM gps_fences ORDER BY created DESC LIMIT 200").all();
      return h.json({ fences: results, now: t0 });
    }
    case "fence/delete":
      if (!id) return bad();
      await env.DB.batch([env.DB.prepare("DELETE FROM gps_fence_events WHERE fence = ?").bind(id), env.DB.prepare("DELETE FROM gps_fences WHERE id = ?").bind(id)]);
      return h.json({ ok: true });
    case "fence/event": {
      const kind = b.kind === "enter" || b.kind === "exit" ? b.kind : null;
      const fence = clip(b.fence, 64);
      if (!ID_RE.test(id) || !ID_RE.test(fence) || !kind) return bad();
      const t = num(b.t, 1e12, t0 + DAY) ?? t0;
      await env.DB.prepare("INSERT OR IGNORE INTO gps_fence_events (id, fence, name, kind, t, lat, lng, device) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
        .bind(id, fence, clip(b.name, 80), kind, t, num(b.lat, -90, 90), num(b.lng, -180, 180), clip(b.device, 40) || null).run();
      return h.json({ ok: true });
    }
    case "fence/events": {
      const limit = Math.min(Math.max(Number(b.limit) || 100, 1), 500);
      const fence = clip(b.fence, 64);
      const q = fence
        ? env.DB.prepare("SELECT id, fence, name, kind, t, lat, lng, device FROM gps_fence_events WHERE fence = ?2 ORDER BY t DESC LIMIT ?1").bind(limit, fence)
        : env.DB.prepare("SELECT id, fence, name, kind, t, lat, lng, device FROM gps_fence_events ORDER BY t DESC LIMIT ?1").bind(limit);
      const { results } = await q.all();
      return h.json({ events: results, now: t0 });
    }
    case "device/ping": {
      if (who !== "device") return h.json({ error: "phone key required" }, 403);
      if (!ID_RE.test(id)) return bad();
      const lat = num(b.lat, -90, 90), lng = num(b.lng, -180, 180);
      const hasPos = lat !== null && lng !== null;
      const t = hasPos ? (num(b.t, 1e12, t0 + DAY) ?? t0) : null;
      const batt = num(b.batt, 0, 100);
      await env.DB.prepare(
        "INSERT INTO gps_devices (id, name, last_t, lat, lng, acc, batt, seen) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8) " +
        "ON CONFLICT(id) DO UPDATE SET name = CASE WHEN ?2 = '' THEN name ELSE ?2 END, " +
        "last_t = COALESCE(?3, last_t), lat = CASE WHEN ?3 IS NULL THEN lat ELSE ?4 END, lng = CASE WHEN ?3 IS NULL THEN lng ELSE ?5 END, " +
        "acc = CASE WHEN ?3 IS NULL THEN acc ELSE ?6 END, batt = COALESCE(?7, batt), seen = ?8"
      ).bind(id, clip(b.name, 40), t, hasPos ? lat : null, hasPos ? lng : null, hasPos ? num(b.acc, 0, 1e6) : null, batt === null ? null : Math.round(batt), t0).run();
      const row = await env.DB.prepare("SELECT ring_req FROM gps_devices WHERE id = ?").bind(id).first();
      const ring = !!row && row.ring_req > 0 && t0 - row.ring_req < 10 * 60 * 1000;
      if (row && row.ring_req > 0) await env.DB.prepare("UPDATE gps_devices SET ring_req = 0 WHERE id = ?").bind(id).run();
      return h.json({ ok: true, ring, now: t0 });
    }
    case "devices": {
      const { results } = await env.DB.prepare("SELECT id, name, last_t, lat, lng, acc, batt, seen, ring_req FROM gps_devices ORDER BY seen DESC LIMIT 50").all();
      return h.json({ devices: results, now: t0 });
    }
    case "device/ring": {
      if (!id) return bad();
      const r = await env.DB.prepare("UPDATE gps_devices SET ring_req = ? WHERE id = ?").bind(t0, id).run();
      return h.json({ ok: true, found: (r.meta?.changes ?? 1) > 0 });
    }
    case "device/delete":
      if (!id) return bad();
      await env.DB.prepare("DELETE FROM gps_devices WHERE id = ?").bind(id).run();
      return h.json({ ok: true });
    case "live": {
      const { results } = await env.DB.prepare("SELECT * FROM gps_trips WHERE live = 1 AND ended IS NULL ORDER BY last_t DESC LIMIT 10").all();
      return h.json({ trips: results, now: t0 });
    }
    case "purge": {
      const days = num(b.days, 1, 3650);
      if (days === null) return bad();
      const cutoff = t0 - days * DAY;
      await env.DB.batch([
        env.DB.prepare("DELETE FROM gps_points WHERE trip IN (SELECT id FROM gps_trips WHERE started < ?1 AND (ended IS NOT NULL OR started < ?1 - 2 * 86400000))").bind(cutoff),
        env.DB.prepare("DELETE FROM gps_trips WHERE started < ?1 AND (ended IS NOT NULL OR started < ?1 - 2 * 86400000)").bind(cutoff),
        env.DB.prepare("DELETE FROM gps_tags WHERE t < ?").bind(cutoff),
        env.DB.prepare("DELETE FROM gps_fence_events WHERE t < ?").bind(cutoff),
      ]);
      return h.json({ ok: true });
    }
    case "wipe":
      if (b.confirm !== "DELETE") return bad("type DELETE to confirm");
      await env.DB.batch([env.DB.prepare("DELETE FROM gps_points"), env.DB.prepare("DELETE FROM gps_trips"), env.DB.prepare("DELETE FROM gps_tags"), env.DB.prepare("DELETE FROM gps_fence_events"), env.DB.prepare("DELETE FROM gps_fences"), env.DB.prepare("DELETE FROM gps_devices")]);
      return h.json({ ok: true });

    case "webtoken": {
      if (who !== "device") return h.json({ error: "phone key required" }, 403);
      // A login for the web app: random token (only its hash is kept), valid 90 days, revocable.
      const token = h.randomToken(40);
      await env.DB.batch([
        env.DB.prepare("DELETE FROM gps_web_tokens WHERE expires < ?").bind(t0),
        env.DB.prepare("DELETE FROM gps_web_tokens WHERE token_hash NOT IN (SELECT token_hash FROM gps_web_tokens ORDER BY created DESC LIMIT 19)"),
        env.DB.prepare("INSERT INTO gps_web_tokens (token_hash, created, expires, label) VALUES (?, ?, ?, ?)").bind(await h.sha256b64u(token), t0, t0 + 90 * DAY, clip(b.label, 40)),
      ]);
      return h.json({ token, url: `${new URL(req.url).origin}/gps#t=${token}` });
    }
    case "webtoken/revoke":
      if (who !== "device") return h.json({ error: "phone key required" }, 403);
      await env.DB.prepare("DELETE FROM gps_web_tokens").run();
      return h.json({ ok: true });

    default:
      return h.json({ error: "not found" }, 404);
  }
}

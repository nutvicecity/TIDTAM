package com.example.pikat

import android.content.Context
import android.os.BatteryManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

object Net {
    /** POST to /api/gps/<path>; returns the parsed answer only for HTTP 200. */
    fun post(path: String, body: JSONObject, timeoutMs: Int = 15_000): JSONObject? = runCatching {
        val c = URL("${BuildConfig.SERVER_URL}/api/gps/$path").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs
        c.setRequestProperty("content-type", "application/json")
        c.setRequestProperty("x-gps-key", BuildConfig.GPS_KEY)
        c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        if (c.responseCode != 200) null else JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
    }.getOrNull()
}

fun newId(): String = UUID.randomUUID().toString().replace("-", "")

/** Uploads whatever is not on the server yet. Safe to call at any time and from any thread. */
object Sync {
    private val lock = Any()

    fun battery(ctx: Context): Int =
        (ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    /** @return true when everything is uploaded. */
    fun run(ctx: Context): Boolean = synchronized(lock) {
        val db = Db.get(ctx)
        val device = android.os.Build.MODEL ?: "phone"
        var ok = true

        for (t in db.tagsToSync()) {
            if (t.del) {
                if (Net.post("tag/delete", JSONObject().put("id", t.id)) != null) db.removeTag(t.id) else ok = false
            } else {
                val b = JSONObject().put("id", t.id).put("t", t.t).put("lat", t.lat).put("lng", t.lng).put("acc", t.acc.toDouble())
                    .put("name", t.name).put("note", t.note).put("color", t.color).put("device", device)
                if (Net.post("tag", b) != null) db.tagSynced(t.id) else ok = false
            }
        }

        for (f in db.fencesToSync()) {
            if (f.del) {
                if (Net.post("fence/delete", JSONObject().put("id", f.id)) != null) db.removeFence(f.id) else ok = false
            } else {
                val b = JSONObject().put("id", f.id).put("name", f.name).put("lat", f.lat).put("lng", f.lng).put("radius", f.radius).put("color", f.color)
                    .put("on_enter", f.onEnter).put("on_exit", f.onExit).put("active", f.active).put("device", device)
                if (Net.post("fence", b) != null) db.fenceSynced(f.id) else ok = false
            }
        }
        // events only after their fence exists on the server; a fence that is still waiting is retried next time
        if (ok) for (e in db.eventsToSync()) {
            val b = JSONObject().put("id", e.id).put("fence", e.fence).put("name", e.name).put("kind", e.kind).put("t", e.t)
                .put("lat", e.lat).put("lng", e.lng).put("device", device)
            if (Net.post("fence/event", b) != null) db.eventSynced(e.id) else ok = false
        }

        for (tr0 in db.tripsToSync()) {
            if (tr0.del) {
                if (Net.post("trip/delete", JSONObject().put("id", tr0.id)) != null) db.removeTrip(tr0.id) else ok = false
                continue
            }
            if (!tr0.stSynced) {
                val b = JSONObject().put("id", tr0.id).put("name", tr0.name).put("t", tr0.started).put("device", device)
                if (Net.post("trip/start", b) != null) db.tripStarted(tr0.id) else { ok = false; continue }
            }
            while (true) {
                val batch = db.unsyncedPoints(tr0.id, 200)
                if (batch.isEmpty()) break
                val arr = JSONArray()
                for (p in batch) arr.put(JSONArray().put(p.t).put(p.lat).put(p.lng).put(p.acc.toDouble())
                    .put(p.alt ?: JSONObject.NULL).put(p.speed?.toDouble() ?: JSONObject.NULL))
                val dist = db.trip(tr0.id)?.distance ?: tr0.distance
                val b = JSONObject().put("id", tr0.id).put("points", arr).put("distance", dist).put("batt", battery(ctx))
                if (Net.post("trip/points", b, 25_000) != null) db.pointsSynced(tr0.id, batch.last().t) else { ok = false; break }
            }
            val tr = db.trip(tr0.id) ?: continue
            if (tr.ended != null && !tr.enSynced && db.unsyncedPoints(tr.id, 1).isEmpty()) {
                val b = JSONObject().put("id", tr.id).put("t", tr.ended).put("distance", tr.distance).put("name", tr.name)
                if (Net.post("trip/end", b) != null) db.tripEnded(tr.id) else ok = false
            }
        }
        ok
    }
}

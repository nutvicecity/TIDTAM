package com.example.pikat

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class Tag(
    val id: String, val t: Long, val lat: Double, val lng: Double, val acc: Float,
    val name: String, val note: String, val color: String, val synced: Boolean, val del: Boolean,
)

class Trip(
    val id: String, val name: String, val started: Long, val ended: Long?, val distance: Double, val points: Int,
    val stSynced: Boolean, val enSynced: Boolean, val del: Boolean,
)

class Fence(
    val id: String, val name: String, val lat: Double, val lng: Double, val radius: Double, val color: String,
    val onEnter: Boolean, val onExit: Boolean, val active: Boolean,
    /** 1 = inside, 0 = outside, -1 = not known yet (no position seen since watching started). */
    val inside: Int, val synced: Boolean, val del: Boolean,
)

class FenceEvent(val id: String, val fence: String, val name: String, val kind: String, val t: Long, val lat: Double, val lng: Double, val synced: Boolean)

class Pt(val t: Long, val lat: Double, val lng: Double, val acc: Float, val alt: Double?, val speed: Float?)

/** Everything is stored on the phone first and uploaded later, so nothing is lost without a network. */
class Db private constructor(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, "pikat.db", null, 2) {

    override fun onCreate(d: SQLiteDatabase) {
        d.execSQL("CREATE TABLE tags (id TEXT PRIMARY KEY, t INTEGER, lat REAL, lng REAL, acc REAL, name TEXT, note TEXT, color TEXT, synced INTEGER DEFAULT 0, del INTEGER DEFAULT 0)")
        d.execSQL("CREATE TABLE trips (id TEXT PRIMARY KEY, name TEXT, started INTEGER, ended INTEGER, distance REAL DEFAULT 0, points INTEGER DEFAULT 0, st_synced INTEGER DEFAULT 0, en_synced INTEGER DEFAULT 0, del INTEGER DEFAULT 0)")
        d.execSQL("CREATE TABLE points (trip TEXT, t INTEGER, lat REAL, lng REAL, acc REAL, alt REAL, speed REAL, synced INTEGER DEFAULT 0, PRIMARY KEY (trip, t))")
        createFenceTables(d)
    }

    private fun createFenceTables(d: SQLiteDatabase) {
        d.execSQL("CREATE TABLE IF NOT EXISTS fences (id TEXT PRIMARY KEY, name TEXT, lat REAL, lng REAL, radius REAL, color TEXT, on_enter INTEGER DEFAULT 1, on_exit INTEGER DEFAULT 1, active INTEGER DEFAULT 1, inside INTEGER DEFAULT -1, created INTEGER, synced INTEGER DEFAULT 0, del INTEGER DEFAULT 0)")
        d.execSQL("CREATE TABLE IF NOT EXISTS fence_events (id TEXT PRIMARY KEY, fence TEXT, name TEXT, kind TEXT, t INTEGER, lat REAL, lng REAL, synced INTEGER DEFAULT 0)")
    }

    override fun onUpgrade(d: SQLiteDatabase, o: Int, n: Int) { if (o < 2) createFenceTables(d) }

    // ---- tags ----
    fun addTag(t: Tag) {
        writableDatabase.insertWithOnConflict("tags", null, ContentValues().apply {
            put("id", t.id); put("t", t.t); put("lat", t.lat); put("lng", t.lng); put("acc", t.acc)
            put("name", t.name); put("note", t.note); put("color", t.color); put("synced", 0); put("del", 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun readTags(where: String, limit: Int): List<Tag> {
        val out = ArrayList<Tag>()
        readableDatabase.rawQuery("SELECT id,t,lat,lng,acc,name,note,color,synced,del FROM tags WHERE $where ORDER BY t DESC LIMIT $limit", null).use { c ->
            while (c.moveToNext()) out += Tag(c.getString(0), c.getLong(1), c.getDouble(2), c.getDouble(3), c.getFloat(4),
                c.getString(5) ?: "", c.getString(6) ?: "", c.getString(7) ?: "green", c.getInt(8) == 1, c.getInt(9) == 1)
        }
        return out
    }

    fun tags(limit: Int = 30) = readTags("del = 0", limit)
    fun tagsToSync() = readTags("synced = 0 OR del = 1", 500)
    fun tagSynced(id: String) { writableDatabase.execSQL("UPDATE tags SET synced = 1 WHERE id = ?", arrayOf(id)) }
    fun deleteTag(id: String) { writableDatabase.execSQL("UPDATE tags SET del = 1 WHERE id = ?", arrayOf(id)) }
    fun removeTag(id: String) { writableDatabase.delete("tags", "id = ?", arrayOf(id)) }

    // ---- geofences ----
    /** Creates or edits a fence; editing keeps the in/out state so no false enter/exit is raised. */
    fun saveFence(f: Fence) {
        val d = writableDatabase
        val v = ContentValues().apply {
            put("name", f.name); put("lat", f.lat); put("lng", f.lng); put("radius", f.radius); put("color", f.color)
            put("on_enter", if (f.onEnter) 1 else 0); put("on_exit", if (f.onExit) 1 else 0); put("active", if (f.active) 1 else 0)
            put("synced", 0); put("del", 0)
        }
        if (d.update("fences", v, "id = ?", arrayOf(f.id)) == 0) {
            v.put("id", f.id); v.put("inside", -1); v.put("created", System.currentTimeMillis())
            d.insert("fences", null, v)
        }
    }

    private fun readFences(where: String): List<Fence> {
        val out = ArrayList<Fence>()
        readableDatabase.rawQuery("SELECT id,name,lat,lng,radius,color,on_enter,on_exit,active,inside,synced,del FROM fences WHERE $where ORDER BY created DESC", null).use { c ->
            while (c.moveToNext()) out += Fence(c.getString(0), c.getString(1) ?: "", c.getDouble(2), c.getDouble(3), c.getDouble(4), c.getString(5) ?: "blue",
                c.getInt(6) == 1, c.getInt(7) == 1, c.getInt(8) == 1, c.getInt(9), c.getInt(10) == 1, c.getInt(11) == 1)
        }
        return out
    }

    fun fences() = readFences("del = 0")
    fun activeFences() = readFences("del = 0 AND active = 1")
    fun fencesToSync() = readFences("synced = 0 OR del = 1")
    fun fenceSynced(id: String) { writableDatabase.execSQL("UPDATE fences SET synced = 1 WHERE id = ?", arrayOf(id)) }
    fun deleteFence(id: String) { writableDatabase.execSQL("UPDATE fences SET del = 1 WHERE id = ?", arrayOf(id)) }
    fun removeFence(id: String) { writableDatabase.delete("fence_events", "fence = ?", arrayOf(id)); writableDatabase.delete("fences", "id = ?", arrayOf(id)) }
    fun setInside(id: String, inside: Int) { writableDatabase.execSQL("UPDATE fences SET inside = ? WHERE id = ?", arrayOf<Any>(inside, id)) }
    /** Called whenever watching starts: the phone may have moved meanwhile, so the first fix only sets the state. */
    fun resetFenceState() { writableDatabase.execSQL("UPDATE fences SET inside = -1") }

    fun addFenceEvent(e: FenceEvent) {
        writableDatabase.insertWithOnConflict("fence_events", null, ContentValues().apply {
            put("id", e.id); put("fence", e.fence); put("name", e.name); put("kind", e.kind); put("t", e.t); put("lat", e.lat); put("lng", e.lng); put("synced", 0)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    private fun readEvents(where: String, limit: Int): List<FenceEvent> {
        val out = ArrayList<FenceEvent>()
        readableDatabase.rawQuery("SELECT id,fence,name,kind,t,lat,lng,synced FROM fence_events WHERE $where ORDER BY t DESC LIMIT $limit", null).use { c ->
            while (c.moveToNext()) out += FenceEvent(c.getString(0), c.getString(1), c.getString(2) ?: "", c.getString(3), c.getLong(4), c.getDouble(5), c.getDouble(6), c.getInt(7) == 1)
        }
        return out
    }

    fun fenceEvents(limit: Int = 8) = readEvents("1 = 1", limit)
    fun eventsToSync() = readEvents("synced = 0", 500)
    fun eventSynced(id: String) { writableDatabase.execSQL("UPDATE fence_events SET synced = 1 WHERE id = ?", arrayOf(id)) }

    // ---- trips ----
    fun startTrip(id: String, name: String, t: Long) {
        writableDatabase.insertWithOnConflict("trips", null, ContentValues().apply {
            put("id", id); put("name", name); put("started", t)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun endTrip(id: String, t: Long) { writableDatabase.execSQL("UPDATE trips SET ended = ?, en_synced = 0 WHERE id = ?", arrayOf<Any>(t, id)) }
    fun setProgress(id: String, distance: Double, points: Int) {
        writableDatabase.execSQL("UPDATE trips SET distance = ?, points = ? WHERE id = ?", arrayOf<Any>(distance, points, id))
    }
    fun renameTrip(id: String, name: String) { writableDatabase.execSQL("UPDATE trips SET name = ?, en_synced = 0 WHERE id = ?", arrayOf(name, id)) }
    fun tripStarted(id: String) { writableDatabase.execSQL("UPDATE trips SET st_synced = 1 WHERE id = ?", arrayOf(id)) }
    fun tripEnded(id: String) { writableDatabase.execSQL("UPDATE trips SET en_synced = 1 WHERE id = ?", arrayOf(id)) }
    fun deleteTrip(id: String) { writableDatabase.execSQL("UPDATE trips SET del = 1 WHERE id = ?", arrayOf(id)) }
    fun removeTrip(id: String) {
        writableDatabase.delete("points", "trip = ?", arrayOf(id)); writableDatabase.delete("trips", "id = ?", arrayOf(id))
    }

    private fun readTrips(where: String, limit: Int): List<Trip> {
        val out = ArrayList<Trip>()
        readableDatabase.rawQuery("SELECT id,name,started,ended,distance,points,st_synced,en_synced,del FROM trips WHERE $where ORDER BY started DESC LIMIT $limit", null).use { c ->
            while (c.moveToNext()) out += Trip(c.getString(0), c.getString(1) ?: "", c.getLong(2), if (c.isNull(3)) null else c.getLong(3),
                c.getDouble(4), c.getInt(5), c.getInt(6) == 1, c.getInt(7) == 1, c.getInt(8) == 1)
        }
        return out
    }

    fun trips(limit: Int = 30) = readTrips("del = 0", limit)
    fun trip(id: String) = readTrips("id = '${id.replace("'", "")}'", 1).firstOrNull()
    fun tripsToSync() = readTrips("del = 1 OR st_synced = 0 OR en_synced = 0 OR id IN (SELECT trip FROM points WHERE synced = 0)", 200)

    // ---- points ----
    fun addPoint(trip: String, p: Pt) {
        writableDatabase.insertWithOnConflict("points", null, ContentValues().apply {
            put("trip", trip); put("t", p.t); put("lat", p.lat); put("lng", p.lng); put("acc", p.acc)
            if (p.alt != null) put("alt", p.alt); if (p.speed != null) put("speed", p.speed)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun points(trip: String): List<Pt> = readPoints("trip = ? ", arrayOf(trip), 1_000_000)
    fun unsyncedPoints(trip: String, limit: Int) = readPoints("trip = ? AND synced = 0", arrayOf(trip), limit)

    private fun readPoints(where: String, args: Array<String>, limit: Int): List<Pt> {
        val out = ArrayList<Pt>()
        readableDatabase.rawQuery("SELECT t,lat,lng,acc,alt,speed FROM points WHERE $where ORDER BY t LIMIT $limit", args).use { c ->
            while (c.moveToNext()) out += Pt(c.getLong(0), c.getDouble(1), c.getDouble(2), c.getFloat(3),
                if (c.isNull(4)) null else c.getDouble(4), if (c.isNull(5)) null else c.getFloat(5))
        }
        return out
    }

    fun pointsSynced(trip: String, upTo: Long) {
        writableDatabase.execSQL("UPDATE points SET synced = 1 WHERE trip = ? AND t <= ? AND synced = 0", arrayOf<Any>(trip, upTo))
    }

    fun clearAll() {
        writableDatabase.delete("points", null, null); writableDatabase.delete("trips", null, null); writableDatabase.delete("tags", null, null)
        writableDatabase.delete("fence_events", null, null); writableDatabase.delete("fences", null, null)
    }

    companion object {
        @Volatile private var inst: Db? = null
        fun get(c: Context): Db = inst ?: synchronized(this) { inst ?: Db(c).also { inst = it } }
    }
}

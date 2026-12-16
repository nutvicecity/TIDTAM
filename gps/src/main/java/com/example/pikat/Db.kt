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

class Pt(val t: Long, val lat: Double, val lng: Double, val acc: Float, val alt: Double?, val speed: Float?)

/** Everything is stored on the phone first and uploaded later, so nothing is lost without a network. */
class Db private constructor(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, "pikat.db", null, 1) {

    override fun onCreate(d: SQLiteDatabase) {
        d.execSQL("CREATE TABLE tags (id TEXT PRIMARY KEY, t INTEGER, lat REAL, lng REAL, acc REAL, name TEXT, note TEXT, color TEXT, synced INTEGER DEFAULT 0, del INTEGER DEFAULT 0)")
        d.execSQL("CREATE TABLE trips (id TEXT PRIMARY KEY, name TEXT, started INTEGER, ended INTEGER, distance REAL DEFAULT 0, points INTEGER DEFAULT 0, st_synced INTEGER DEFAULT 0, en_synced INTEGER DEFAULT 0, del INTEGER DEFAULT 0)")
        d.execSQL("CREATE TABLE points (trip TEXT, t INTEGER, lat REAL, lng REAL, acc REAL, alt REAL, speed REAL, synced INTEGER DEFAULT 0, PRIMARY KEY (trip, t))")
    }

    override fun onUpgrade(d: SQLiteDatabase, o: Int, n: Int) {}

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
    }

    companion object {
        @Volatile private var inst: Db? = null
        fun get(c: Context): Db = inst ?: synchronized(this) { inst ?: Db(c).also { inst = it } }
    }
}

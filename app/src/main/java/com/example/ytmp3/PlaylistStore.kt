package com.example.ytmp3

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class Playlist(val id: Long, var name: String, val items: MutableList<Video>)

/** The user's playlists, saved as JSON in app storage (kept across restarts and updates). */
object PlaylistStore {

    private var lists: MutableList<Playlist>? = null

    private fun file(context: Context) = File(context.filesDir, "playlists.json")

    @Synchronized
    fun all(context: Context): List<Playlist> {
        lists?.let { return it }
        val loaded = runCatching {
            val arr = JSONArray(file(context).readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val its = o.getJSONArray("items")
                Playlist(
                    o.getLong("id"), o.getString("name"),
                    (0 until its.length()).map { j ->
                        val v = its.getJSONObject(j)
                        Video(v.getString("id"), v.getString("title"), v.optString("channel"),
                            v.optLong("duration"), v.optLong("views"))
                    }.toMutableList()
                )
            }.toMutableList()
        }.getOrElse { mutableListOf() }
        lists = loaded
        return loaded
    }

    fun get(context: Context, id: Long) = all(context).firstOrNull { it.id == id }

    @Synchronized
    private fun save(context: Context) {
        val arr = JSONArray()
        all(context).forEach { p ->
            arr.put(JSONObject().put("id", p.id).put("name", p.name).put("items", JSONArray().apply {
                p.items.forEach { v ->
                    put(JSONObject().put("id", v.id).put("title", v.title).put("channel", v.channel)
                        .put("duration", v.durationSec).put("views", v.views))
                }
            }))
        }
        val f = file(context)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(f)
    }

    fun create(context: Context, name: String): Playlist {
        val p = Playlist(System.currentTimeMillis(), name.trim().ifEmpty { "Playlist" }, mutableListOf())
        (all(context) as MutableList).add(0, p)
        save(context)
        return p
    }

    fun rename(context: Context, id: Long, name: String) {
        get(context, id)?.name = name.trim().ifEmpty { return }
        save(context)
    }

    fun delete(context: Context, id: Long) {
        (all(context) as MutableList).removeAll { it.id == id }
        save(context)
    }

    /** Returns false if the video is already in the playlist. */
    fun add(context: Context, id: Long, video: Video): Boolean {
        val p = get(context, id) ?: return false
        if (p.items.any { it.id == video.id }) return false
        p.items += video
        save(context)
        return true
    }

    fun remove(context: Context, id: Long, index: Int) {
        get(context, id)?.items?.let { if (index in it.indices) it.removeAt(index) }
        save(context)
    }

    fun move(context: Context, id: Long, from: Int, to: Int) {
        val its = get(context, id)?.items ?: return
        if (from !in its.indices || to !in its.indices) return
        its.add(to, its.removeAt(from))
        save(context)
    }
}

package com.example.ytmp3

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Last home-feed results per category, so the home screen shows videos instantly on launch. */
object FeedCache {
    private fun file(context: Context, key: String) = File(File(context.filesDir, "feed").apply { mkdirs() }, "$key.json")

    fun load(context: Context, key: String): List<Video> = runCatching {
        val arr = JSONArray(file(context, key).readText())
        (0 until arr.length()).map { i ->
            val v = arr.getJSONObject(i)
            Video(v.getString("id"), v.getString("title"), v.optString("channel"), v.optLong("duration"), v.optLong("views"))
        }
    }.getOrDefault(emptyList())

    fun save(context: Context, key: String, list: List<Video>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { v ->
                arr.put(JSONObject().put("id", v.id).put("title", v.title).put("channel", v.channel)
                    .put("duration", v.durationSec).put("views", v.views))
            }
            file(context, key).writeText(arr.toString())
        }
    }
}

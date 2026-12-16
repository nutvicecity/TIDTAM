package com.example.ddoefb

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

enum class Kind { VIDEO, AUDIO }

enum class State { QUEUED, DOWNLOADING, CONVERTING, DONE, FAILED, CANCELED }

class Job(
    val id: Int,
    val url: String,
    val title: String,
    val thumb: String,
    val kind: Kind,
    /** Highest picture height wanted; 0 = the best available. */
    val height: Int,
) {
    @Volatile var state = State.QUEUED
    @Volatile var progress = 0
    @Volatile var message = ""
    @Volatile var result: Uri? = null
    @Volatile var finishedAt = 0L
    val processId = "job-$id"

    val label get() = if (kind == Kind.AUDIO) "MP3" else if (height > 0) "MP4 · ${height}p" else "MP4 · ดีที่สุด"
    val mime get() = if (kind == Kind.AUDIO) "audio/mpeg" else "video/mp4"
    val active get() = state == State.QUEUED || state == State.DOWNLOADING || state == State.CONVERTING
}

/** The download list shared by the screen and [DownloadService]; finished ones are remembered between runs. */
object Downloads {
    private val nextId = AtomicInteger(1)
    private val main = Handler(Looper.getMainLooper())
    val jobs = CopyOnWriteArrayList<Job>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile private var notifyPending = false
    private var loaded = false

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    fun changed() {
        if (notifyPending) return
        notifyPending = true
        main.postDelayed({
            notifyPending = false
            listeners.forEach { it() }
        }, 100)
    }

    fun enqueue(context: Context, info: Engine.Info, kind: Kind, height: Int): Job {
        val job = Job(nextId.getAndIncrement(), info.url, info.title, info.thumbnail, kind, height)
        jobs.add(0, job)
        changed()
        val i = Intent(context, DownloadService::class.java)
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        return job
    }

    fun cancel(job: Job) {
        if (!job.active) return
        if (job.state == State.QUEUED) job.state = State.CANCELED else Engine.cancelProcess(job.processId)
        changed()
    }

    fun remove(context: Context, job: Job) {
        if (job.active) return
        jobs.remove(job)
        save(context)
        changed()
    }

    fun nextQueued(): Job? = jobs.lastOrNull { it.state == State.QUEUED }

    // ---- remembered downloads -----------------------------------------------------------------

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val arr = JSONArray(context.getSharedPreferences("downloads", Context.MODE_PRIVATE).getString("list", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val j = Job(nextId.getAndIncrement(), o.optString("url"), o.optString("title"), o.optString("thumb"),
                    if (o.optString("kind") == "AUDIO") Kind.AUDIO else Kind.VIDEO, o.optInt("height"))
                j.state = State.DONE; j.progress = 100; j.finishedAt = o.optLong("t")
                j.result = o.optString("uri").takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }
                jobs.add(j)
            }
        }
    }

    fun save(context: Context) {
        val arr = JSONArray()
        for (j in jobs.filter { it.state == State.DONE && it.result != null }.take(60)) {
            arr.put(JSONObject().put("url", j.url).put("title", j.title).put("thumb", j.thumb).put("kind", j.kind.name)
                .put("height", j.height).put("uri", j.result.toString()).put("t", j.finishedAt))
        }
        context.getSharedPreferences("downloads", Context.MODE_PRIVATE).edit().putString("list", arr.toString()).apply()
    }
}

package com.example.ytmp3

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

enum class Kind { AUDIO, VIDEO }

enum class JobState { QUEUED, DOWNLOADING, CONVERTING, DONE, FAILED, CANCELED }

class DownloadJob(
    val id: Int,
    val video: Video,
    val kind: Kind,
    /** Audio: "320" / "192" / "128" kbps. Video: max height, e.g. "720". */
    val quality: String,
    /** Set when converting a video that is already on the phone (no download). */
    val localUri: Uri? = null,
) {
    @Volatile var state = JobState.QUEUED
    @Volatile var progress = 0
    @Volatile var etaSec = 0L
    @Volatile var message = ""
    @Volatile var result: Uri? = null
    val processId = "job-$id"

    val label get() = if (kind == Kind.AUDIO) "MP3 · ${quality} kbps" else "MP4 · ${quality}p"
    val mime get() = if (kind == Kind.AUDIO) "audio/mpeg" else "video/mp4"
    val active get() = state == JobState.QUEUED || state == JobState.DOWNLOADING || state == JobState.CONVERTING
}

/** In-memory download list shared by the screens and [DownloadService]. */
object Downloads {
    private val nextId = AtomicInteger(1)
    private val main = Handler(Looper.getMainLooper())
    val jobs = CopyOnWriteArrayList<DownloadJob>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile private var notifyPending = false

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    /** Coalesces rapid progress updates into one UI refresh per frame-ish. */
    fun changed() {
        if (notifyPending) return
        notifyPending = true
        main.postDelayed({
            notifyPending = false
            listeners.forEach { it() }
        }, 100)
    }

    /** Convert a video file from the phone's storage to MP3 (picked with the system file picker). */
    fun enqueueLocal(context: Context, uri: Uri, name: String, kbps: String): DownloadJob {
        val id = nextId.getAndIncrement()
        val job = DownloadJob(id, Video("local-$id", name, "", 0, 0), Kind.AUDIO, kbps, uri)
        return start(context, job)
    }

    fun enqueue(context: Context, video: Video, kind: Kind, quality: String): DownloadJob =
        start(context, DownloadJob(nextId.getAndIncrement(), video, kind, quality))

    private fun start(context: Context, job: DownloadJob): DownloadJob {
        jobs.add(0, job)
        changed()
        val intent = Intent(context, DownloadService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
        else context.startService(intent)
        return job
    }

    fun cancel(job: DownloadJob) {
        if (!job.active) return
        if (job.state == JobState.QUEUED) job.state = JobState.CANCELED
        else Engine.cancel(job.processId)
        changed()
    }

    fun remove(job: DownloadJob) {
        if (job.active) return
        jobs.remove(job)
        changed()
    }

    fun latestFor(videoId: String): DownloadJob? = jobs.firstOrNull { it.video.id == videoId }

    fun nextQueued(): DownloadJob? = jobs.lastOrNull { it.state == JobState.QUEUED }

    val activeCount get() = jobs.count { it.active }
}

package com.example.ytmp3

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.SystemClock
import android.provider.MediaStore
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Runs queued downloads one at a time in the foreground, so they continue outside the app. */
class DownloadService : Service() {

    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var running = false
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        val notification = buildNotification("กำลังเตรียมดาวน์โหลด…", -1)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        if (!running) {
            running = true
            worker.execute { runQueue() }
        }
        return START_NOT_STICKY
    }

    private fun runQueue() {
        val ready = CountDownLatch(1)
        var initError: Throwable? = null
        Engine.init(this) { initError = it; ready.countDown() }
        ready.await(5, TimeUnit.MINUTES)

        while (true) {
            val job = Downloads.nextQueued() ?: break
            if (initError != null || !Engine.ready) {
                job.state = JobState.FAILED
                job.message = "เริ่มระบบไม่สำเร็จ"
                Downloads.changed()
                continue
            }
            runJob(job)
        }
        running = false
        // A job may have been queued between the last check and running = false.
        if (Downloads.nextQueued() != null) {
            running = true
            worker.execute { runQueue() }
            return
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun runJob(job: DownloadJob) {
        job.state = JobState.DOWNLOADING
        job.message = "กำลังเชื่อมต่อ…"
        Downloads.changed()
        notifyProgress(job, force = true)

        val outDir = File(cacheDir, "download/${job.id}").apply { deleteRecursively(); mkdirs() }
        val inDir = File(cacheDir, "convert/${job.id}")
        try {
            // Local video: copy it into the app's cache (the picker gives a content:// URI),
            // then let yt-dlp/ffmpeg extract the audio from that file.
            var source = job.video.url
            var outName = "%(title).120B"
            val local = job.localUri
            if (local != null) {
                job.message = "กำลังเตรียมไฟล์…"
                Downloads.changed()
                notifyProgress(job, force = true)
                inDir.deleteRecursively(); inDir.mkdirs()
                val ext = job.video.title.substringAfterLast('.', "").lowercase().takeIf { it.length in 2..4 } ?: "mp4"
                val src = File(inDir, "input.$ext")
                val size = contentResolver.query(local, arrayOf(OpenableColumns.SIZE), null, null, null)
                    ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L } ?: 0L
                if (size > 0 && cacheDir.usableSpace < size * 22 / 10) {
                    throw IllegalStateException("พื้นที่ว่างในเครื่องไม่พอ (ต้องการประมาณ ${size * 22 / 10 / 1048576} MB)")
                }
                contentResolver.openInputStream(local)!!.use { input -> src.outputStream().use { input.copyTo(it) } }
                source = Uri.fromFile(src).toString()
                val stem = job.video.title.substringBeforeLast('.').replace(Regex("""[\\/:*?"<>|%\u0000-\u001f]"""), "_").trim().take(120)
                outName = stem.ifEmpty { "audio" }
            }
            val request = YoutubeDLRequest(source).apply {
                if (local != null) addOption("--enable-file-urls")
                addOption("--no-playlist")
                addOption("--no-mtime")
                addOption("--embed-metadata")
                addOption("-o", "${outDir.absolutePath}/$outName.%(ext)s")
                if (job.kind == Kind.AUDIO) {
                    addOption("-x")
                    addOption("--audio-format", "mp3")
                    addOption("--audio-quality", "${job.quality}K")
                } else {
                    val h = job.quality
                    addOption(
                        "-f",
                        "bv*[height<=$h][ext=mp4]+ba[ext=m4a]/b[height<=$h][ext=mp4]/bv*[height<=$h]+ba/b[height<=$h]/b"
                    )
                    addOption("--merge-output-format", "mp4")
                }
            }
            val response = YoutubeDL.getInstance().execute(request, job.processId) { progress, eta, line ->
                if (line.contains("[ExtractAudio]") || line.contains("[Merger]") ||
                    line.contains("[VideoConvertor]")
                ) {
                    job.state = JobState.CONVERTING
                    job.message = if (job.kind == Kind.AUDIO) "กำลังแปลงเป็น MP3…" else "กำลังรวมไฟล์วีดีโอ…"
                } else if (progress >= 0f) {
                    job.progress = progress.toInt()
                    job.etaSec = eta
                    job.message = ""
                }
                Downloads.changed()
                notifyProgress(job)
            }
            val ext = if (job.kind == Kind.AUDIO) "mp3" else "mp4"
            val file = outDir.listFiles()
                ?.filter { it.extension.equals(ext, ignoreCase = true) }
                ?.maxByOrNull { it.length() }
                ?: throw IllegalStateException(response.err.ifBlank { "ไม่พบไฟล์ที่ดาวน์โหลด" })

            job.state = JobState.CONVERTING
            job.message = "กำลังบันทึก…"
            Downloads.changed()
            job.result = save(file, job.kind)
            job.progress = 100
            job.state = JobState.DONE
            job.message = ""
        } catch (e: YoutubeDL.CanceledException) {
            job.state = JobState.CANCELED
            job.message = ""
        } catch (e: Exception) {
            job.state = JobState.FAILED
            job.message = e.message?.lines()?.lastOrNull { it.isNotBlank() } ?: e.toString()
        } finally {
            outDir.deleteRecursively()
            inDir.deleteRecursively()
            Downloads.changed()
        }
        if (job.state == JobState.DONE) notifyFinished(job)
    }

    // ---- saving ------------------------------------------------------------

    /** Copies into Music/YTMP3 or Movies/YTMP3 and returns a shareable content URI. */
    private fun save(file: File, kind: Kind): Uri? {
        val audio = kind == Kind.AUDIO
        val mime = if (audio) "audio/mpeg" else "video/mp4"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    (if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES) + "/$FOLDER"
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = if (audio) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val uri = contentResolver.insert(collection, values)
                ?: throw IllegalStateException("บันทึกไฟล์ไม่ได้")
            try {
                contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            } catch (e: Exception) {
                contentResolver.delete(uri, null, null)
                throw e
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            return uri
        }

        @Suppress("DEPRECATION")
        val dir = File(
            Environment.getExternalStoragePublicDirectory(
                if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
            ),
            FOLDER
        )
        dir.mkdirs()
        var dest = File(dir, file.name)
        var n = 1
        while (dest.exists()) dest = File(dir, "${file.nameWithoutExtension} (${n++}).${file.extension}")
        file.copyTo(dest)

        // file:// URIs can't be shared on API 24+, so ask the media scanner for a content:// one.
        val latch = CountDownLatch(1)
        var scanned: Uri? = null
        MediaScannerConnection.scanFile(this, arrayOf(dest.absolutePath), arrayOf(mime)) { _, uri ->
            scanned = uri
            latch.countDown()
        }
        latch.await(5, TimeUnit.SECONDS)
        return scanned
    }

    // ---- notifications -----------------------------------------------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "ดาวน์โหลด", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun openDownloadsIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, DownloadsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    @Suppress("DEPRECATION")
    private fun builder(): Notification.Builder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL)
        else Notification.Builder(this)

    private fun buildNotification(text: String, progress: Int, title: String = getString(R.string.app_name)): Notification =
        builder()
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openDownloadsIntent())
            .setProgress(100, progress.coerceAtLeast(0), progress < 0)
            .build()

    private fun notifyProgress(job: DownloadJob, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastNotify < 500) return
        lastNotify = now
        val queued = Downloads.jobs.count { it.state == JobState.QUEUED }
        val text = buildString {
            append(job.message.ifEmpty { "${job.progress}%" })
            if (queued > 0) append(" · รออีก $queued")
        }
        val indeterminate = job.state != JobState.DOWNLOADING
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_ID, buildNotification(text, if (indeterminate) -1 else job.progress, job.video.title))
    }

    private fun notifyFinished(job: DownloadJob) {
        val notification = builder()
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("ดาวน์โหลดเสร็จแล้ว")
            .setContentText("${job.video.title} (${job.label})")
            .setAutoCancel(true)
            .setContentIntent(openDownloadsIntent())
            .build()
        getSystemService(NotificationManager::class.java).notify(1000 + job.id, notification)
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIF_ID = 1
        const val FOLDER = "YTMP3"
    }
}

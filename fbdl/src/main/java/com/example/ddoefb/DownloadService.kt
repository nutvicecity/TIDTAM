package com.example.ddoefb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.Uri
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

/** Runs queued downloads one at a time in the foreground, so they continue while the app is closed. */
class DownloadService : Service() {

    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var running = false
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        val n = buildNotification("กำลังเตรียมดาวน์โหลด…", -1, getString(R.string.app_name))
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTIF_ID, n)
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
                job.state = State.FAILED
                job.message = "เริ่มระบบไม่สำเร็จ"
                Downloads.changed()
                continue
            }
            runJob(job)
        }
        running = false
        if (Downloads.nextQueued() != null) { running = true; worker.execute { runQueue() }; return }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun runJob(job: Job) {
        job.state = State.DOWNLOADING
        job.message = "กำลังเชื่อมต่อ…"
        Downloads.changed()
        notifyProgress(job, force = true)

        val outDir = File(cacheDir, "download/${job.id}").apply { deleteRecursively(); mkdirs() }
        try {
            val request = YoutubeDLRequest(job.url).apply {
                addOption("--no-playlist")
                addOption("--no-mtime")
                addOption("--embed-metadata")
                addOption("-o", "${outDir.absolutePath}/%(title).100B.%(ext)s")
                if (job.kind == Kind.AUDIO) {
                    addOption("-f", "bestaudio/best")
                    addOption("-x")
                    addOption("--audio-format", "mp3")
                    addOption("--audio-quality", "0")
                } else {
                    val h = job.height
                    addOption("-f", if (h > 0) "bv*[height<=$h]+ba/b[height<=$h]/b" else "bv*+ba/b")
                    addOption("--merge-output-format", "mp4")
                }
            }
            val response = YoutubeDL.getInstance().execute(request, job.processId) { progress, _, line ->
                if (line.contains("[ExtractAudio]") || line.contains("[Merger]") || line.contains("[VideoConvertor]")) {
                    job.state = State.CONVERTING
                    job.message = if (job.kind == Kind.AUDIO) "กำลังแปลงเป็น MP3…" else "กำลังรวมภาพและเสียง…"
                } else if (progress >= 0f) {
                    job.progress = progress.toInt()
                    job.message = ""
                }
                Downloads.changed()
                notifyProgress(job)
            }
            val ext = if (job.kind == Kind.AUDIO) "mp3" else "mp4"
            val file = outDir.listFiles()
                ?.filter { it.extension.equals(ext, ignoreCase = true) }
                ?.maxByOrNull { it.length() }
                ?: outDir.listFiles()?.filter { it.isFile }?.maxByOrNull { it.length() }
                ?: throw IllegalStateException(response.err.ifBlank { "ไม่พบไฟล์ที่ดาวน์โหลด" })

            job.state = State.CONVERTING
            job.message = "กำลังบันทึก…"
            Downloads.changed()
            job.result = save(file, job.kind)
            job.progress = 100
            job.finishedAt = System.currentTimeMillis()
            job.state = State.DONE
            job.message = ""
            Downloads.save(this)
        } catch (e: YoutubeDL.CanceledException) {
            job.state = State.CANCELED
            job.message = ""
        } catch (e: Exception) {
            job.state = State.FAILED
            job.message = Engine.explain(e.message ?: "").lines().firstOrNull { it.isNotBlank() } ?: e.toString()
        } finally {
            outDir.deleteRecursively()
            Downloads.changed()
        }
        if (job.state == State.DONE) notifyFinished(job)
    }

    // ---- saving to Movies/FBDL or Music/FBDL ----------------------------------------------------

    private fun save(file: File, kind: Kind): Uri? {
        val audio = kind == Kind.AUDIO
        val mime = if (audio) "audio/mpeg" else "video/mp4"
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, (if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES) + "/$FOLDER")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = if (audio) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = contentResolver.insert(collection, values) ?: throw IllegalStateException("บันทึกไฟล์ไม่ได้")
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
        val dir = File(Environment.getExternalStoragePublicDirectory(if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES), FOLDER)
        dir.mkdirs()
        var dest = File(dir, file.name)
        var n = 1
        while (dest.exists()) dest = File(dir, "${file.nameWithoutExtension} (${n++}).${file.extension}")
        file.copyTo(dest)
        val latch = CountDownLatch(1)
        var scanned: Uri? = null
        MediaScannerConnection.scanFile(this, arrayOf(dest.absolutePath), arrayOf(mime)) { _, uri -> scanned = uri; latch.countDown() }
        latch.await(5, TimeUnit.SECONDS)
        return scanned
    }

    // ---- notifications ---------------------------------------------------------------------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "ดาวน์โหลด", NotificationManager.IMPORTANCE_LOW))
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    @Suppress("DEPRECATION")
    private fun builder(): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)

    private fun buildNotification(text: String, progress: Int, title: String): Notification =
        builder().setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(title).setContentText(text)
            .setOnlyAlertOnce(true).setOngoing(true).setContentIntent(openApp())
            .setProgress(100, progress.coerceAtLeast(0), progress < 0).build()

    private fun notifyProgress(job: Job, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastNotify < 500) return
        lastNotify = now
        val queued = Downloads.jobs.count { it.state == State.QUEUED }
        val text = job.message.ifEmpty { "${job.progress}%" } + if (queued > 0) " · รออีก $queued" else ""
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_ID, buildNotification(text, if (job.state == State.DOWNLOADING) job.progress else -1, job.title))
    }

    private fun notifyFinished(job: Job) {
        val n = builder().setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle("ดาวน์โหลดเสร็จแล้ว")
            .setContentText("${job.title} (${job.label})").setAutoCancel(true).setContentIntent(openApp()).build()
        getSystemService(NotificationManager::class.java).notify(1000 + job.id, n)
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIF_ID = 1
        const val FOLDER = "FBDL"
    }
}

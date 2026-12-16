package com.example.ytmp3

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

private const val REQ_STORAGE = 71
private const val REQ_NOTIFY = 72

/** String value of [key], or "" when missing or JSON null (org.json would give the text "null"). */
fun org.json.JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key)

fun Activity.toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

val Int.dp get() = (this * android.content.res.Resources.getSystem().displayMetrics.density).toInt()

/** Bottom sheet for picking MP3 bitrate or video resolution. [only] limits it to one section. */
fun Activity.showDownloadSheet(video: Video, only: Kind? = null) =
    showDownloadSheet(listOf(video), video.title, only)

/** Download sheet for one or many videos (e.g. a whole playlist). */
fun Activity.showDownloadSheet(videos: List<Video>, title: String, only: Kind? = null) {
    if (videos.isEmpty()) return
    // Android 9 and older need storage permission to write to Music/Movies.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
        checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
    ) {
        requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQ_STORAGE)
        toast("อนุญาตการเข้าถึงไฟล์ แล้วกดดาวน์โหลดอีกครั้ง")
        return
    }
    // Progress notification (optional; downloads work without it).
    if (Build.VERSION.SDK_INT >= 33 &&
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
    }

    val dialog = Dialog(this)
    val view = layoutInflater.inflate(R.layout.dialog_download, null)
    view.findViewById<TextView>(R.id.sheetTitle).text =
        if (videos.size == 1) title else "$title · ${videos.size} คลิป"
    view.findViewById<View>(R.id.audioSection).visibility = if (only == Kind.VIDEO) View.GONE else View.VISIBLE
    view.findViewById<View>(R.id.videoSection).visibility = if (only == Kind.AUDIO) View.GONE else View.VISIBLE

    fun addOptions(container: LinearLayout, kind: Kind, options: List<Pair<String, String>>) {
        options.forEachIndexed { i, (quality, text) ->
            val option = TextView(this).apply {
                this.text = text
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, 0, 0, 5.dp)
                setBackgroundResource(if (i == 0) R.drawable.bg_primary else R.drawable.bg_option)
                stateListAnimator = android.animation.AnimatorInflater
                    .loadStateListAnimator(this@showDownloadSheet, R.animator.press_3d)
                if (Build.VERSION.SDK_INT >= 28) {
                    outlineSpotShadowColor = 0xFFFF2D55.toInt()
                    outlineAmbientShadowColor = 0xFFFF2D55.toInt()
                }
                setOnClickListener {
                    videos.forEach { Downloads.enqueue(this@showDownloadSheet, it, kind, quality) }
                    toast(if (videos.size == 1) "เพิ่มในรายการดาวน์โหลดแล้ว" else "เพิ่ม ${videos.size} คลิปในรายการดาวน์โหลดแล้ว")
                    dialog.dismiss()
                }
            }
            container.addView(option, LinearLayout.LayoutParams(0, 54.dp, 1f).apply {
                if (i > 0) marginStart = 8.dp
            })
        }
    }
    addOptions(
        view.findViewById(R.id.audioOptions), Kind.AUDIO,
        listOf("320" to "320 kbps", "192" to "192 kbps", "128" to "128 kbps")
    )
    addOptions(
        view.findViewById(R.id.videoOptions), Kind.VIDEO,
        listOf("1080" to "1080p", "720" to "720p", "480" to "480p", "360" to "360p")
    )

    // Single video: also offer "add to playlist".
    view.findViewById<TextView>(R.id.sheetPlaylist).apply {
        visibility = if (videos.size == 1) View.VISIBLE else View.GONE
        setOnClickListener { dialog.dismiss(); showAddToPlaylist(videos[0]) }
    }

    dialog.setContentView(view)
    dialog.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setGravity(Gravity.BOTTOM)
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setDimAmount(0.7f)
    }
    dialog.show()
}

/** Pick a playlist (or create one) and add [video] to it. */
fun Activity.showAddToPlaylist(video: Video) {
    val lists = PlaylistStore.all(this)
    val names = (listOf("➕ สร้าง Playlist ใหม่") + lists.map { "${it.name}  (${it.items.size})" }).toTypedArray()
    android.app.AlertDialog.Builder(this)
        .setTitle("เพิ่มลง Playlist")
        .setItems(names) { _, which ->
            if (which == 0) {
                promptText("สร้าง Playlist ใหม่", "ชื่อ Playlist", "") { name ->
                    val p = PlaylistStore.create(this, name)
                    PlaylistStore.add(this, p.id, video)
                    toast("เพิ่มลง “${p.name}” แล้ว")
                }
            } else {
                val p = lists[which - 1]
                toast(if (PlaylistStore.add(this, p.id, video)) "เพิ่มลง “${p.name}” แล้ว" else "มีใน “${p.name}” อยู่แล้ว")
            }
        }
        .show()
}

/** Simple one-line text input dialog. */
fun Activity.promptText(title: String, hint: String, initial: String, onOk: (String) -> Unit) {
    val field = android.widget.EditText(this).apply {
        setText(initial); this.hint = hint; setSingleLine(); setSelection(text.length)
    }
    android.app.AlertDialog.Builder(this)
        .setTitle(title)
        .setView(LinearLayout(this).apply { setPadding(24.dp, 8.dp, 24.dp, 0); addView(field, LinearLayout.LayoutParams(-1, -2)) })
        .setPositiveButton("ตกลง") { _, _ -> field.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onOk) }
        .setNegativeButton("ยกเลิก", null)
        .show()
}

fun Activity.openJob(job: DownloadJob) {
    val uri = job.result ?: return
    try {
        startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, job.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    } catch (_: Exception) {
        toast("ไม่พบแอปที่เปิดไฟล์นี้ได้")
    }
}

fun Activity.shareJob(job: DownloadJob) {
    val uri = job.result ?: return
    val intent = Intent(Intent.ACTION_SEND).setType(job.mime)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    startActivity(Intent.createChooser(intent, "แชร์"))
}

fun DownloadJob.statusText(): String = when (state) {
    JobState.QUEUED -> "รอคิว…"
    JobState.DOWNLOADING -> message.ifEmpty {
        "กำลังดาวน์โหลด $progress%" + if (etaSec > 0) " · เหลือ ${formatDuration(etaSec)}" else ""
    }
    JobState.CONVERTING -> message
    JobState.DONE -> "เสร็จแล้ว · " +
        if (kind == Kind.AUDIO) "Music/${DownloadService.FOLDER}" else "Movies/${DownloadService.FOLDER}"
    JobState.FAILED -> "ผิดพลาด: $message"
    JobState.CANCELED -> "ยกเลิกแล้ว"
}

/** Text of the per-job action button, or null to hide it. */
fun DownloadJob.actionText(): String? = when (state) {
    JobState.QUEUED, JobState.DOWNLOADING, JobState.CONVERTING -> "ยกเลิก"
    JobState.DONE -> if (result != null) "เปิด" else null
    JobState.FAILED, JobState.CANCELED -> "ลองใหม่"
}

fun Activity.runJobAction(job: DownloadJob) {
    when (job.state) {
        JobState.QUEUED, JobState.DOWNLOADING, JobState.CONVERTING -> Downloads.cancel(job)
        JobState.DONE -> openJob(job)
        JobState.FAILED, JobState.CANCELED -> {
            Downloads.remove(job)
            Downloads.enqueue(this, job.video, job.kind, job.quality)
        }
    }
}

// ---- passing a Video between screens ----------------------------------------

fun Intent.putVideo(v: Video): Intent = putExtra("id", v.id).putExtra("title", v.title)
    .putExtra("channel", v.channel).putExtra("duration", v.durationSec).putExtra("views", v.views)
    .putExtra("localUri", v.localUri)

fun Intent.getVideo(): Video? {
    val id = getStringExtra("id") ?: return null
    return Video(
        id, getStringExtra("title") ?: "", getStringExtra("channel") ?: "",
        getLongExtra("duration", 0L), getLongExtra("views", 0L), getStringExtra("localUri")
    )
}

fun Video.metaLine(): String =
    listOf(channel, formatViews(views), formatDuration(durationSec)).filter { it.isNotEmpty() }.joinToString(" · ")

package com.example.ytmp3

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

/** All downloads of this session: progress, cancel, open, share, retry. */
class DownloadsActivity : Activity() {

    private val worker = Executors.newSingleThreadExecutor()
    private val adapter = JobAdapter()
    private lateinit var emptyText: View
    private lateinit var footer: TextView
    private lateinit var updateButton: View

    private val onDownloadsChanged: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_downloads)
        mini = MiniPlayer(this)
        applyTechBackground()
        emptyText = findViewById(R.id.emptyText)
        footer = findViewById(R.id.footer)
        updateButton = findViewById(R.id.updateButton)

        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@DownloadsActivity)
            adapter = this@DownloadsActivity.adapter
            itemAnimator = null // avoid flicker on progress updates
        }
        findViewById<View>(R.id.backButton).setOnClickListener { finish() }
        updateButton.setOnClickListener { updateYtDlp() }
        footer.setOnClickListener { Updater.checkAndPrompt(this, manual = true) }
        findViewById<TextView>(R.id.appUpdateButton).apply {
            text = "ตรวจสอบอัปเดตแอป  (ตอนนี้ ${BuildConfig.VERSION_NAME})"
            setOnClickListener { Updater.checkAndPrompt(this@DownloadsActivity, manual = true) }
        }
        findViewById<TextView>(R.id.convertButton).setOnClickListener {
            // Add-on: only where unlocked (always in the admin app).
            if (Addons.isUnlocked(this, Addons.MP3_CONVERT)) pickLocalVideos()
            else {
                toast("ฟังก์ชันนี้เป็นส่วนเสริม ปลดล็อกด้วยลิงก์จากผู้ดูแล")
                startActivity(Intent(this, AddonActivity::class.java))
            }
        }
        findViewById<View>(R.id.editButton).setOnClickListener {
            startActivity(Intent(this, AudioEditActivity::class.java))
        }
        findViewById<View>(R.id.addonsLink).setOnClickListener {
            startActivity(android.content.Intent(this, AddonActivity::class.java))
        }

        Engine.init(this) { if (it == null) showVersion() }
    }

    private lateinit var mini: MiniPlayer

    // ---- convert videos stored on the phone to MP3 ----------------------------------------

    private fun pickLocalVideos() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        runCatching { startActivityForResult(intent, REQ_LOCAL) }.onFailure { toast("เปิดตัวเลือกไฟล์ไม่ได้") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_LOCAL || resultCode != RESULT_OK || data == null) return
        val uris = buildList {
            data.clipData?.let { c -> for (i in 0 until c.itemCount) add(c.getItemAt(i).uri) }
            data.data?.let { add(it) }
        }.distinct()
        if (uris.isEmpty()) return
        val options = arrayOf("128 kbps · ไฟล์เล็ก", "192 kbps · แนะนำ", "320 kbps · คุณภาพสูงสุด")
        val values = arrayOf("128", "192", "320")
        android.app.AlertDialog.Builder(this)
            .setTitle("แปลง ${uris.size} ไฟล์เป็น MP3")
            .setItems(options) { _, which ->
                for (uri in uris) {
                    val name = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "video.mp4"
                    Downloads.enqueueLocal(this, uri, name, values[which])
                }
                toast("เริ่มแปลงแล้ว · ไฟล์จะอยู่ในโฟลเดอร์ Music/YTMP3")
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private companion object { const val REQ_LOCAL = 41 }

    override fun onStart() {
        super.onStart()
        findViewById<TextView>(R.id.convertButton).text =
            if (Addons.isUnlocked(this, Addons.MP3_CONVERT)) "แปลงวีดีโอในเครื่องเป็น MP3" else "🔒 แปลงวีดีโอเป็น MP3 (ส่วนเสริม)"
        mini.start()
        Downloads.addListener(onDownloadsChanged)
        refresh()
    }

    override fun onStop() {
        mini.stop()
        Downloads.removeListener(onDownloadsChanged)
        super.onStop()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun refresh() {
        adapter.notifyDataSetChanged()
        emptyText.visibility = if (Downloads.jobs.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showVersion() {
        val ytdlp = Engine.version(this).let { if (it.startsWith("yt-dlp")) it else "yt-dlp $it" }
        footer.text = "แอป ${BuildConfig.VERSION_NAME}\n" +
            "$ytdlp (ตัวดึงวีดีโอ) · กด ⟳ มุมขวาบนเพื่ออัปเดต เมื่อโหลดคลิปไม่ได้"
    }

    private fun updateYtDlp() {
        if (!Engine.ready) return
        updateButton.isEnabled = false
        footer.text = "กำลังอัปเดต yt-dlp…"
        worker.execute {
            val result = runCatching { Engine.update(this) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                updateButton.isEnabled = true
                showVersion()
                toast(
                    when {
                        result.isFailure -> "อัปเดต yt-dlp ไม่สำเร็จ: ${result.exceptionOrNull()?.message}"
                        result.getOrNull() == true -> "อัปเดต yt-dlp เรียบร้อย"
                        else -> "yt-dlp (ตัวดึงวีดีโอ) เป็นเวอร์ชันล่าสุดแล้ว\nถ้าจะอัปเดตแอป กดปุ่ม “ตรวจสอบอัปเดตแอป”"
                    }
                )
            }
        }
    }

    private inner class JobAdapter : RecyclerView.Adapter<JobAdapter.Holder>() {

        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.thumb)
            val title: TextView = v.findViewById(R.id.title)
            val kindIcon: ImageView = v.findViewById(R.id.kindIcon)
            val label: TextView = v.findViewById(R.id.label)
            val progress: ProgressBar = v.findViewById(R.id.progress)
            val status: TextView = v.findViewById(R.id.status)
            val action: TextView = v.findViewById(R.id.action)
            val remove: View = v.findViewById(R.id.remove)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(layoutInflater.inflate(R.layout.item_download, parent, false))

        override fun getItemCount() = Downloads.jobs.size

        override fun onBindViewHolder(h: Holder, position: Int) {
            val job = Downloads.jobs.getOrNull(position) ?: return
            if (job.localUri != null) { h.thumb.tag = null; h.thumb.setImageResource(R.drawable.ic_music_neon) }
            else ImageLoader.load(h.thumb, job.video.thumbnail)
            h.title.text = job.video.title
            h.kindIcon.setImageResource(if (job.kind == Kind.AUDIO) R.drawable.ic_music_neon else R.drawable.ic_video_neon)
            h.label.text = job.label
            h.progress.visibility = if (job.active) View.VISIBLE else View.GONE
            h.progress.isIndeterminate = job.state == JobState.QUEUED || job.state == JobState.CONVERTING
            h.progress.progress = job.progress
            h.status.text = job.statusText()
            h.status.setTextColor(
                when (job.state) {
                    JobState.DONE -> 0xFF4ADE80.toInt()
                    JobState.FAILED -> 0xFFFF5370.toInt()
                    else -> 0xFFB0B0BC.toInt()
                }
            )
            val action = job.actionText()
            h.action.visibility = if (action == null) View.GONE else View.VISIBLE
            h.action.text = action
            h.action.setOnClickListener { runJobAction(job) }
            h.remove.visibility = if (job.active) View.GONE else View.VISIBLE
            h.remove.setOnClickListener { Downloads.remove(job) }
            h.itemView.setOnClickListener {
                if (job.localUri != null) { if (job.state == JobState.DONE) openJob(job) }
                else startActivity(Intent(this@DownloadsActivity, PlayerActivity::class.java).putVideo(job.video))
            }
            h.itemView.setOnLongClickListener {
                if (job.state == JobState.DONE) shareJob(job)
                true
            }
        }
    }
}

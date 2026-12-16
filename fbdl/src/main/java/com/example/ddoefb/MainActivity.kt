package com.example.ddoefb

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Download public Facebook videos: paste a link (or use Facebook's Share menu → this app), pick the
 * quality, and the file lands in Movies/FBDL (or Music/FBDL as MP3).
 */
class MainActivity : Activity() {

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var clipBanner: TextView
    private lateinit var resultBox: LinearLayout
    private lateinit var listBox: LinearLayout
    private lateinit var versionLabel: TextView
    private var info: Engine.Info? = null
    private var selected = 0                 // 0 = best, -1 = MP3, otherwise a picture height
    private var fetchSeq = 0
    private var clipDismissed: String? = null
    private val onDownloads: () -> Unit = { renderList() }

    private val BG = 0xFF0B1020.toInt()
    private val CARD = 0xFF141B30.toInt()
    private val BLUE = 0xFF2563EB.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(BG)
        build()
        Downloads.load(this)
        Engine.init(this) { if (!isDestroyed) showVersion() }   // warm up: the first start unpacks Python
        Updater.checkAndPrompt(this)
        if (savedInstanceState == null) handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        Downloads.addListener(onDownloads)
        renderList()
    }

    override fun onStop() {
        Downloads.removeListener(onDownloads)
        super.onStop()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) checkClipboard()
    }

    // ---- UI -------------------------------------------------------------------------------------

    private fun text(t: String, size: Float = 14f, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun button(label: String, primary: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 14f
        setTextColor(Color.WHITE)
        setTypeface(typeface, Typeface.BOLD)
        background = rounded(if (primary) BLUE else 0xFF26304A.toInt(), 12)
        setPadding(16.dp, 12.dp, 16.dp, 12.dp)
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = 8.dp; topMargin = 8.dp }
        setOnClickListener { onClick() }
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(CARD, 16, 0x22FFFFFF)
        setPadding(14.dp, 12.dp, 14.dp, 12.dp)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12.dp }
    }

    private fun build() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16.dp, 22.dp, 16.dp, 32.dp) }
        scroll = ScrollView(this).apply { addView(root); setBackgroundColor(BG) }
        setContentView(scroll)

        root.addView(text("ดาวน์โหลดเด้อ FB", 26f, bold = true))
        root.addView(text("ดาวน์โหลดวีดีโอ Facebook ที่เป็นสาธารณะ เป็นไฟล์ MP4 หรือ MP3\nวางลิงก์ หรือกดแชร์ใน Facebook แล้วเลือกแอปนี้", 13f, 0xFF9AA4BF.toInt()).apply { setPadding(0, 4.dp, 0, 14.dp) })

        clipBanner = text("", 13f, Color.WHITE, true).apply {
            background = rounded(0xFF1D3A8A.toInt(), 12)
            setPadding(14.dp, 12.dp, 14.dp, 12.dp)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10.dp }
        }
        root.addView(clipBanner)

        input = EditText(this).apply {
            hint = "วางลิงก์วีดีโอ Facebook"
            setHintTextColor(0x80FFFFFF.toInt())
            setTextColor(Color.WHITE)
            textSize = 14f
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_GO
            background = rounded(CARD, 12, 0x33FFFFFF)
            setPadding(14.dp, 12.dp, 14.dp, 12.dp)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnEditorActionListener { _, id, _ ->
                if (id == EditorInfo.IME_ACTION_GO) { fetch(text.toString()); true } else false
            }
        }
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(input)
            addView(button("วาง") { pasteFromClipboard() }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = 8.dp } })
        })
        root.addView(button("ตรวจสอบลิงก์", true) { fetch(input.text.toString()) }.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = 10.dp } })

        status = text("", 13f, 0xFF9AA4BF.toInt()).apply { setPadding(0, 10.dp, 0, 0) }
        root.addView(status)

        resultBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        root.addView(resultBox)

        root.addView(text("ไฟล์ที่ดาวน์โหลด", 18f, bold = true).apply { setPadding(0, 26.dp, 0, 0) })
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(listBox)

        root.addView(LinearLayout(this).apply {
            setPadding(0, 18.dp, 0, 0)
            addView(button("อัปเดตตัวดึงวีดีโอ") { updateEngine() })
            addView(button("ตรวจสอบอัปเดตแอป") { Updater.checkAndPrompt(this@MainActivity, manual = true) })
        })
        versionLabel = text("แอป ${BuildConfig.VERSION_NAME}", 11f, 0xFF6B7595.toInt()).apply { setPadding(0, 8.dp, 0, 0) }
        root.addView(versionLabel)
        root.addView(text("ดาวน์โหลดเฉพาะวีดีโอที่คุณมีสิทธิ์ใช้งาน ใช้เพื่อส่วนตัว และเคารพลิขสิทธิ์ของเจ้าของวีดีโอ", 11f, 0xFF6B7595.toInt()).apply { setPadding(0, 6.dp, 0, 0) })
    }

    private fun setStatus(t: String, error: Boolean) {
        status.text = t
        status.setTextColor(if (error) 0xFFFF6B7A.toInt() else 0xFF9AA4BF.toInt())
    }

    private fun showVersion() {
        worker.execute {
            val v = Engine.version(this)
            runOnUiThread { if (!isDestroyed) versionLabel.text = "แอป ${BuildConfig.VERSION_NAME} · yt-dlp $v" }
        }
    }

    // ---- link in, details out ---------------------------------------------------------------------

    private fun handleIntent(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        val t = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
        input.setText(t)
        fetch(t)
    }

    private fun pasteFromClipboard() {
        val t = clipboardText()
        if (t.isNullOrBlank()) { toast("ไม่มีข้อความในคลิปบอร์ด"); return }
        input.setText(t)
        fetch(t)
    }

    private fun clipboardText(): String? = runCatching {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
    }.getOrNull()

    /** A Facebook link was copied: offer to use it. */
    private fun checkClipboard() {
        val link = Engine.extractLink(clipboardText())
        if (link == null || link == clipDismissed || link == info?.url || link == Engine.extractLink(input.text.toString())) {
            clipBanner.visibility = View.GONE
            return
        }
        clipBanner.text = "พบลิงก์ Facebook ในคลิปบอร์ด — แตะเพื่อใช้"
        clipBanner.visibility = View.VISIBLE
        clipBanner.setOnClickListener {
            clipDismissed = link
            clipBanner.visibility = View.GONE
            input.setText(link)
            fetch(link)
        }
    }

    private fun fetch(raw: String) {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        val url = Engine.extractLink(raw)
        if (url == null) {
            setStatus("ไม่พบลิงก์ Facebook ในข้อความนี้\nวางลิงก์วีดีโอ เช่น facebook.com/watch/?v=… หรือ fb.watch/…", true)
            return
        }
        input.setText(url)
        info = null
        resultBox.visibility = View.GONE
        clipBanner.visibility = View.GONE
        setStatus("กำลังตรวจสอบวีดีโอ… (เปิดครั้งแรกอาจใช้เวลาเตรียมระบบสักครู่)", false)
        val seq = ++fetchSeq
        worker.execute {
            val ready = CountDownLatch(1)
            Engine.init(this) { ready.countDown() }
            ready.await(3, TimeUnit.MINUTES)
            var result: Result<Engine.Info> = if (!Engine.ready) Result.failure(FbException("เริ่มระบบไม่สำเร็จ ลองปิดแล้วเปิดแอปใหม่")) else {
                // The yt-dlp inside the app can be months old: update it once before the very first link.
                if (Engine.neverUpdated(this)) {
                    runOnUiThread { if (!isDestroyed && seq == fetchSeq) setStatus("กำลังอัปเดตตัวดึงวีดีโอ (ครั้งแรกครั้งเดียว) สักครู่…", false) }
                    runCatching { Engine.update(this) }
                }
                runCatching { Engine.info(url) }
            }
            // A failure that looks like "yt-dlp too old": update and try once more.
            val err = result.exceptionOrNull()
            if (err is FbException && Engine.looksOutdated(err.detail + " " + err.message) && Engine.canUpdateNow(this)) {
                runOnUiThread { if (!isDestroyed && seq == fetchSeq) setStatus("กำลังอัปเดตตัวดึงวีดีโอแล้วลองใหม่…", false) }
                if (runCatching { Engine.update(this) }.isSuccess) result = runCatching { Engine.info(url) }
            }
            runOnUiThread {
                if (isDestroyed || seq != fetchSeq) return@runOnUiThread
                result.onSuccess { showInfo(it) }.onFailure {
                    val detail = (it as? FbException)?.detail.orEmpty()
                    setStatus((it.message ?: "ดึงข้อมูลไม่สำเร็จ") + if (detail.isNotEmpty()) "\n\n(รายละเอียดทางเทคนิค: $detail)" else "", true)
                }
            }
        }
    }

    private fun showInfo(i: Engine.Info) {
        info = i
        selected = 0
        setStatus("", false)
        renderResult()
    }

    private fun renderResult() {
        val i = info ?: return
        resultBox.removeAllViews()
        val c = card()
        if (i.thumbnail.isNotEmpty()) {
            c.addView(ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(0xFF0B1020.toInt(), 12)
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(-1, 190.dp)
                Thumbs.load(this, i.thumbnail)
            })
        }
        c.addView(text(i.title, 16f, bold = true).apply { setPadding(0, 10.dp, 0, 0) })
        val meta = listOf(i.uploader, fmtDuration(i.durationSec)).filter { it.isNotBlank() }.joinToString(" · ")
        if (meta.isNotEmpty()) c.addView(text(meta, 12f, 0xFF9AA4BF.toInt()))

        c.addView(text("เลือกคุณภาพ", 12f, 0xFF9AA4BF.toInt()).apply { setPadding(0, 12.dp, 0, 0) })
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val options = buildList {
            add(0 to "ดีที่สุด")
            i.heights.take(4).forEach { add(it to "${it}p") }
            add(-1 to "MP3 เสียงอย่างเดียว")
        }
        for ((value, label) in options) {
            chips.addView(TextView(this).apply {
                text = label; textSize = 13f; gravity = Gravity.CENTER
                setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
                background = rounded(if (value == selected) BLUE else 0xFF26304A.toInt(), 18)
                setPadding(16.dp, 9.dp, 16.dp, 9.dp)
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = 8.dp; topMargin = 6.dp }
                setOnClickListener { selected = value; renderResult() }
            })
        }
        c.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        c.addView(button("ดาวน์โหลด", true) { startDownload() }.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = 14.dp } })
        resultBox.addView(c)
        resultBox.visibility = View.VISIBLE
    }

    private fun startDownload() {
        val i = info ?: return
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 71)
        val audio = selected == -1
        Downloads.enqueue(this, i, if (audio) Kind.AUDIO else Kind.VIDEO, if (audio) 0 else selected)
        toast("เริ่มดาวน์โหลดแล้ว")
        main.postDelayed({ if (!isDestroyed) scroll.smoothScrollTo(0, listBox.top) }, 200)
    }

    // ---- downloads list ------------------------------------------------------------------------------

    private fun renderList() {
        if (!this::listBox.isInitialized) return
        listBox.removeAllViews()
        if (Downloads.jobs.isEmpty()) {
            listBox.addView(text("ยังไม่มีไฟล์ที่ดาวน์โหลด", 13f, 0xFF6B7595.toInt()).apply { setPadding(0, 10.dp, 0, 0) })
            return
        }
        for (job in Downloads.jobs) {
            val c = card()
            c.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(ImageView(this@MainActivity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = rounded(0xFF0B1020.toInt(), 8)
                    clipToOutline = true
                    layoutParams = LinearLayout.LayoutParams(84.dp, 52.dp).apply { marginEnd = 12.dp }
                    Thumbs.load(this, job.thumb)
                })
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    addView(text(job.title, 14f, bold = true).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
                    addView(text(statusText(job), 12f, statusColor(job)))
                })
            })
            if (job.active) c.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                isIndeterminate = job.state != State.DOWNLOADING
                progress = job.progress
                layoutParams = LinearLayout.LayoutParams(-1, 6.dp).apply { topMargin = 8.dp }
            })
            c.addView(LinearLayout(this).apply {
                when (job.state) {
                    State.DONE -> {
                        addView(button("เปิด", true) { openFile(job) })
                        addView(button("แชร์") { shareFile(job) })
                        addView(button("ลบ") { confirmRemove(job) })
                    }
                    State.FAILED, State.CANCELED -> {
                        addView(button("ลองใหม่", true) {
                            Downloads.remove(this@MainActivity, job)
                            Downloads.enqueue(this@MainActivity, Engine.Info(job.url, job.title, "", 0, job.thumb, emptyList()), job.kind, job.height)
                        })
                        addView(button("ลบ") { Downloads.remove(this@MainActivity, job) })
                    }
                    else -> addView(button("ยกเลิก") { Downloads.cancel(job) })
                }
            })
            listBox.addView(c)
        }
    }

    private fun statusText(j: Job) = when (j.state) {
        State.QUEUED -> "รอคิว…"
        State.DOWNLOADING -> j.message.ifEmpty { "กำลังดาวน์โหลด ${j.progress}%" }
        State.CONVERTING -> j.message.ifEmpty { "กำลังประมวลผล…" }
        State.DONE -> "เสร็จแล้ว · ${j.label} · ${if (j.kind == Kind.AUDIO) "Music" else "Movies"}/${DownloadService.FOLDER}"
        State.FAILED -> "ไม่สำเร็จ: ${j.message}"
        State.CANCELED -> "ยกเลิกแล้ว"
    }

    private fun statusColor(j: Job) = when (j.state) {
        State.DONE -> 0xFF4ADE80.toInt()
        State.FAILED -> 0xFFFF6B7A.toInt()
        else -> 0xFF9AA4BF.toInt()
    }

    private fun openFile(job: Job) {
        val uri = job.result ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, job.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            toast("เปิดไฟล์ไม่ได้ (ไฟล์อาจถูกลบหรือไม่มีแอปเล่น)")
        }
    }

    private fun shareFile(job: Job) {
        val uri = job.result ?: return
        startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType(job.mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            "แชร์ไฟล์"
        ))
    }

    private fun confirmRemove(job: Job) {
        AlertDialog.Builder(this).setTitle("ลบ ${job.title}?")
            .setPositiveButton("ลบไฟล์ด้วย") { _, _ ->
                job.result?.let { runCatching { contentResolver.delete(it, null, null) } }
                Downloads.remove(this, job)
            }
            .setNeutralButton("เอาออกจากรายการ") { _, _ -> Downloads.remove(this, job) }
            .setNegativeButton("ยกเลิก", null).show()
    }

    private fun updateEngine() {
        toast("กำลังอัปเดตตัวดึงวีดีโอ…")
        worker.execute {
            val ready = CountDownLatch(1)
            Engine.init(this) { ready.countDown() }
            ready.await(3, TimeUnit.MINUTES)
            val r = if (Engine.ready) runCatching { Engine.update(this) } else Result.failure(IllegalStateException("เริ่มระบบไม่สำเร็จ"))
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                showVersion()
                toast(when {
                    r.isFailure -> "อัปเดตไม่สำเร็จ: ${r.exceptionOrNull()?.message}"
                    r.getOrNull() == true -> "อัปเดตเรียบร้อย"
                    else -> "เป็นเวอร์ชันล่าสุดแล้ว"
                })
            }
        }
    }
}

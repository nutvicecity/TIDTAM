package com.example.ytmp3

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

/** Search screen: YouTube search (or a pasted link) → results → player / download. */
class MainActivity : Activity() {

    private val searchPool = Executors.newSingleThreadExecutor()
    private var searchSeq = 0
    private var searchProcess: String? = null

    private lateinit var input: EditText
    private lateinit var suggestPanel: View
    private lateinit var suggestList: LinearLayout
    private lateinit var clearButton: ImageButton
    private lateinit var loading: ProgressBar
    private lateinit var emptyView: View
    private lateinit var emptyText: TextView
    private lateinit var badge: TextView
    private val adapter = VideoAdapter()

    private val onDownloadsChanged: () -> Unit = { updateBadge() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Guest app: locked until activated with an invite link.
        if (!License.isValid(this)) {
            startActivity(Intent(this, ActivationActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_main)
        mini = MiniPlayer(this)
        applyTechBackground()

        input = findViewById(R.id.searchInput)
        clearButton = findViewById(R.id.clearButton)
        loading = findViewById(R.id.loading)
        emptyView = findViewById(R.id.emptyView)
        emptyText = findViewById(R.id.emptyText)
        badge = findViewById(R.id.downloadsBadge)
        findViewById<TextView>(R.id.appTitle).neonText()

        findViewById<RecyclerView>(R.id.results).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }

        input.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || enter) {
                search(); true
            } else false
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                clearButton.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                // Search box emptied: back to the home feed.
                if (s.isNullOrEmpty() && !inFeed && !suppressTextEvents) showFeed()
                if (!suppressTextEvents && input.hasFocus()) refreshSuggestions()
            }
        })
        clearButton.setOnClickListener { input.setText(""); input.requestFocus(); showKeyboard() }
        findViewById<View>(R.id.pasteButton).setOnClickListener { paste() }
        findViewById<View>(R.id.localButton).setOnClickListener {
            startActivity(Intent(this, LocalMusicActivity::class.java))
        }
        findViewById<View>(R.id.playlistsButton).setOnClickListener {
            startActivity(Intent(this, PlaylistsActivity::class.java))
        }
        findViewById<View>(R.id.accountButton).setOnClickListener {
            startActivity(Intent(this, AccountActivity::class.java))
        }
        suggestPanel = findViewById(R.id.suggestPanel)
        suggestList = findViewById(R.id.suggestList)
        input.setOnFocusChangeListener { _, focused -> if (focused) refreshSuggestions() else hideSuggestions() }
        input.setOnClickListener { refreshSuggestions() }
        // Pull the account's history from the server (merge) once per start.
        if (Accounts.loggedIn(this)) Thread { SearchHistory.sync(applicationContext) }.start()
        if (BuildConfig.REQUIRE_LICENSE) checkRevoked()
        Updater.checkAndPrompt(this)
        // Restore / refresh add-on unlocks for this device.
        Thread { Addons.sync(applicationContext) }.start()
        findViewById<View>(R.id.downloadsButton).setOnClickListener {
            startActivity(Intent(this, DownloadsActivity::class.java))
        }

        emptyText.text = "กำลังเตรียมระบบ…"
        initFeed()
        Engine.init(this) { error ->
            if (isDestroyed) return@init
            if (error != null) {
                emptyText.text = "เริ่มระบบไม่สำเร็จ: ${error.message}"
            } else {
                emptyText.text = getString(R.string.empty_hint)
                // Text typed or shared before the engine was ready.
                if (input.text.isNotBlank()) search()
            }
        }
        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    private lateinit var mini: MiniPlayer

    override fun onStart() {
        super.onStart()
        mini.start()
        Downloads.addListener(onDownloadsChanged)
        updateBadge()
    }

    override fun onResume() {
        super.onResume()
        mini.refreshSurface()
    }

    override fun onStop() {
        mini.stop()
        Downloads.removeListener(onDownloadsChanged)
        super.onStop()
    }

    override fun onDestroy() {
        searchProcess?.let { Engine.cancel(it) }
        searchPool.shutdownNow()
        super.onDestroy()
    }

    /** Guest app: lock again if the owner revoked this device's invite (ignored when offline). */
    private fun checkRevoked() {
        Thread {
            if (!License.stillValidOnline(this)) runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                License.clear(this)
                toast("สิทธิ์การใช้งานถูกยกเลิก")
                startActivity(Intent(this, ActivationActivity::class.java))
                finish()
            }
        }.start()
    }

    /** "Share" from the YouTube app goes straight to the player. */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val url = Engine.extractUrl(intent.getStringExtra(Intent.EXTRA_TEXT) ?: return) ?: return
        startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_URL, url))
    }

    private fun paste() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrBlank()) {
            toast("คลิปบอร์ดว่าง")
            return
        }
        input.setText(Engine.extractUrl(text) ?: text.trim())
        input.setSelection(input.text.length)
        search()
    }

    private var lastQuery = ""

    // ---- home feed (videos shown when nothing is searched) --------------------------------

    private val categories = listOf(
        "มาแรง" to "เพลงไทยฮิต ล่าสุด",
        "ลูกทุ่ง" to "เพลงลูกทุ่ง ฮิต",
        "คาราโอเกะ" to "คาราโอเกะ GMM Karaoke",
        "สตริง" to "เพลงสตริง ฮิต ย้อนหลัง",
        "ฟังสบาย" to "เพลงฟังสบาย ทำงาน",
        "อีสาน" to "เพลงอีสาน หมอลำ ฮิต",
        "เพลงเก่า" to "เพลงเก่า ยุค 90 ไทย",
        "คอนเสิร์ต" to "คอนเสิร์ต ไทย แสดงสด",
        "สากล" to "top hits english songs",
    )
    private var feedIndex = 0
    private var feedSeq = 0
    private var inFeed = true
    private var suppressTextEvents = false

    private fun initFeed() {
        feedIndex = getSharedPreferences("feed", Context.MODE_PRIVATE).getInt("index", 0).coerceIn(categories.indices)
        val box = findViewById<android.widget.LinearLayout>(R.id.chips)
        categories.forEachIndexed { i, (label, _) ->
            box.addView(TextView(this).apply {
                text = label
                gravity = android.view.Gravity.CENTER
                textSize = 14f
                setTextColor(0xFFFFFFFF.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(18.dp, 0, 18.dp, 0)
                setOnClickListener { selectChip(i) }
            }, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 38.dp)
                .apply { marginEnd = 8.dp })
        }
        showFeed()
    }

    private fun styleChips() {
        val box = findViewById<android.widget.LinearLayout>(R.id.chips)
        for (i in 0 until box.childCount) {
            box.getChildAt(i).setBackgroundResource(if (inFeed && i == feedIndex) R.drawable.bg_chip_on else R.drawable.bg_chip)
        }
    }

    private fun selectChip(i: Int) {
        feedIndex = i
        getSharedPreferences("feed", Context.MODE_PRIVATE).edit().putInt("index", i).apply()
        suppressTextEvents = true
        input.setText("")
        suppressTextEvents = false
        hideKeyboard()
        showFeed()
    }

    /** Shows the current category's videos: cached ones at once, fresh ones when they arrive. */
    private fun showFeed() {
        inFeed = true
        styleChips()
        searchSeq++ // ignore a search still running
        searchProcess?.let { Engine.cancel(it) }
        searchProcess = null
        val key = "c$feedIndex"
        val cached = FeedCache.load(this, key)
        emptyView.visibility = View.GONE
        if (cached.isNotEmpty()) { adapter.submit(cached); loading.visibility = View.GONE }
        else { adapter.submit(emptyList()); loading.visibility = View.VISIBLE }
        findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.results).scrollToPosition(0)

        val seq = ++feedSeq
        val query = categories[feedIndex].second
        searchPool.execute {
            // NewPipe works before yt-dlp is ready; yt-dlp is the fallback.
            val fast = runCatching { FastExtractor.search(query) }.getOrNull()
            val result = fast?.takeIf { it.isNotEmpty() }
                ?: if (Engine.ready) runCatching { Engine.search(query, "feed-$seq") }.getOrNull() else null
            runOnUiThread {
                if (isDestroyed || !inFeed || seq != feedSeq) return@runOnUiThread
                loading.visibility = View.GONE
                if (!result.isNullOrEmpty()) {
                    FeedCache.save(this, key, result)
                    adapter.submit(result)
                } else if (cached.isEmpty()) {
                    emptyView.visibility = View.VISIBLE
                    emptyText.text = "โหลดคลิปไม่สำเร็จ ตรวจสอบอินเทอร์เน็ต\nแล้วแตะหมวดด้านบนเพื่อลองใหม่"
                }
            }
        }
    }

    private fun search() {
        val query = input.text.toString().trim()
        lastQuery = query
        if (query.isEmpty()) { if (!inFeed) showFeed(); return }
        inFeed = false
        styleChips()
        hideSuggestions()
        hideKeyboard()
        if (!Engine.ready) {
            emptyText.text = "กำลังเตรียมระบบ… จะค้นหาให้เมื่อพร้อม"
            return
        }
        // Remember keywords (not pasted links) so the most repeated ones rank first next time.
        if (Engine.extractUrl(query) == null) SearchHistory.record(applicationContext, query)
        searchProcess?.let { Engine.cancel(it) }
        val seq = ++searchSeq
        val pid = "search-$seq"
        searchProcess = pid
        adapter.submit(emptyList())
        emptyView.visibility = View.GONE
        loading.visibility = View.VISIBLE

        searchPool.execute {
            // Fast path: NewPipe Extractor; fall back to yt-dlp if it fails or finds nothing.
            val fast = runCatching {
                val url = Engine.extractUrl(query)
                if (url != null) listOfNotNull(FastExtractor.info(url)) else FastExtractor.search(query)
            }.getOrNull()
            val result = if (!fast.isNullOrEmpty()) Result.success(fast)
            else runCatching { Engine.search(query, pid) }
            runOnUiThread {
                if (isDestroyed || seq != searchSeq) return@runOnUiThread
                searchProcess = null
                loading.visibility = View.GONE
                val videos = result.getOrNull()
                if (videos.isNullOrEmpty()) {
                    emptyView.visibility = View.VISIBLE
                    emptyText.text = if (result.isFailure) {
                        "ค้นหาไม่สำเร็จ ตรวจสอบอินเทอร์เน็ต\nหรืออัปเดต yt-dlp ในหน้าดาวน์โหลด"
                    } else "ไม่พบผลลัพธ์"
                } else {
                    adapter.submit(videos)
                }
            }
        }
    }

    private fun hideSuggestions() { suggestPanel.visibility = View.GONE }

    private fun refreshSuggestions() {
        val typed = input.text.toString()
        if (Engine.extractUrl(typed.trim()) != null) { hideSuggestions(); return }
        val items = SearchHistory.suggestions(this, typed)
        suggestList.removeAllViews()
        if (items.isEmpty()) { hideSuggestions(); return }
        val head = LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(16.dp, 8.dp, 8.dp, 4.dp)
        }
        head.addView(TextView(this).apply {
            text = if (typed.isBlank()) "ค้นหาบ่อย / ล่าสุด" else "จากประวัติการค้นหา"
            setTextColor(0xFF9A9AA6.toInt()); textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        head.addView(TextView(this).apply {
            text = "ล้างทั้งหมด"; setTextColor(0xFFFF8A65.toInt()); textSize = 12f; setPadding(12.dp, 8.dp, 12.dp, 8.dp)
            setOnClickListener { SearchHistory.clear(this@MainActivity); hideSuggestions() }
        })
        suggestList.addView(head)
        for (item in items) {
            val row = LinearLayout(this).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(16.dp, 0, 4.dp, 0)
                setOnClickListener {
                    suppressTextEvents = true
                    input.setText(item.q); input.setSelection(input.text.length)
                    suppressTextEvents = false
                    search()
                }
            }
            row.addView(TextView(this).apply {
                text = item.q; setTextColor(0xFFFFFFFF.toInt()); textSize = 15f; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, 12.dp, 8.dp, 12.dp)
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            if (item.n > 1) row.addView(TextView(this).apply {
                text = "${item.n}×"; setTextColor(0xFF9A9AA6.toInt()); textSize = 12f
            })
            row.addView(TextView(this).apply {
                text = "✕"; setTextColor(0xFF9A9AA6.toInt()); textSize = 15f; setPadding(14.dp, 12.dp, 14.dp, 12.dp)
                setOnClickListener { SearchHistory.remove(this@MainActivity, item.q); refreshSuggestions() }
            })
            suggestList.addView(row)
        }
        suggestPanel.visibility = View.VISIBLE
    }

    private fun updateBadge() {
        val n = Downloads.activeCount
        badge.visibility = if (n > 0) View.VISIBLE else View.GONE
        badge.text = n.toString()
    }

    private fun hideKeyboard() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
    }

    private fun showKeyboard() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
    }

    private inner class VideoAdapter : RecyclerView.Adapter<VideoAdapter.Holder>() {
        private var items: List<Video> = emptyList()

        fun submit(list: List<Video>) {
            items = list
            notifyDataSetChanged()
        }

        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.thumb)
            val duration: TextView = v.findViewById(R.id.duration)
            val title: TextView = v.findViewById(R.id.title)
            val meta: TextView = v.findViewById(R.id.meta)
            val download: View = v.findViewById(R.id.download)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(layoutInflater.inflate(R.layout.item_video, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: Holder, position: Int) {
            val video = items[position]
            ImageLoader.load(h.thumb, video.thumbnail)
            h.duration.text = formatDuration(video.durationSec)
            h.duration.visibility = if (video.durationSec > 0) View.VISIBLE else View.GONE
            h.title.text = video.title
            h.meta.text = listOf(video.channel, formatViews(video.views))
                .filter { it.isNotEmpty() }.joinToString("\n")
            h.itemView.setOnClickListener {
                // Like YouTube: play this video, then continue with YouTube's recommendations
                // for it (autoplay), not with the other search results.
                PlayQueue.set(listOf(video), 0, "")
                startActivity(Intent(this@MainActivity, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_QUEUE, true))
            }
            h.download.setOnClickListener { showDownloadSheet(video) }
            h.itemView.setOnLongClickListener { showAddToPlaylist(video); true }
        }
    }
}

package com.example.ytmp3

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.PopupMenu
import android.widget.SeekBar
import android.media.AudioManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Executors

/**
 * Watch the current video of the play queue, see what's up next, control shuffle / repeat /
 * autoplay, add to a playlist and download. Playback itself lives in [PlaybackService].
 */
@OptIn(UnstableApi::class)
class PlayerActivity : Activity() {

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var service: PlaybackService? = null
    /** Intent waiting for the service connection. */
    private var pendingIntent: Intent? = null
    private var shownVideoId: String? = null

    // Branded build: logo slides across the video after every 45 s of playback.
    private lateinit var brandTicker: ImageView
    private var playedSeconds = 0
    private val tickerTick = object : Runnable {
        override fun run() {
            if (PlaybackService.exoPlayer?.isPlaying == true && ++playedSeconds >= TICKER_EVERY_S) {
                playedSeconds = 0
                runTicker()
            }
            main.postDelayed(this, 1000)
        }
    }

    private val playerListener = object : Player.Listener {
        // Keep the screen on while a video is playing (not while paused).
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            playerView.keepScreenOn = isPlaying
            updatePlayPause()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = updatePlayPause()

        override fun onPlaybackStateChanged(state: Int) {
            render()
            // Give the player a fresh surface the first time each video is ready (what the
            // mini player does when it takes over, which made a black video appear).
            val id = PlaybackService.currentVideo?.id
            if (state == Player.STATE_READY && started && id != null && id != surfaceRefreshedFor) {
                surfaceRefreshedFor = id
                playerView.player = null
                playerView.player = PlaybackService.uiPlayer
            }
        }
    }

    private var surfaceRefreshedFor: String? = null

    private val serviceListener: () -> Unit = { main.post { if (!isDestroyed) render() } }
    private val onDownloadsChanged: () -> Unit = { showJob() }

    private lateinit var playerFrame: View
    private lateinit var playerView: PlayerView
    private lateinit var poster: ImageView
    private lateinit var playerLoading: ProgressBar
    private lateinit var playerError: TextView
    private lateinit var titleView: TextView
    private lateinit var metaView: TextView
    private lateinit var jobCard: View
    private lateinit var jobLabel: TextView
    private lateinit var jobAction: TextView
    private lateinit var jobProgress: ProgressBar
    private lateinit var jobStatus: TextView
    private lateinit var queueTitle: TextView
    private lateinit var queueModes: TextView
    private lateinit var queueList: LinearLayout
    private lateinit var shuffleButton: ImageButton
    private lateinit var repeatButton: ImageButton
    private lateinit var autoplayButton: ImageButton

    private val video get() = PlaybackService.currentVideo

    private var th: PlayerTheme = PlayerTheme.METAL
    private lateinit var seek: SeekBar
    private lateinit var volSeek: SeekBar
    private lateinit var audio: AudioManager
    private var dragging = false

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    /** Progress bar, time and volume follow the player twice a second. */
    private val uiTick = object : Runnable {
        override fun run() {
            val p = PlaybackService.exoPlayer
            if (p != null && !dragging) {
                val dur = p.duration
                val pos = p.currentPosition
                if (dur > 0) {
                    seek.isEnabled = true
                    seek.max = 1000
                    seek.progress = (pos * 1000 / dur).toInt().coerceIn(0, 1000)
                    findViewById<TextView>(R.id.timeTotal).text = fmt(dur)
                } else { seek.isEnabled = false; seek.progress = 0; findViewById<TextView>(R.id.timeTotal).text = "--:--" }
                findViewById<TextView>(R.id.timeNow).text = fmt(pos)
            }
            volSeek.max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            volSeek.progress = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            main.postDelayed(this, 500)
        }
    }

    private val roundButtons = intArrayOf(R.id.menuBtn, R.id.infoBtn, R.id.fullBtn, R.id.prevButton, R.id.nextButton,
        R.id.queueOpen, R.id.settingsOpen, R.id.shuffleButton, R.id.repeatButton, R.id.panelClose)

    /** Paints the whole player screen with the chosen theme. */
    private fun applyTheme() {
        th = PlayerTheme.current(this)
        val landscape = isLandscape()
        findViewById<View>(R.id.playerRoot).background = th.root()
        findViewById<View>(R.id.topBar).background = th.banner()
        findViewById<TextView>(R.id.screenTitle).setTextColor(th.bannerText)
        findViewById<ImageButton>(R.id.backButton).imageTintList = android.content.res.ColorStateList.valueOf(th.bannerText)
        findViewById<ImageButton>(R.id.downloadsButton).imageTintList = android.content.res.ColorStateList.valueOf(th.accent)
        window.statusBarColor = th.bannerTop
        if (!landscape) {
            findViewById<View>(R.id.bezel).background = th.bezel()
            playerFrame.background = th.screen()
        }
        findViewById<View>(R.id.tapeLabel).background = th.label()
        findViewById<View>(R.id.labelTab).background = th.labelTabBg()
        findViewById<TextView>(R.id.labelTab).setTextColor(th.labelTabText)
        findViewById<TextView>(R.id.labelText).setTextColor(th.labelText)
        for (sb in listOf(seek, volSeek)) { sb.progressDrawable = th.seekTrack(); sb.thumb = th.thumb() }
        findViewById<TextView>(R.id.timeNow).setTextColor(th.accent)
        findViewById<TextView>(R.id.timeTotal).setTextColor(th.timeTotal)
        titleView.setTextColor(th.title)
        metaView.setTextColor(th.meta)
        findViewById<View>(R.id.thumbArt).background = th.label()
        for (id in roundButtons) findViewById<ImageButton>(id).apply {
            background = th.roundBtn()
            imageTintList = android.content.res.ColorStateList.valueOf(th.btnTint)
        }
        findViewById<ImageButton>(R.id.playPauseButton).apply {
            background = th.play()
            imageTintList = android.content.res.ColorStateList.valueOf(if (th.playFilled) th.playIcon else th.accent)
        }
        findViewById<View>(R.id.dockBg).background = th.dock()
        for (id in intArrayOf(R.id.chipSpeed, R.id.chipKey, R.id.chipEq, R.id.chipListen)) findViewById<TextView>(id).apply {
            background = th.chip(); setTextColor(th.chipText)
        }
        findViewById<ImageView>(R.id.volIcon).imageTintList = android.content.res.ColorStateList.valueOf(th.meta)
        findViewById<View>(R.id.panel).background = th.panel()
        buildThemeRow()
        render()
    }

    /** Row of theme buttons in the free area under the song title. */
    private fun buildThemeRow() {
        val slot = findViewById<LinearLayout>(R.id.themeSlot)
        slot.removeAllViews()
        slot.addView(TextView(this).apply {
            text = "ธีม"; textSize = 11f; letterSpacing = 0.15f; setTextColor(th.timeTotal)
            gravity = Gravity.CENTER; setPadding(0, 0, 0, 6.dp)
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        for (t in PlayerTheme.all) {
            val sel = t.id == th.id
            row.addView(TextView(this).apply {
                text = t.name; textSize = 13f; typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(t.btnTint); gravity = Gravity.CENTER
                setPadding(14.dp, 9.dp, 14.dp, 9.dp)
                background = t.themeChip(sel)
                setOnClickListener { if (t.id != th.id) { PlayerTheme.save(this@PlayerActivity, t); applyTheme() } }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = 4.dp; marginEnd = 4.dp })
        }
        slot.addView(row)
    }

    private fun showPanel(on: Boolean, toQueue: Boolean = false) {
        findViewById<View>(R.id.panel).visibility = if (on) View.VISIBLE else View.GONE
        findViewById<View>(R.id.details).visibility = if (on) View.GONE else View.VISIBLE
        if (on) findViewById<View>(R.id.panel).post {
            val sv = findViewById<android.widget.ScrollView>(R.id.panel)
            if (toQueue) sv.scrollTo(0, findViewById<View>(R.id.queueCard).top) else sv.scrollTo(0, 0)
        }
    }

    /** Cover picture inside a local audio file (ID3 tag), if it has one. */
    private fun loadEmbeddedArt(v: Video) {
        val id = v.id
        worker.execute {
            val bmp = runCatching {
                val r = android.media.MediaMetadataRetriever()
                try {
                    r.setDataSource(this, android.net.Uri.parse(v.localUri))
                    r.embeddedPicture?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
                } finally { r.release() }
            }.getOrNull() ?: return@execute
            runOnUiThread {
                if (isDestroyed || shownVideoId != id) return@runOnUiThread
                poster.setImageBitmap(bmp)
                findViewById<ImageView>(R.id.thumbArt).setImageBitmap(bmp)
            }
        }
    }

    private fun showInfo() {
        val v = video ?: return
        val stats = if (PlaybackService.exoPlayer != null) PlaybackService.statsText(this) else ""
        android.app.AlertDialog.Builder(this).setTitle(v.title)
            .setMessage(v.metaLine() + (if (stats.isNotEmpty() && !BuildConfig.BRANDED) "\n\n$stats" else ""))
            .setPositiveButton("ปิด", null).show()
    }

    private fun showMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        if (video?.localUri == null) {
            m.menu.add(0, 1, 0, "ดาวน์โหลดเสียง MP3")
            m.menu.add(0, 2, 1, "ดาวน์โหลดวีดีโอ MP4")
            m.menu.add(0, 3, 2, "เพิ่มลง Playlist")
        }
        m.menu.add(0, 4, 3, "รายการดาวน์โหลด")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> video?.let { v -> showDownloadSheet(v, Kind.AUDIO) }
                2 -> video?.let { v -> showDownloadSheet(v, Kind.VIDEO) }
                3 -> video?.let { v -> showAddToPlaylist(v) }
                4 -> startActivity(Intent(this, DownloadsActivity::class.java))
            }
            true
        }
        m.show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        PlayQueue.load(this)
        openScreens++

        findViewById<View>(R.id.playerRoot).setBackgroundResource(R.drawable.bg_app_metal)
        playerFrame = findViewById(R.id.playerFrame)
        playerView = findViewById(R.id.playerView)
        poster = findViewById(R.id.poster)
        playerLoading = findViewById(R.id.playerLoading)
        playerError = findViewById(R.id.playerError)
        titleView = findViewById(R.id.title)
        metaView = findViewById(R.id.meta)
        jobCard = findViewById(R.id.jobCard)
        jobLabel = findViewById(R.id.jobLabel)
        jobAction = findViewById(R.id.jobAction)
        jobProgress = findViewById(R.id.jobProgress)
        jobStatus = findViewById(R.id.jobStatus)
        brandTicker = findViewById(R.id.brandTicker)
        queueTitle = findViewById(R.id.queueTitle)
        queueModes = findViewById(R.id.queueModes)
        queueList = findViewById(R.id.queueList)
        shuffleButton = findViewById(R.id.shuffleButton)
        repeatButton = findViewById(R.id.repeatButton)
        autoplayButton = findViewById(R.id.autoplayButton)
        transparentNavigationBar()

        audio = getSystemService(AUDIO_SERVICE) as AudioManager
        seek = findViewById(R.id.seek)
        volSeek = findViewById(R.id.volSeek)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, user: Boolean) {
                if (user) findViewById<TextView>(R.id.timeNow).text = fmt((PlaybackService.exoPlayer?.duration ?: 0).coerceAtLeast(0) * p / 1000)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { dragging = true }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                val e = PlaybackService.exoPlayer
                if (e != null && e.duration > 0) e.seekTo(e.duration * (sb?.progress ?: 0) / 1000)
                dragging = false
            }
        })
        volSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, user: Boolean) { if (user) audio.setStreamVolume(AudioManager.STREAM_MUSIC, p, 0) }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        findViewById<View>(R.id.menuBtn).setOnClickListener { showMenu(it) }
        findViewById<View>(R.id.infoBtn).setOnClickListener { showInfo() }
        findViewById<View>(R.id.fullBtn).setOnClickListener { toggleFullscreen() }
        findViewById<View>(R.id.queueOpen).setOnClickListener { showPanel(true, toQueue = true) }
        findViewById<View>(R.id.settingsOpen).setOnClickListener { showPanel(true) }
        findViewById<View>(R.id.panelClose).setOnClickListener { showPanel(false) }
        findViewById<View>(R.id.chipSpeed).setOnClickListener { showPanel(true) }
        findViewById<View>(R.id.chipKey).setOnClickListener { showPanel(true) }
        findViewById<View>(R.id.chipEq).setOnClickListener { Eq.show(this) }
        findViewById<View>(R.id.chipListen).setOnClickListener { findViewById<View>(R.id.audioBtn).performClick() }

        findViewById<View>(R.id.backButton).setOnClickListener { minimize() }
        findViewById<View>(R.id.downloadsButton).setOnClickListener {
            startActivity(Intent(this, DownloadsActivity::class.java))
        }
        findViewById<View>(R.id.mp3Button).setOnClickListener { video?.let { showDownloadSheet(it, Kind.AUDIO) } }
        findViewById<View>(R.id.videoButton).setOnClickListener { video?.let { showDownloadSheet(it, Kind.VIDEO) } }
        findViewById<View>(R.id.addToPlaylistButton).setOnClickListener { video?.let { showAddToPlaylist(it) } }
        jobAction.setOnClickListener { video?.let { Downloads.latestFor(it.id) }?.let { runJobAction(it) } }
        shuffleButton.setOnClickListener { PlayQueue.toggleShuffle(this); service?.queueChanged(); render() }
        repeatButton.setOnClickListener { PlayQueue.cycleRepeat(this); service?.queueChanged(); render() }
        autoplayButton.setOnClickListener {
            PlayQueue.toggleAutoplay(this)
            toast(if (PlayQueue.autoplay) "เล่นคลิปที่เกี่ยวข้องต่ออัตโนมัติ: เปิด" else "เล่นคลิปที่เกี่ยวข้องต่ออัตโนมัติ: ปิด")
            service?.queueChanged(); render()
        }

        findViewById<View>(R.id.prevButton).setOnClickListener { service?.skipPrevious() }
        findViewById<View>(R.id.nextButton).setOnClickListener { service?.skipNext() }
        findViewById<View>(R.id.playPauseButton).setOnClickListener {
            val p = PlaybackService.exoPlayer ?: return@setOnClickListener
            if (p.playbackState == Player.STATE_ENDED) { p.seekTo(0); p.play() }
            else p.playWhenReady = !p.playWhenReady
        }
        findViewById<View>(R.id.keyDown).setOnClickListener { service?.setKey(PlaybackService.key - 1) }
        findViewById<View>(R.id.keyUp).setOnClickListener { service?.setKey(PlaybackService.key + 1) }
        findViewById<View>(R.id.keyReset).setOnClickListener { service?.setKey(0) }
        findViewById<View>(R.id.speedDown).setOnClickListener { service?.setSpeed(PlaybackService.speedTenths - 1) }
        findViewById<View>(R.id.speedUp).setOnClickListener { service?.setSpeed(PlaybackService.speedTenths + 1) }
        findViewById<View>(R.id.speedReset).setOnClickListener { service?.setSpeed(10) }
        findViewById<View>(R.id.qualityBtn).setOnClickListener {
            StreamPrefs.setQuality(this, StreamPrefs.next(this))
            toast("ภาพ ${StreamPrefs.label(this)} · กำลังสลับ…")
            if (!StreamPrefs.audioOnly(this)) service?.reloadCurrent()
            render()
        }
        findViewById<View>(R.id.eqBtn).setOnClickListener { Eq.show(this) }
        findViewById<View>(R.id.audioBtn).setOnClickListener {
            val on = !StreamPrefs.audioOnly(this)
            StreamPrefs.setAudioOnly(this, on)
            toast(if (on) "โหมดฟังเพลง: โหลดเฉพาะเสียง ประหยัดเน็ต" else "กลับมาแสดงภาพ")
            service?.reloadCurrent()
            render()
        }

        // Previous / next also inside the video controls (incl. fullscreen).
        playerView.setShowPreviousButton(true)
        playerView.setShowNextButton(true)

        // Fullscreen button in the player controls (works even with auto-rotate off).
        playerView.setFullscreenButtonClickListener { toggleFullscreen() }
        applyOrientation(resources.configuration)
        applyTheme()
        pendingIntent = intent
        connectPlayer()
        render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (service != null) handleIntent(intent) else pendingIntent = intent
    }

    /** Binds to [PlaybackService] (starting it if needed) and attaches its player to the view. */
    private fun connectPlayer() {
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            if (isDestroyed) return@addListener
            val svc = PlaybackService.instance
            if (runCatching { future.get() }.isFailure || svc == null) {
                showPlayerError("เปิดตัวเล่นไม่สำเร็จ")
                return@addListener
            }
            service = svc
            playerView.player = PlaybackService.uiPlayer
            started.takeIf { it }?.let { setVideoTrackEnabled(true) }
            PlaybackService.exoPlayer?.addListener(playerListener)
            PlaybackService.addListener(serviceListener)
            pendingIntent?.let { pendingIntent = null; handleIntent(it) }
            render()
        }, { main.post(it) })
    }

    /**
     * EXTRA_QUEUE: the caller already filled [PlayQueue] (search results / playlist).
     * A single video (e.g. from the notification or downloads) re-attaches if it is already
     * playing, otherwise plays alone. EXTRA_URL (shared link) is looked up first.
     */
    private fun handleIntent(intent: Intent) {
        val svc = service ?: return
        if (intent.getBooleanExtra(EXTRA_QUEUE, false)) {
            if (PlaybackService.currentVideo?.id != PlayQueue.current()?.id || PlaybackService.exoPlayer?.mediaItemCount == 0) {
                svc.playCurrent()
            }
            return
        }
        intent.getVideo()?.let { v ->
            if (PlaybackService.currentVideo?.id != v.id) {
                PlayQueue.set(listOf(v), 0, "")
                svc.playCurrent()
            }
            return
        }
        val url = intent.getStringExtra(EXTRA_URL)
        if (url == null) {
            if (PlaybackService.currentVideo == null) finish()
            return
        }
        titleView.text = "กำลังโหลด…"
        playerLoading.visibility = View.VISIBLE
        worker.execute {
            val info = runCatching { FastExtractor.info(url) }.getOrNull()
                ?: runCatching { Engine.info(url) }.getOrNull()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (info == null) {
                    titleView.text = url
                    showPlayerError("ไม่พบคลิปจากลิงก์นี้")
                } else {
                    PlayQueue.set(listOf(info), 0, "")
                    service?.playCurrent()
                }
            }
        }
    }

    // ---- rendering ---------------------------------------------------------------------

    private fun render() {
        val v = video
        if (v != null && v.id != shownVideoId) {
            shownVideoId = v.id
            titleView.text = v.title
            metaView.text = v.metaLine()
            ImageLoader.load(poster, v.thumbnail)
            ImageLoader.load(findViewById(R.id.thumbArt), v.thumbnail)
            if (v.localUri != null) loadEmbeddedArt(v)
            findViewById<TextView>(R.id.labelText).text = v.title
            poster.visibility = View.VISIBLE
            playedSeconds = 0
        }
        val isLocal = v?.localUri != null
        for (id in intArrayOf(R.id.mp3Button, R.id.videoButton, R.id.addToPlaylistButton))
            findViewById<View>(id).visibility = if (isLocal) View.GONE else View.VISIBLE
        val exo = PlaybackService.exoPlayer
        val ready = exo != null && exo.playbackState == Player.STATE_READY && !PlaybackService.loading
        // Listening mode (no picture in the stream): keep the cover art instead of a black frame.
        if (ready && !PlaybackService.audioOnlyNow) poster.visibility = View.GONE
        else if (PlaybackService.audioOnlyNow) poster.visibility = View.VISIBLE
        val err = PlaybackService.error
        playerError.visibility = if (err != null) View.VISIBLE else View.GONE
        playerError.text = err?.let { "$it\nยังดาวน์โหลดได้ตามปกติ" }
        playerLoading.visibility = if (err == null && (PlaybackService.loading || exo?.playbackState == Player.STATE_BUFFERING)) View.VISIBLE else View.GONE
        showJob()
        renderQueue()
        updatePlayPause()
        renderSpeed()
        renderStream()
        renderKey()
    }

    private fun renderStream() {
        val audioOnly = StreamPrefs.audioOnly(this)
        findViewById<TextView>(R.id.streamVal).apply {
            text = if (audioOnly) "โหมดฟังเพลง · เสียงอย่างเดียว" else "ภาพ ${StreamPrefs.label(this@PlayerActivity)}"
            setTextColor(if (audioOnly) 0xFFFF8A65.toInt() else 0xFFFFFFFF.toInt())
        }
        findViewById<TextView>(R.id.audioBtn).text = if (audioOnly) "ฟังเพลง ✓" else "ฟังเพลง"
        findViewById<TextView>(R.id.chipListen).apply { text = if (audioOnly) "ฟังเพลง ✓" else "ฟังเพลง"; setTextColor(if (audioOnly) th.accent else th.chipText) }
        findViewById<TextView>(R.id.qualityBtn).alpha = if (audioOnly) 0.5f else 1f
        findViewById<TextView>(R.id.streamStats).apply {
            val t = if (PlaybackService.exoPlayer != null) PlaybackService.statsText(this@PlayerActivity) else ""
            text = t
            visibility = if (t.isEmpty() || BuildConfig.BRANDED) View.GONE else View.VISIBLE
        }
    }

    private fun renderSpeed() {
        val t = PlaybackService.speedTenths
        findViewById<TextView>(R.id.speedValue).apply {
            text = if (t == 10) "ความเร็วปกติ" else "ความเร็ว %.1fx".format(t / 10f)
            setTextColor(if (t == 10) 0xFFFFFFFF.toInt() else 0xFFFF8A65.toInt())
        }
        findViewById<TextView>(R.id.chipSpeed).apply { text = "เร็ว %.1f×".format(t / 10f); setTextColor(if (t == 10) th.chipText else th.accent) }
        findViewById<View>(R.id.speedDown).alpha = if (t <= PlaybackService.MIN_SPEED) 0.4f else 1f
        findViewById<View>(R.id.speedUp).alpha = if (t >= PlaybackService.MAX_SPEED) 0.4f else 1f
        findViewById<View>(R.id.speedReset).alpha = if (t == 10) 0.4f else 1f
    }

    private fun renderKey() {
        // Add-on: key control only where it is unlocked (always in the admin app).
        val allowed = Addons.isUnlocked(this, Addons.KEY_CONTROL)
        findViewById<View>(R.id.keyRow).visibility = if (allowed) View.VISIBLE else View.GONE
        findViewById<View>(R.id.chipKey).visibility = if (allowed) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.chipKey).apply { text = "คีย์ " + (if (PlaybackService.key > 0) "+" else "") + PlaybackService.key; setTextColor(if (PlaybackService.key == 0) th.chipText else th.accent) }
        if (!allowed) {
            if (PlaybackService.key != 0) service?.setKey(0)
            return
        }
        val k = PlaybackService.key
        findViewById<TextView>(R.id.keyValue).apply {
            text = when {
                k > 0 -> "คีย์ +$k"
                k < 0 -> "คีย์ $k"
                else -> "คีย์เดิม"
            }
            setTextColor(if (k == 0) 0xFFFFFFFF.toInt() else 0xFFFF8A65.toInt())
        }
        findViewById<View>(R.id.keyDown).alpha = if (k <= -PlaybackService.MAX_KEY) 0.4f else 1f
        findViewById<View>(R.id.keyUp).alpha = if (k >= PlaybackService.MAX_KEY) 0.4f else 1f
        findViewById<View>(R.id.keyReset).alpha = if (k == 0) 0.4f else 1f
    }

    private fun updatePlayPause() {
        val playing = PlaybackService.exoPlayer?.playWhenReady == true &&
            PlaybackService.exoPlayer?.playbackState != Player.STATE_ENDED
        findViewById<ImageView>(R.id.playPauseButton)
            .setImageResource(if (playing) R.drawable.ic_pause_o else R.drawable.ic_play_o)
    }

    private fun renderQueue() {
        shuffleButton.alpha = if (PlayQueue.shuffle) 1f else 0.4f
        shuffleButton.imageTintList = android.content.res.ColorStateList.valueOf(if (PlayQueue.shuffle) th.accent else th.btnTint)
        repeatButton.imageTintList = android.content.res.ColorStateList.valueOf(if (PlayQueue.repeat == Repeat.OFF) th.btnTint else th.accent)
        repeatButton.alpha = if (PlayQueue.repeat == Repeat.OFF) 0.4f else 1f
        repeatButton.setImageResource(if (PlayQueue.repeat == Repeat.ONE) R.drawable.ic_repeat_one_o else R.drawable.ic_repeat_o)
        autoplayButton.alpha = if (PlayQueue.autoplay) 1f else 0.35f
        queueTitle.text = PlayQueue.title.ifEmpty { "เล่นต่ออัตโนมัติ" }
        queueModes.text = listOfNotNull(
            if (PlayQueue.shuffle) "สุ่ม" else null,
            when (PlayQueue.repeat) { Repeat.ALL -> "วนทั้งหมด"; Repeat.ONE -> "วนเพลงนี้"; else -> null },
            if (PlayQueue.autoplay) "เล่นคลิปแนะนำจาก YouTube ต่อ (สุ่ม)" else "หยุดเมื่อจบ",
        ).joinToString(" · ")

        queueList.removeAllViews()
        val upcoming = PlayQueue.upcoming(8)
        // Autoplay pick (resolved ahead) when the queue itself has nothing more.
        val auto = PlaybackService.upNext?.takeIf { up -> upcoming.none { it.second.id == up.id } }
        if (upcoming.isEmpty() && auto != null) {
            queueList.addView(queueRow(-1, auto))
        } else if (upcoming.isEmpty()) {
            queueList.addView(TextView(this).apply {
                text = if (PlayQueue.autoplay) "กำลังเลือกคลิปแนะนำถัดไป…" else "ไม่มีคลิปถัดไป (เปิด ▶ เพื่อเล่นต่ออัตโนมัติ)"
                setTextColor(0xFF6E6E7A.toInt()); textSize = 12f; setPadding(0, 6.dp, 0, 0)
            })
        }
        for ((orderPos, v) in upcoming) queueList.addView(queueRow(orderPos, v))
        val more = PlayQueue.remaining() - upcoming.size
        if (more > 0) queueList.addView(TextView(this).apply {
            text = "และอีก $more คลิป"; setTextColor(0xFF6E6E7A.toInt()); textSize = 12f; setPadding(0, 6.dp, 0, 0)
        })
    }

    private fun queueRow(orderPos: Int, v: Video): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 6.dp, 0, 6.dp)
        foreground = getDrawable(android.R.drawable.list_selector_background)
        addView(ImageView(this@PlayerActivity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundResource(R.drawable.bg_thumb)
            clipToOutline = true
            ImageLoader.load(this, v.thumbnail)
        }, LinearLayout.LayoutParams(80.dp, 45.dp))
        addView(LinearLayout(this@PlayerActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(10.dp, 0, 0, 0)
            addView(TextView(this@PlayerActivity).apply {
                text = v.title; setTextColor(0xFFFFFFFF.toInt()); textSize = 13f; maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            addView(TextView(this@PlayerActivity).apply {
                text = listOf(v.channel, formatDuration(v.durationSec)).filter { it.isNotEmpty() }.joinToString(" · ")
                setTextColor(0xFF8A8A96.toInt()); textSize = 11f; maxLines = 1
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        setOnClickListener { if (orderPos >= 0) service?.jumpTo(orderPos) else service?.skipNext() }
    }

    private fun showPlayerError(text: String) {
        playerLoading.visibility = View.GONE
        playerError.visibility = View.VISIBLE
        playerError.text = text
    }

    private fun showJob() {
        val job = video?.let { Downloads.latestFor(it.id) }
        if (job == null) {
            jobCard.visibility = View.GONE
            return
        }
        jobCard.visibility = View.VISIBLE
        jobLabel.text = job.label
        jobStatus.text = job.statusText()
        jobProgress.isIndeterminate = job.state == JobState.QUEUED || job.state == JobState.CONVERTING
        jobProgress.progress = job.progress
        jobProgress.visibility = if (job.active) View.VISIBLE else View.GONE
        val action = job.actionText()
        jobAction.visibility = if (action == null) View.GONE else View.VISIBLE
        jobAction.text = action
    }

    // ---- fullscreen in landscape ---------------------------------------------

    private fun isLandscape() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** Fullscreen = landscape; exiting goes back to portrait. */
    private fun toggleFullscreen() {
        requestedOrientation = if (isLandscape()) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    /** Back in fullscreen leaves fullscreen first; otherwise it shrinks to the mini player. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (isLandscape()) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            return
        }
        if (findViewById<View>(R.id.panel).visibility == View.VISIBLE) { showPanel(false); return }
        minimize()
    }

    /** Close this screen; playback continues in the mini player at the bottom of the app. */
    private fun minimize() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(R.anim.stay, R.anim.slide_down)
    }

    // Swipe down from the top part (banner / screen) drags the whole player down with the finger;
    // let go past a quarter of the height (or flick) and it shrinks to the mini player, otherwise it springs back.
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var dragEligible = false
    private var sheetDragging = false
    private var vt: android.view.VelocityTracker? = null

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        val root = findViewById<View>(R.id.playerRoot)
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                dragStartX = ev.rawX; dragStartY = ev.rawY
                dragEligible = !isLandscape() && findViewById<View>(R.id.panel).visibility != View.VISIBLE &&
                    ev.y < findViewById<View>(R.id.bezel).bottom + 24.dp
                sheetDragging = false
                vt?.recycle(); vt = android.view.VelocityTracker.obtain()
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(ev)
                val dy = ev.rawY - dragStartY
                val dx = ev.rawX - dragStartX
                if (!sheetDragging && dragEligible && dy > 12.dp && dy > kotlin.math.abs(dx) * 1.5f) {
                    sheetDragging = true
                    val cancel = android.view.MotionEvent.obtain(ev).apply { action = android.view.MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel); cancel.recycle()
                }
                if (sheetDragging) {
                    root.translationY = dy.coerceAtLeast(0f)
                    return true
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                if (sheetDragging) {
                    sheetDragging = false
                    vt?.addMovement(ev); vt?.computeCurrentVelocity(1000)
                    val vy = vt?.yVelocity ?: 0f
                    val h = root.height.toFloat()
                    if (ev.actionMasked == android.view.MotionEvent.ACTION_UP && (root.translationY > h * 0.25f || vy > 1500f)) {
                        root.animate().translationY(h).setDuration(160).withEndAction {
                            finish()
                            @Suppress("DEPRECATION")
                            overridePendingTransition(0, 0)
                        }.start()
                    } else root.animate().translationY(0f).setDuration(180).start()
                    vt?.recycle(); vt = null
                    return true
                }
                vt?.recycle(); vt = null
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientation(newConfig)
    }

    private fun applyOrientation(config: Configuration) {
        val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
        val bezel = findViewById<View>(R.id.bezel)
        findViewById<View>(R.id.topBar).visibility = if (landscape) View.GONE else View.VISIBLE
        findViewById<View>(R.id.tapeLabel).visibility = if (landscape) View.GONE else View.VISIBLE
        if (landscape) { findViewById<View>(R.id.details).visibility = View.GONE; findViewById<View>(R.id.panel).visibility = View.GONE }
        else if (findViewById<View>(R.id.panel).visibility != View.VISIBLE) findViewById<View>(R.id.details).visibility = View.VISIBLE
        findViewById<View>(R.id.brandLogo).visibility =
            if (BuildConfig.BRANDED && !landscape) View.VISIBLE else View.GONE
        findViewById<View>(R.id.playerRoot).requestApplyInsets()
        bezel.layoutParams = (bezel.layoutParams as ViewGroup.MarginLayoutParams).apply {
            marginStart = if (landscape) 0 else 10.dp
            marginEnd = marginStart
            topMargin = if (landscape) 0 else 6.dp
            height = if (landscape) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
        }
        playerFrame.layoutParams = (playerFrame.layoutParams as ViewGroup.MarginLayoutParams).apply {
            marginStart = if (landscape) 0 else 16.dp
            marginEnd = marginStart
            topMargin = if (landscape) 0 else 42.dp
            bottomMargin = if (landscape) 0 else 16.dp
            height = if (landscape) ViewGroup.LayoutParams.MATCH_PARENT
            else (resources.displayMetrics.widthPixels - 2 * (10.dp + 16.dp)) * 9 / 16
        }
        if (landscape) { bezel.setBackgroundColor(android.graphics.Color.BLACK); playerFrame.setBackgroundColor(android.graphics.Color.BLACK) }
        else if (::seek.isInitialized) { bezel.background = th.bezel(); playerFrame.background = th.screen() }
        // On-screen controls (seek bar, fullscreen) only in fullscreen; portrait uses the controls below the screen.
        playerView.useController = landscape
        setFullscreen(landscape)
    }

    /**
     * Draws the screen behind a transparent navigation bar (the neon background shows
     * through it) and pads the content so nothing ends up under the buttons.
     */
    @Suppress("DEPRECATION")
    private fun transparentNavigationBar() {
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        findViewById<View>(R.id.playerRoot).setOnApplyWindowInsetsListener { v, insets ->
            val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            v.setPadding(0, if (landscape) 0 else insets.systemWindowInsetTop, 0, if (landscape) 0 else insets.systemWindowInsetBottom)
            insets
        }
    }

    @Suppress("DEPRECATION")
    private fun setFullscreen(on: Boolean) {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val c = window.insetsController ?: return
            if (on) {
                c.hide(WindowInsets.Type.systemBars())
                c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else c.show(WindowInsets.Type.systemBars())
        } else {
            if (on) window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
    }

    /** Slides the logo from the right edge of the video to past the left edge. */
    private fun runTicker() {
        val frameW = playerFrame.width
        val frameH = playerFrame.height
        if (frameW == 0 || frameH == 0) return
        brandTicker.layoutParams = brandTicker.layoutParams.apply { height = (frameH * 0.22f).toInt() }
        brandTicker.visibility = View.INVISIBLE
        brandTicker.post {
            brandTicker.animate().cancel()
            brandTicker.translationX = frameW.toFloat()
            brandTicker.visibility = View.VISIBLE
            brandTicker.animate()
                .translationX(-brandTicker.width.toFloat() - 16.dp)
                .setDuration(TICKER_DURATION_MS)
                .setInterpolator(android.view.animation.LinearInterpolator())
                .withEndAction { brandTicker.visibility = View.GONE }
                .start()
        }
    }

    // ---- lifecycle -----------------------------------------------------------

    private var started = false
    private var holdsVideo = false

    override fun onStart() {
        super.onStart()
        started = true
        // Take the video surface back from the mini player.
        if (service != null) { playerView.player = null; playerView.player = PlaybackService.uiPlayer }
        if (BuildConfig.BRANDED) {
            main.removeCallbacks(tickerTick)
            main.postDelayed(tickerTick, 1000)
        }
        Downloads.addListener(onDownloadsChanged)
        main.removeCallbacks(uiTick); main.post(uiTick)
        setVideoTrackEnabled(true)
        render()
    }

    /** Screen off / app in background: keep the audio playing, skip video decoding to save battery. */
    override fun onStop() {
        started = false
        main.removeCallbacks(tickerTick)
        main.removeCallbacks(uiTick)
        brandTicker.animate().cancel()
        brandTicker.visibility = View.GONE
        Downloads.removeListener(onDownloadsChanged)
        if (!isChangingConfigurations) setVideoTrackEnabled(false)
        super.onStop()
    }

    private fun setVideoTrackEnabled(enabled: Boolean) {
        val s = PlaybackService.instance ?: return
        if (enabled == holdsVideo) return
        holdsVideo = enabled
        s.setVideoEnabled(enabled)
    }

    override fun onDestroy() {
        worker.shutdownNow()
        PlaybackService.removeListener(serviceListener)
        PlaybackService.exoPlayer?.removeListener(playerListener)
        // Playback keeps going (mini player / background); it is stopped with ✕ in the mini player.
        openScreens--
        setVideoTrackEnabled(false)
        playerView.player = null
        service = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "url"
        /** The caller has already set [PlayQueue]; play its current item. */
        const val EXTRA_QUEUE = "queue"
        private var openScreens = 0
        private const val TICKER_EVERY_S = 45
        private const val TICKER_DURATION_MS = 7000L
    }
}

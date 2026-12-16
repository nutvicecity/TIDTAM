package com.example.ytmp3

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Owns the app's single player and the play queue, so playback (including moving on to the
 * next song) keeps going with the screen off or the app in the background. Media3 shows the
 * notification / lock-screen controls, with next/previous wired to [PlayQueue].
 *
 * The next video's stream is resolved ahead of time and appended to the player, so tracks
 * change without a gap even when the CPU would otherwise sleep between songs.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var exo: ExoPlayer
    private val main = Handler(Looper.getMainLooper())
    private val loader = Executors.newSingleThreadExecutor()
    private val prefetcher = Executors.newSingleThreadExecutor()
    private var wakeLock: PowerManager.WakeLock? = null

    /** Bumped on every load / queue change; stale async results are dropped. */
    private var gen = 0
    private var prefetchGen = 0
    /** Video appended after the current one (already resolved), if any. */
    private var prefetched: Video? = null
    /** Video id -> came from NewPipe (fast path); used to retry once with yt-dlp on errors. */
    private val fastIds = HashSet<String>()
    private val retried = HashSet<String>()
    /** Video id -> ms clipped from the start (intro skip). */
    /** Video id -> ms to skip at the start (channel intro add-on); applied by seeking. */
    private val skipAt = HashMap<String, Long>()
    /** Video that still has to jump past its intro once it is ready (muted until then). */
    private var pendingSkipId: String? = null

    override fun onCreate() {
        super.onCreate()
        PlayQueue.load(this)
        Eq.load(this)
        val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink =
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf<androidx.media3.common.audio.AudioProcessor>(Eq.processor))
                    .build()
        }
        exo = ExoPlayer.Builder(this, renderers)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true) // pause when headphones are unplugged
            // Start as soon as ~1 s is buffered instead of the default 2.5 s.
            // Start after ~1.5 s of data, and after a stall wait for 4 s before resuming (so it doesn't
            // stall again right away); keep 25-75 s buffered ahead.
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(25_000, 75_000, 1_500, 4_000)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build()
            )
            .setWakeMode(C.WAKE_MODE_NETWORK) // keep CPU + Wi-Fi awake while streaming
            .build()
        exo.addListener(listener)
        val queuePlayer = QueuePlayer(exo)
        session = MediaSession.Builder(this, queuePlayer).build()
        uiPlayer = queuePlayer
        exoPlayer = exo
        instance = this
        applyRepeat()
        SkipIntro.prepare(this)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** App swiped away from recents: keep playing if music is on, otherwise shut down. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!exo.playWhenReady || exo.mediaItemCount == 0 || exo.playbackState == Player.STATE_ENDED) stopSelf()
    }

    override fun onDestroy() {
        loader.shutdownNow()
        prefetcher.shutdownNow()
        wakeLock?.takeIf { it.isHeld }?.release()
        session?.run { player.release(); release() }
        session = null
        uiPlayer = null
        exoPlayer = null
        currentVideo = null
        instance = null
        super.onDestroy()
    }

    // ---- public API (main thread) --------------------------------------------------------

    /** Plays [PlayQueue.current]. */
    fun playCurrent() {
        PlayQueue.current()?.let { load(it) }
    }

    fun skipNext() {
        if (prefetched != null && exo.hasNextMediaItem()) {
            exo.seekToNextMediaItem() // transition handler updates the queue
            return
        }
        val next = PlayQueue.moveNext()
        if (next != null) { load(next); return }
        val cur = currentVideo
        if (PlayQueue.autoplay && cur != null && cur.localUri == null) {
            setLoading(true)
            val g = gen
            loader.execute {
                val r = pickRelated(cur)
                main.post {
                    if (g != gen) return@post
                    if (r == null) { setLoading(false); endOfQueue() } else { PlayQueue.append(r); PlayQueue.moveNext(); load(r) }
                }
            }
        } else endOfQueue()
    }

    fun skipPrevious() {
        if (exo.currentPosition > 3_000) { exo.seekTo(0); return }
        PlayQueue.movePrev()?.let { load(it) } ?: exo.seekTo(0)
    }

    fun jumpTo(orderPos: Int) {
        PlayQueue.jumpTo(orderPos)?.let { load(it) }
    }

    /** Queue order / modes changed: re-resolve what comes next. */
    fun queueChanged() {
        applyRepeat()
        refreshPrefetch()
        notifyUi()
    }

    /**
     * Key change in semitones (−3..+3), same tempo. Stays until changed, so a whole
     * karaoke session can be sung in the same key.
     */
    fun setKey(semitones: Int) {
        key = semitones.coerceIn(-MAX_KEY, MAX_KEY)
        applyPlaybackParams()
        notifyUi()
    }

    /** Playback speed in tenths (5..20 = 0.5x..2.0x). Pitch (key) is kept, so only the tempo changes. */
    fun setSpeed(tenths: Int) {
        speedTenths = tenths.coerceIn(MIN_SPEED, MAX_SPEED)
        applyPlaybackParams()
        notifyUi()
    }

    private fun applyPlaybackParams() {
        exo.playbackParameters = PlaybackParameters(speedTenths / 10f, Math.pow(2.0, key / 12.0).toFloat())
    }

    private var videoViewers = 0

    /**
     * Screens showing video (full player, mini player) call this with true when they start
     * showing it and false when they stop. Video decoding is off only when nobody shows it
     * (screen off / other apps), which saves battery while the audio keeps playing.
     */
    fun setVideoEnabled(on: Boolean) {
        videoViewers = (videoViewers + if (on) 1 else -1).coerceAtLeast(0)
        videoOff = videoViewers == 0
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, videoOff).build()
        // Came back to a screen while the current item was loaded without picture (screen-off
        // listening saves data): reload it with picture at the same position.
        if (on && audioOnlyNow && !loading && !StreamPrefs.audioOnly(this) && currentVideo != null &&
            exo.playbackState != Player.STATE_IDLE && exo.playbackState != Player.STATE_ENDED
        ) reloadCurrent()
    }

    /** Loads the current video again with the current quality / listening-mode settings, keeping the position. */
    fun reloadCurrent() {
        val v = currentVideo ?: return
        load(v, startMs = exo.currentPosition.coerceAtLeast(1))
    }

    /** Close button of the mini player: stop and clear. */
    fun stopAll() {
        gen++; prefetchGen++
        pendingSkipId = null
        exo.volume = 1f
        prefetched = null
        upNext = null
        exo.stop()
        exo.clearMediaItems()
        currentVideo = null
        loading = false
        notifyUi()
    }

    // ---- loading -------------------------------------------------------------------------

    private fun load(v: Video, startMs: Long = 0L, forceSlow: Boolean = false) {
        val g = ++gen
        prefetchGen++
        prefetched = null
        upNext = null
        currentVideo = v
        error = null
        setLoading(true)
        nowPlaying(v)
        holdWake()
        val maxH = StreamPrefs.maxHeight(this)
        val audioOnly = StreamPrefs.audioOnly(this) || videoOff
        val t0 = SystemClock.elapsedRealtime()
        statExtractMs = -1; statReadyMs = -1; statStalls = 0; statStallMs = 0; stallStart = 0; statLabel = ""
        if (v.localUri != null) {
            // A file on this phone: no stream to resolve.
            audioOnlyNow = true
            statLabel = "ไฟล์ในเครื่อง"
            loadStartedAt = t0
            skipAt[v.id] = 0L
            pendingSkipId = null
            exo.volume = 1f
            exo.setMediaSource(localSource(v), if (startMs > 0) startMs else 0L)
            prevState = Player.STATE_IDLE
            exo.prepare()
            exo.playWhenReady = true
            prefetchNext()
            return
        }
        loader.execute {
            var fast = !forceSlow
            var urls = if (fast) runCatching { FastExtractor.streamUrls(v.url, maxH, audioOnly) }.getOrNull() else null
            if (urls.isNullOrEmpty()) { fast = false; urls = slowUrls(v, maxH, audioOnly) }
            val tUrls = SystemClock.elapsedRealtime()
            main.post {
                if (g != gen) return@post
                statExtractMs = tUrls - t0
                statLabel = if (fast) (FastExtractor.pickedLabel[v.id] ?: "") else (if (audioOnly) "เสียงอย่างเดียว" else "yt-dlp ≤${maxH}p")
                audioOnlyNow = audioOnly
                loadStartedAt = t0
                if (urls.isNullOrEmpty()) {
                    setLoading(false)
                    failed("โหลดคลิปไม่สำเร็จ")
                    return@post
                }
                if (fast) fastIds += v.id else fastIds -= v.id
                // Fresh start: skip a channel intro. Retry: resume at the absolute position, unclipped.
                val fresh = startMs <= 0
                val src = buildSource(v, urls, fast, skipIntro = fresh)
                // Intro skip: start normally at 0 (muted) and seek once ready. Starting directly
                // at the offset left the full player's video black on some clips.
                val skip = if (fresh) (skipAt[v.id] ?: 0L) else 0L
                pendingSkipId = if (skip > 0) v.id else null
                exo.volume = if (skip > 0) 0f else 1f
                exo.setMediaSource(src, if (fresh) 0L else startMs)
                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, videoOff).build()
                prevState = Player.STATE_IDLE // the switch to BUFFERING that follows is not a stall
                exo.prepare()
                exo.playWhenReady = true
                prefetchNext()
            }
        }
    }

    private fun localSource(v: Video): MediaSource {
        val meta = MediaMetadata.Builder().setTitle(v.title).setArtist(v.channel).build()
        return ProgressiveMediaSource.Factory(androidx.media3.datasource.DefaultDataSource.Factory(this))
            .createMediaSource(MediaItem.Builder().setUri(Uri.parse(v.localUri)).setMediaId(v.id).setMediaMetadata(meta).build())
    }

    /** yt-dlp fallback (blocking; call off the main thread). */
    private fun slowUrls(v: Video, maxH: Int, audioOnly: Boolean): List<String>? {
        val ready = CountDownLatch(1)
        var ok = false
        main.post { Engine.init(this) { e -> ok = e == null; ready.countDown() } }
        ready.await(3, TimeUnit.MINUTES)
        if (!ok) return null
        return runCatching { Engine.streamUrls(v.url, "stream-${v.id}", maxH, audioOnly) }.getOrNull()
    }

    private fun buildSource(v: Video, urls: List<String>, fast: Boolean, skipIntro: Boolean): MediaSource {
        val http = if (fast) YtDataSource.factory()
        else DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
        val factory = ProgressiveMediaSource.Factory(http)
        // Title/channel/thumbnail appear in the notification and on the lock screen.
        val meta = MediaMetadata.Builder()
            .setTitle(v.title)
            .setArtist(v.channel)
            .setArtworkUri(Uri.parse(v.thumbnail.replace("mqdefault", "hqdefault")))
            .build()
        val parts = urls.map {
            factory.createMediaSource(MediaItem.Builder().setUri(it).setMediaId(v.id).setMediaMetadata(meta).build())
        }
        val source = if (parts.size == 1) parts[0] else MergingMediaSource(*parts.toTypedArray())
        // Channels with a fixed intro (e.g. GMM KARAOKE): start after it. Done by seeking (a
        // clipped source left the video black), at load time or on the transition to it.
        val skip = if (skipIntro) SkipIntro.skipMs(v, FastExtractor.uploaderUrlOf(v.id)) else 0L
        skipAt[v.id] = skip
        return source
    }

    // ---- prefetch / transitions -----------------------------------------------------------

    private fun refreshPrefetch() {
        prefetchGen++
        prefetched = null
        upNext = null
        val ci = exo.currentMediaItemIndex
        if (exo.mediaItemCount > ci + 1) exo.removeMediaItems(ci + 1, exo.mediaItemCount)
        prefetchNext()
    }

    /** Resolves the next video (queue, or a related one) and appends it after the current item. */
    private fun prefetchNext() {
        val cur = currentVideo ?: return
        if (PlayQueue.repeat == Repeat.ONE) return
        val next = PlayQueue.peekNext()
        if (next == null && !PlayQueue.autoplay) return
        if (next == null && cur.localUri != null) return // no "related" picks after a local song
        if (next?.localUri != null) {
            // Local song next: append it directly (gapless).
            val ci = exo.currentMediaItemIndex
            if (exo.mediaItemCount > ci + 1) exo.removeMediaItems(ci + 1, exo.mediaItemCount)
            exo.addMediaSource(localSource(next))
            skipAt[next.id] = 0L
            prefetchedAudioOnly = true
            prefetched = next
            upNext = next
            notifyUi()
            return
        }
        val pg = prefetchGen
        val maxH = StreamPrefs.maxHeight(this)
        val audioOnly = StreamPrefs.audioOnly(this) || videoOff
        prefetcher.execute {
            val nv = next ?: pickRelated(cur) ?: return@execute
            val urls = runCatching { FastExtractor.streamUrls(nv.url, maxH, audioOnly) }.getOrNull()
            main.post {
                if (pg != prefetchGen || currentVideo?.id != cur.id || urls.isNullOrEmpty()) return@post
                prefetchedAudioOnly = audioOnly
                val ci = exo.currentMediaItemIndex
                if (exo.mediaItemCount > ci + 1) exo.removeMediaItems(ci + 1, exo.mediaItemCount)
                exo.addMediaSource(buildSource(nv, urls, fast = true, skipIntro = true))
                fastIds += nv.id
                prefetched = nv
                upNext = nv
                notifyUi()
            }
        }
    }

    /**
     * Autoplay like YouTube: one of the top recommendations for the current video, picked at
     * random among the first few not played yet (so it doesn't always follow the same path).
     */
    private fun pickRelated(cur: Video): Video? =
        runCatching { FastExtractor.related(cur) }.getOrNull()
            ?.filter { !PlayQueue.wasPlayed(it.id) && it.durationSec in 1..1800 }
            ?.take(5)
            ?.randomOrNull()

    private fun onTransitionedTo(item: MediaItem?) {
        val nv = prefetched
        if (nv == null || item?.mediaId != nv.id) return
        prefetched = null
        upNext = null
        PlayQueue.advanceTo(nv)
        currentVideo = nv
        audioOnlyNow = prefetchedAudioOnly
        statExtractMs = -1; statReadyMs = -1; statStalls = 0; statStallMs = 0; stallStart = 0
        statLabel = (if (audioOnlyNow) "เสียงอย่างเดียว" else FastExtractor.pickedLabel[nv.id]) ?: ""
        retried -= nv.id
        error = null
        // Keep only the current item in the player.
        val ci = exo.currentMediaItemIndex
        if (ci > 0) exo.removeMediaItems(0, ci)
        // Intro skip for the auto-played next video.
        val skip = skipAt[nv.id] ?: 0L
        if (skip > 0 && exo.currentPosition < skip) { exo.seekTo(skip); skipToast(nv) }
        nowPlaying(nv)
        notifyUi()
        prefetchGen++
        prefetchNext()
    }

    private fun endOfQueue() {
        exo.pause()
        notifyUi()
    }

    private fun failed(message: String) {
        error = message
        notifyUi()
        // In a queue, don't get stuck on a broken video.
        if (PlayQueue.peekNext() != null || PlayQueue.autoplay) {
            val g = gen
            main.postDelayed({ if (g == gen && error != null) skipNext() }, 3_000)
        }
    }

    private fun applyRepeat() {
        exo.repeatMode = if (PlayQueue.repeat == Repeat.ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    private var prevState = Player.STATE_IDLE

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            val was = prevState
            prevState = state
            // Stall = buffering again after playback had started.
            if (state == Player.STATE_BUFFERING && was == Player.STATE_READY && exo.playWhenReady) {
                stallStart = SystemClock.elapsedRealtime()
                statStalls++
                notifyUi()
            }
            if (state == Player.STATE_READY) {
                val now = SystemClock.elapsedRealtime()
                if (stallStart > 0) { statStallMs += now - stallStart; stallStart = 0; notifyUi() }
                if (statReadyMs < 0 && loadStartedAt > 0) { statReadyMs = now - loadStartedAt; notifyUi() }
            }
            when (state) {
                Player.STATE_READY -> {
                    setLoading(false)
                    val v = currentVideo
                    if (v != null && pendingSkipId == v.id) {
                        pendingSkipId = null
                        val skip = skipAt[v.id] ?: 0L
                        if (skip > 0 && exo.currentPosition < skip) { exo.seekTo(skip); skipToast(v) }
                        exo.volume = 1f
                    }
                }
                Player.STATE_ENDED -> skipNext() // nothing prefetched: resolve the next one now
                else -> {}
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
                onTransitionedTo(mediaItem)
            }
        }

        /**
         * The stream has a video track but none could be selected (codec the phone can't
         * decode): retry once through yt-dlp, otherwise say so instead of a silent black screen.
         */
        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            val v = currentVideo ?: return
            if (videoOff || exo.playbackState == Player.STATE_IDLE) return
            val video = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
            if (video.isEmpty() || video.any { it.isSelected }) return
            if (v.id !in retried) {
                retried += v.id
                load(v, startMs = exo.currentPosition.coerceAtLeast(1), forceSlow = true)
            } else {
                error = "เครื่องนี้เล่นภาพของคลิปนี้ไม่ได้ (ฟังเสียงได้)"
                notifyUi()
            }
        }

        override fun onPlayerError(e: PlaybackException) {
            pendingSkipId = null
            exo.volume = 1f
            val v = currentVideo ?: return
            if (v.id in fastIds && v.id !in retried) {
                // Fast stream rejected: retry with yt-dlp at the same position.
                retried += v.id
                load(v, startMs = exo.currentPosition.coerceAtLeast(1), forceSlow = true)
                return
            }
            setLoading(false)
            failed("เล่นคลิปไม่ได้ (${e.errorCodeName})")
        }
    }

    // ---- helpers ---------------------------------------------------------------------------

    private fun setLoading(on: Boolean) {
        if (loading == on) return
        loading = on
        notifyUi()
    }

    /** Keeps the CPU awake while the next stream is being resolved with the screen off. */
    private fun holdWake() {
        val wl = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ddoe:resolve").also {
                it.setReferenceCounted(false); wakeLock = it
            }
        wl.acquire(60_000)
    }

    private fun nowPlaying(video: Video) {
        val intent = Intent(this, PlayerActivity::class.java).putVideo(video)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        session?.setSessionActivity(
            PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        )
        notifyUi()
    }

    private fun skipToast(v: Video) {
        val skip = skipAt[v.id] ?: 0L
        if (skip > 0) toast("ข้ามช่วงต้นคลิป ${skip / 1000} วินาที")
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    /** Session player: next/previous always available and routed to the queue. */
    private inner class QueuePlayer(player: Player) : ForwardingPlayer(player) {
        private val nav = intArrayOf(
            COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
        )

        override fun getAvailableCommands(): Player.Commands =
            super.getAvailableCommands().buildUpon().addAll(*nav).build()

        override fun isCommandAvailable(command: Int) = command in nav || super.isCommandAvailable(command)
        override fun hasNextMediaItem() = true
        override fun hasPreviousMediaItem() = true
        override fun seekToNext() = skipNext()
        override fun seekToNextMediaItem() = skipNext()
        override fun seekToPrevious() = skipPrevious()
        override fun seekToPreviousMediaItem() = skipPrevious()
    }

    private var prefetchedAudioOnly = false
    private var loadStartedAt = 0L
    private var stallStart = 0L

    companion object {
        // Stream info line (measurement of where the waiting time goes).
        @Volatile var statExtractMs = -1L
        @Volatile var statReadyMs = -1L
        @Volatile var statStalls = 0
        @Volatile var statStallMs = 0L
        @Volatile var statLabel = ""
        /** The item that is playing was loaded without picture (listening mode). */
        @Volatile var audioOnlyNow = false

        /** e.g. "480p30 · ถามข้อมูล 1.8 วิ · เริ่มเล่น 3.1 วิ · ค้าง 2 ครั้ง (4.2 วิ) · เน็ต 3.4 Mbps". */
        fun statsText(context: Context): String {
            val parts = ArrayList<String>()
            if (statLabel.isNotEmpty()) parts += statLabel
            if (statExtractMs >= 0) parts += "ถามข้อมูล %.1f วิ".format(statExtractMs / 1000.0)
            if (statReadyMs >= 0) parts += "เริ่มเล่น %.1f วิ".format(statReadyMs / 1000.0)
            parts += if (statStalls == 0) "ไม่ค้าง" else "ค้าง $statStalls ครั้ง (%.1f วิ)".format(statStallMs / 1000.0)
            val bps = runCatching {
                androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.getSingletonInstance(context).bitrateEstimate
            }.getOrDefault(0L)
            if (bps > 0) parts += "เน็ต %.1f Mbps".format(bps / 1e6)
            return parts.joinToString(" · ")
        }

        var instance: PlaybackService? = null
            private set
        /** Player for views (next/previous go through the queue). */
        var uiPlayer: Player? = null
            private set
        /** Underlying ExoPlayer (track selection etc.). */
        var exoPlayer: ExoPlayer? = null
            private set
        /** The video now playing (or loading). */
        var currentVideo: Video? = null
            private set
        var loading = false
            private set
        var error: String? = null
            private set
        /** The video that will play next (resolved ahead), shown in "Up next". */
        var upNext: Video? = null
            private set
        /** Current key change in semitones. */
        var key = 0
            private set
        const val MAX_KEY = 3
        /** Current playback speed in tenths of 1x (10 = normal). */
        var speedTenths = 10
            private set
        const val MIN_SPEED = 5
        const val MAX_SPEED = 20
        /** Video decoding switched off while no player screen is visible. */
        var videoOff = false

        private val uiListeners = CopyOnWriteArrayList<() -> Unit>()
        fun addListener(l: () -> Unit) { uiListeners += l }
        fun removeListener(l: () -> Unit) { uiListeners -= l }
        private fun notifyUi() = uiListeners.forEach { it() }
    }
}

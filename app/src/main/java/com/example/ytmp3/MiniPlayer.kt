package com.example.ytmp3

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture
import kotlin.math.abs

/**
 * Bottom mini player (layout/mini_player, included in each screen): small live video,
 * title, play/pause, next, close and a progress line. Tap or swipe up opens the full player.
 * Create in onCreate, call [start] / [stop] from onStart / onStop.
 */
@OptIn(UnstableApi::class)
class MiniPlayer(private val activity: Activity) {

    private val root: View = activity.findViewById(R.id.miniPlayer)
    private val video: PlayerView = activity.findViewById(R.id.miniVideo)
    private val thumb: ImageView = activity.findViewById(R.id.miniThumb)
    private val title: TextView = activity.findViewById(R.id.miniTitle)
    private val channel: TextView = activity.findViewById(R.id.miniChannel)
    private val playPause: ImageButton = activity.findViewById(R.id.miniPlayPause)
    private val progress: ProgressBar = activity.findViewById(R.id.miniProgress)
    private val main = Handler(Looper.getMainLooper())
    private var controller: ListenableFuture<MediaController>? = null
    private var shownId: String? = null
    private var started = false

    private val serviceListener: () -> Unit = { main.post { render() } }
    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = render()
        override fun onPlaybackStateChanged(playbackState: Int) = render()
    }
    private val tick = object : Runnable {
        override fun run() {
            updateProgress()
            main.postDelayed(this, 500)
        }
    }

    init {
        playPause.setOnClickListener {
            val p = PlaybackService.exoPlayer ?: return@setOnClickListener
            if (p.playbackState == Player.STATE_ENDED) { p.seekTo(0); p.play() } else p.playWhenReady = !p.playWhenReady
        }
        activity.findViewById<View>(R.id.miniNext).setOnClickListener { PlaybackService.instance?.skipNext() }
        activity.findViewById<View>(R.id.miniClose).setOnClickListener { PlaybackService.instance?.stopAll(); render() }
        root.setOnClickListener { openFull() }
        setupSwipeUp()
    }

    fun start() {
        started = true
        // Keep the playback service bound while this screen is visible.
        val token = SessionToken(activity, ComponentName(activity, PlaybackService::class.java))
        if (PlaybackService.currentVideo != null) controller = MediaController.Builder(activity, token).buildAsync()
        PlaybackService.addListener(serviceListener)
        PlaybackService.exoPlayer?.addListener(playerListener)
        render()
        main.post(tick)
    }

    /** The full player (a see-through screen on top) took the video surface: take it back. */
    fun refreshSurface() {
        if (!started) return
        video.player = null
        render()
    }

    fun stop() {
        started = false
        main.removeCallbacks(tick)
        PlaybackService.removeListener(serviceListener)
        PlaybackService.exoPlayer?.removeListener(playerListener)
        if (video.player != null) {
            video.player = null
            PlaybackService.instance?.setVideoEnabled(false)
        }
        controller?.let { MediaController.releaseFuture(it) }
        controller = null
    }

    private fun render() {
        if (!started) return
        val v = PlaybackService.currentVideo
        val exo = PlaybackService.exoPlayer
        if (v == null || exo == null) {
            root.visibility = View.GONE
            if (video.player != null) {
                video.player = null
                PlaybackService.instance?.setVideoEnabled(false)
            }
            return
        }
        root.visibility = View.VISIBLE
        if (v.id != shownId) {
            shownId = v.id
            title.text = v.title
            channel.text = v.channel
            ImageLoader.load(thumb, v.thumbnail)
        }
        // Live video in the mini player (takes the surface from the full player, which is gone).
        if (video.player == null) {
            video.player = PlaybackService.uiPlayer
            PlaybackService.instance?.setVideoEnabled(true)
        }
        val playing = exo.playWhenReady && exo.playbackState != Player.STATE_ENDED
        playPause.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        updateProgress()
    }

    private fun updateProgress() {
        val exo = PlaybackService.exoPlayer ?: return
        val d = exo.duration
        progress.progress = if (d > 0) (exo.currentPosition * 1000 / d).toInt() else 0
    }

    private fun openFull() {
        val v = PlaybackService.currentVideo ?: return
        activity.startActivity(Intent(activity, PlayerActivity::class.java).putVideo(v))
        @Suppress("DEPRECATION")
        activity.overridePendingTransition(R.anim.slide_up, R.anim.stay)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupSwipeUp() {
        val detector = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                val dy = e2.y - (e1?.y ?: e2.y)
                if (vy < -800 && abs(vy) > abs(vx) && dy < -20) { openFull(); return true }
                return false
            }
            override fun onSingleTapUp(e: MotionEvent): Boolean { openFull(); return true }
        })
        root.setOnTouchListener { _, e -> detector.onTouchEvent(e) }
    }
}

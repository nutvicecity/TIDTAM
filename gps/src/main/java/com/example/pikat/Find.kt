package com.example.pikat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.Location
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import org.json.JSONObject

/**
 * "Find my device" for this phone: while the user has switched it on (the notification stays visible), the phone reports its
 * last position and battery every couple of minutes, and the owner can ask it to sound an alarm from the web page.
 * Nothing runs unless the user pressed the button; it does not restart after a reboot.
 */
object FindClient {
    const val PING_EVERY_MS = 120_000L

    fun deviceId(ctx: Context): String {
        val p = ctx.getSharedPreferences("pikat", Context.MODE_PRIVATE)
        return p.getString("device_id", null) ?: newId().also { p.edit().putString("device_id", it).apply() }
    }

    fun lastPing(ctx: Context): Long = ctx.getSharedPreferences("pikat", Context.MODE_PRIVATE).getLong("last_ping", 0L)

    /** Sends the last fix (may be null: a heartbeat without position). Blocking: call from a worker thread. */
    fun ping(ctx: Context, loc: Location?) {
        val b = JSONObject().put("id", deviceId(ctx)).put("name", android.os.Build.MODEL ?: "phone").put("batt", Sync.battery(ctx))
        if (loc != null) {
            b.put("t", loc.time).put("lat", loc.latitude).put("lng", loc.longitude)
            if (loc.hasAccuracy()) b.put("acc", loc.accuracy.toDouble())
        }
        val r = Net.post("device/ping", b) ?: return
        ctx.getSharedPreferences("pikat", Context.MODE_PRIVATE).edit().putLong("last_ping", System.currentTimeMillis()).apply()
        if (r.optBoolean("ring")) Ringer.start(ctx)
    }
}

/** Alarm requested by the owner: loud on the alarm stream for up to a minute, stops with the notification's button. */
object Ringer {
    private const val CH = "ring"
    private const val ID = 9
    private const val MAX_MS = 60_000L
    private val h = Handler(Looper.getMainLooper())
    private var ringtone: Ringtone? = null
    private var oldVolume = -1

    fun start(ctx: Context) = h.post {
        if (ringtone != null) return@post
        val app = ctx.applicationContext
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        runCatching {
            oldVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        }
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        ringtone = RingtoneManager.getRingtone(app, uri)?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            if (android.os.Build.VERSION.SDK_INT >= 28) isLooping = true
            play()
        }
        notifyRinging(app)
        h.postDelayed({ stop(app) }, MAX_MS)
    }

    fun stop(ctx: Context) = h.post {
        h.removeCallbacksAndMessages(null)
        runCatching { ringtone?.stop() }
        ringtone = null
        val app = ctx.applicationContext
        if (oldVolume >= 0) runCatching { (app.getSystemService(Context.AUDIO_SERVICE) as AudioManager).setStreamVolume(AudioManager.STREAM_ALARM, oldVolume, 0) }
        oldVolume = -1
        (app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ID)
    }

    private fun notifyRinging(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (android.os.Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, "เสียงเรียกเครื่อง", NotificationManager.IMPORTANCE_HIGH))
        val stop = PendingIntent.getService(ctx, 4, Intent(ctx, TrackService::class.java).setAction(TrackService.ACTION_STOP_RING), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = if (android.os.Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, CH) else @Suppress("DEPRECATION") Notification.Builder(ctx)
        nm.notify(ID, b.setContentTitle("🔔 Noad: เจ้าของกำลังเรียกเครื่องนี้")
            .setContentText("กด “หยุดเสียง” เพื่อปิดเสียง")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "หยุดเสียง", stop).build()).build())
    }
}

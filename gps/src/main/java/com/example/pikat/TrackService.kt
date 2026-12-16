package com.example.pikat

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import androidx.core.app.ServiceCompat
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Records a trip, or only watches the geofences ("watch" mode, no trip is stored), and only after the user pressed
 * "start" in the app. A notification with a Stop button stays visible the whole time; the service never restarts by
 * itself and nothing starts it at boot. Geofences are checked on every fix in both modes.
 */
class TrackService : Service(), LocationListener {

    private lateinit var db: Db
    private var tripId = ""
    private var watchOnly = false
    private var find = false
    private var lastFix: Location? = null
    private val tickHandler = android.os.Handler(Looper.getMainLooper())
    private val pingTick = object : Runnable {
        override fun run() {
            if (!running || !find) return
            val loc = lastFix
            Thread { runCatching { FindClient.ping(this@TrackService, loc) } }.start()
            tickHandler.postDelayed(this, FindClient.PING_EVERY_MS)
        }
    }
    private var last: Location? = null
    private var dist = 0.0
    private var count = 0
    private var lastSync = 0L
    private val syncing = AtomicBoolean(false)

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_RING) { Ringer.stop(this); return START_NOT_STICKY }
        if (intent?.action == ACTION_STOP) { finishTrip(); return START_NOT_STICKY }
        if (running) return START_NOT_STICKY
        db = Db.get(this)
        find = intent?.getBooleanExtra("find", false) == true
        watchOnly = find || intent?.getBooleanExtra("watch", false) == true
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (android.os.Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, "กำลังบันทึกเส้นทาง", NotificationManager.IMPORTANCE_LOW))

        db.resetFenceState(); FenceMonitor.forget()
        if (!watchOnly) {
            tripId = newId()
            val name = intent?.getStringExtra("name")?.ifBlank { null } ?: ("เส้นทาง " + fmtTime(System.currentTimeMillis()))
            db.startTrip(tripId, name, System.currentTimeMillis())
            getSharedPreferences("pikat", MODE_PRIVATE).edit().putString("active_trip", tripId).apply()
        }
        try {
            ServiceCompat.startForeground(this, ID, notification(if (find) "ตามหาเครื่องเปิดอยู่" else if (watchOnly) "กำลังเฝ้าพื้นที่" else "เริ่มบันทึกแล้ว"), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            if (!watchOnly) {
                getSharedPreferences("pikat", MODE_PRIVATE).edit().remove("active_trip").apply()
                db.deleteTrip(tripId)
            }
            stopSelf(); return START_NOT_STICKY
        }
        running = true; recording = !watchOnly; finding = find
        if (!listen()) { finishTrip(); return START_NOT_STICKY }
        if (find) tickHandler.post(pingTick)
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun listen(): Boolean = try {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (find) {
            // low power: a fix every minute or 50 m; the network provider helps indoors
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 60_000L, 50f, this, Looper.getMainLooper())
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 60_000L, 50f, this, Looper.getMainLooper())
        } else if (watchOnly) lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 10_000L, 10f, this, Looper.getMainLooper())
        else lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 3f, this, Looper.getMainLooper())
        true
    } catch (e: Exception) { false }

    override fun onLocationChanged(loc: Location) {
        if (!running) return
        if (loc.hasAccuracy() && loc.accuracy > (if (find) 300f else 60f)) return
        lastFix = loc
        if (FenceMonitor.check(this, loc)) syncSoon()
        if (watchOnly) return
        val prev = last
        if (prev != null) {
            val d = prev.distanceTo(loc)
            val dt = loc.time - prev.time
            if (d < 5f && dt < 30_000) return          // standing still: don't pile up points
            if (d >= 5f) dist += d
        }
        last = loc
        count++
        db.addPoint(tripId, Pt(System.currentTimeMillis(), loc.latitude, loc.longitude, if (loc.hasAccuracy()) loc.accuracy else 0f,
            if (loc.hasAltitude()) loc.altitude else null, if (loc.hasSpeed()) loc.speed else null))
        db.setProgress(tripId, dist, count)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(ID, notification("${fmtDist(dist)} · $count จุด"))
        val now = System.currentTimeMillis()
        if (now - lastSync > 20_000) syncSoon()
    }

    private fun syncSoon() {
        if (syncing.compareAndSet(false, true)) {
            lastSync = System.currentTimeMillis()
            Thread { try { Sync.run(this) } finally { syncing.set(false) } }.start()
        }
    }

    private fun notification(text: String): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, TrackService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = if (android.os.Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CH) else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setContentTitle(if (find) "📍 Noad ระบบตามหาเครื่องเปิดอยู่" else if (watchOnly) "📍 Noad กำลังเฝ้าพื้นที่" else "📍 Noad กำลังบันทึกตำแหน่ง")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, if (find) "ปิดระบบ" else if (watchOnly) "หยุดเฝ้า" else "หยุดบันทึก", stop).build())
            .build()
    }

    private fun finishTrip() {
        if (!running) { stopSelf(); return }
        running = false; recording = false; finding = false
        tickHandler.removeCallbacks(pingTick); Ringer.stop(this)
        runCatching { (getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(this) }
        if (!watchOnly) {
            db.setProgress(tripId, dist, count)
            db.endTrip(tripId, System.currentTimeMillis())
            getSharedPreferences("pikat", MODE_PRIVATE).edit().remove("active_trip").apply()
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        Thread { try { Sync.run(this) } finally { stopSelf() } }.start()
    }

    override fun onDestroy() {
        if (running) {   // system killed us: close the trip properly
            running = false; recording = false; finding = false
            tickHandler.removeCallbacks(pingTick)
            runCatching { (getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(this) }
            if (!watchOnly) {
                runCatching { db.endTrip(tripId, System.currentTimeMillis()) }
                getSharedPreferences("pikat", MODE_PRIVATE).edit().remove("active_trip").apply()
            }
        }
        super.onDestroy()
    }

    @Deprecated("old API") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    companion object {
        const val ACTION_STOP = "com.example.pikat.STOP"
        const val ACTION_STOP_RING = "com.example.pikat.STOP_RING"
        private const val CH = "track"
        private const val ID = 7
        /** The service is on (recording a trip or watching fences). */
        @Volatile var running = false
        /** Specifically recording a trip. */
        @Volatile var recording = false
        /** Watch mode with "find my device" on (reports position, can be rung). */
        @Volatile var finding = false

        fun start(ctx: Context, name: String) {
            val i = Intent(ctx, TrackService::class.java).putExtra("name", name)
            if (android.os.Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun watch(ctx: Context) {
            val i = Intent(ctx, TrackService::class.java).putExtra("watch", true)
            if (android.os.Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun find(ctx: Context) {
            val i = Intent(ctx, TrackService::class.java).putExtra("watch", true).putExtra("find", true)
            if (android.os.Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) { ctx.startService(Intent(ctx, TrackService::class.java).setAction(ACTION_STOP)) }
    }
}

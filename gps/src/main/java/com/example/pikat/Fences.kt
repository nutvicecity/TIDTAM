package com.example.pikat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.Location
import java.util.concurrent.ConcurrentHashMap

/**
 * Geofences: circles (centre + radius) that raise an "enter" / "exit" event when the phone crosses them.
 * Works only while [TrackService] runs (recording a trip or "watching"), so it follows the same consent rule as the
 * rest of the app: nothing is checked unless the user started it, and the notification stays visible.
 */
object FenceMonitor {
    const val MIN_RADIUS = 50.0
    const val MAX_RADIUS = 50_000.0
    private const val CH = "fence"
    /** A crossing must be seen on this many fixes in a row before it counts (filters GPS jumps at the edge). */
    private const val CONFIRM = 2
    private val streak = ConcurrentHashMap<String, Int>()

    fun distance(f: Fence, lat: Double, lng: Double): Float {
        val r = FloatArray(1)
        Location.distanceBetween(lat, lng, f.lat, f.lng, r)
        return r[0]
    }

    /** Entering is judged on the centre, leaving needs the fix to be clearly outside (radius + accuracy) so the edge does not flicker. */
    fun isInside(f: Fence, d: Float, acc: Float): Boolean =
        if (f.inside == 1) d <= f.radius + minOf(acc, 50f) else d <= f.radius

    /** @return true when at least one event was raised (the caller then syncs soon). */
    fun check(ctx: Context, loc: Location): Boolean {
        val acc = if (loc.hasAccuracy()) loc.accuracy else 0f
        if (acc > 100f) return false
        val db = Db.get(ctx)
        var raised = false
        for (f in db.activeFences()) {
            val inside = isInside(f, distance(f, loc.latitude, loc.longitude), acc)
            val now = if (inside) 1 else 0
            when {
                f.inside == -1 -> { db.setInside(f.id, now); streak.remove(f.id) }      // first look: just learn where we are
                f.inside == now -> streak.remove(f.id)
                else -> {
                    val n = (streak[f.id] ?: 0) + 1
                    if (n < CONFIRM) { streak[f.id] = n; continue }
                    streak.remove(f.id)
                    db.setInside(f.id, now)
                    val kind = if (now == 1) "enter" else "exit"
                    db.addFenceEvent(FenceEvent(newId(), f.id, f.name, kind, System.currentTimeMillis(), loc.latitude, loc.longitude, false))
                    raised = true
                    if ((now == 1 && f.onEnter) || (now == 0 && f.onExit)) notify(ctx, f, kind)
                }
            }
        }
        return raised
    }

    fun forget() = streak.clear()

    private fun notify(ctx: Context, f: Fence, kind: String) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (android.os.Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, "การเข้า-ออกพื้นที่", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 3, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = if (android.os.Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, CH) else @Suppress("DEPRECATION") Notification.Builder(ctx)
        val name = f.name.ifBlank { "พื้นที่" }
        nm.notify(("fence" + f.id + kind + System.currentTimeMillis()).hashCode(),
            b.setContentTitle(if (kind == "enter") "➡ เข้าพื้นที่ $name" else "⬅ ออกจากพื้นที่ $name")
                .setContentText(fmtTime(System.currentTimeMillis()))
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setAutoCancel(true).setContentIntent(open).build())
    }
}

package com.example.pikat

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.io.File

object Geo {
    @SuppressLint("MissingPermission")
    fun hasFix(ctx: Context) = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** One position: waits up to [timeoutMs] for a good GPS fix (<= 15 m), otherwise returns the best seen. Call on the main thread. */
    @SuppressLint("MissingPermission")
    fun fix(ctx: Context, timeoutMs: Long, cb: (Location?) -> Unit) {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val h = Handler(Looper.getMainLooper())
        var best: Location? = null
        var done = false
        lateinit var l: LocationListener
        fun finish() {
            if (done) return
            done = true
            runCatching { lm.removeUpdates(l) }
            h.removeCallbacksAndMessages(null)
            cb(best)
        }
        l = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                val b = best
                if (b == null || loc.accuracy < b.accuracy) best = loc
                if (loc.accuracy <= 15f) finish()
            }
            @Deprecated("old API") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        runCatching {
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (lm.isProviderEnabled(p)) {
                    lm.requestLocationUpdates(p, 0L, 0f, l, Looper.getMainLooper())
                    val last = lm.getLastKnownLocation(p)
                    if (last != null && System.currentTimeMillis() - last.time < 60_000 && (best == null || last.accuracy < best!!.accuracy)) best = last
                }
            }
        }
        h.postDelayed({ finish() }, timeoutMs)
    }
}

object Gpx {
    fun write(ctx: Context, trip: Trip, pts: List<Pt>): File {
        val esc = { s: String -> s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;") }
        val iso = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        val dir = File(ctx.cacheDir, "gpx").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val f = File(dir, "pikat-${trip.started / 1000}.gpx")
        f.bufferedWriter().use { w ->
            w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"Pikat Doe\" xmlns=\"http://www.topografix.com/GPX/1/1\"><trk><name>${esc(trip.name)}</name><trkseg>\n")
            for (p in pts) {
                w.write("<trkpt lat=\"${p.lat}\" lon=\"${p.lng}\">")
                if (p.alt != null) w.write("<ele>${p.alt}</ele>")
                w.write("<time>${iso.format(java.util.Date(p.t))}</time></trkpt>\n")
            }
            w.write("</trkseg></trk></gpx>\n")
        }
        return f
    }
}

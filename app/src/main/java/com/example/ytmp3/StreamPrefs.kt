package com.example.ytmp3

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** In-app streaming choices: picture quality and audio-only listening mode (saved on the phone). */
object StreamPrefs {

    const val AUTO = 0
    val choices = intArrayOf(AUTO, 360, 480, 720)

    private const val PREFS = "stream"

    fun quality(c: Context): Int = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("quality", AUTO)

    fun setQuality(c: Context, q: Int) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("quality", q).apply()
    }

    fun audioOnly(c: Context): Boolean = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("audioOnly", false)

    fun setAudioOnly(c: Context, on: Boolean) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("audioOnly", on).apply()
    }

    /** Highest picture height to stream: Auto = 480p on Wi-Fi, 360p on mobile data. */
    fun maxHeight(c: Context): Int {
        val q = quality(c)
        return if (q != AUTO) q else if (onWifi(c)) 480 else 360
    }

    fun label(c: Context): String =
        if (quality(c) == AUTO) "อัตโนมัติ (${maxHeight(c)}p)" else "${quality(c)}p"

    fun next(c: Context): Int {
        val i = choices.indexOf(quality(c)).coerceAtLeast(0)
        return choices[(i + 1) % choices.size]
    }

    private fun onWifi(c: Context): Boolean = runCatching {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }.getOrDefault(false)
}

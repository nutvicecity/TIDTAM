package com.example.ddoefb

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** In-app updates from the invite server (channel "fbdl"): ask for a newer build, download it, hand it to the installer. */
object Updater {

    private const val CHECK_EVERY_MS = 3L * 3600 * 1000
    @Volatile private var busy = false

    fun checkAndPrompt(activity: Activity, manual: Boolean = false) {
        val prefs = activity.getSharedPreferences("updater", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!manual && now - prefs.getLong("lastCheck", 0) < CHECK_EVERY_MS) return
        if (busy) return
        busy = true
        Thread {
            val info = runCatching {
                val c = URL("${BuildConfig.SERVER_URL}/api/update/fbdl").openConnection() as HttpURLConnection
                c.connectTimeout = 15_000; c.readTimeout = 20_000
                JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
            }
            prefs.edit().putLong("lastCheck", now).apply()
            activity.runOnUiThread {
                busy = false
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                val o = info.getOrNull()
                val code = o?.optInt("versionCode", 0) ?: 0
                when {
                    o == null -> if (manual) activity.toast("ตรวจสอบอัปเดตไม่สำเร็จ")
                    code > BuildConfig.VERSION_CODE -> AlertDialog.Builder(activity)
                        .setTitle("มีเวอร์ชันใหม่ ${o.optString("versionName")}")
                        .setMessage(o.optString("notes").ifBlank { "ปรับปรุงการทำงาน" })
                        .setPositiveButton("อัปเดต") { _, _ -> download(activity) }
                        .setNegativeButton("ภายหลัง", null).show()
                    manual -> activity.toast("แอปเป็นเวอร์ชันล่าสุดแล้ว (${BuildConfig.VERSION_NAME})")
                }
            }
        }.start()
    }

    private fun download(activity: Activity) {
        activity.toast("กำลังดาวน์โหลดอัปเดต…")
        Thread {
            val file = File(activity.cacheDir, "update/update.apk")
            val err = runCatching {
                file.parentFile?.mkdirs(); file.delete()
                val c = URL("${BuildConfig.SERVER_URL}/api/update/fbdl/apk").openConnection() as HttpURLConnection
                c.connectTimeout = 15_000; c.readTimeout = 30_000
                c.setRequestProperty("x-channel-key", BuildConfig.CHANNEL_KEY)
                if (c.responseCode != 200) error("HTTP ${c.responseCode}")
                c.inputStream.use { i -> file.outputStream().use { i.copyTo(it) } }
            }.exceptionOrNull()
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                if (err != null) activity.toast("ดาวน์โหลดไม่สำเร็จ: ${err.message}") else install(activity, file)
            }
        }.start()
    }

    private fun install(activity: Activity, file: File) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            activity.toast("อนุญาตการติดตั้งจากแอปนี้ แล้วกดอัปเดตอีกครั้ง")
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            return
        }
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
        activity.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

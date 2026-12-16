package com.example.ytmp3

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app updates from the invite server: each flavor (admin / guest / barber) has its own
 * channel. The app asks for the latest version, downloads the APK with its own credentials
 * and hands it to the system installer (the user confirms "Install"; Android doesn't allow
 * silent installs for apps outside the Play Store).
 */
object Updater {

    class Info(val code: Int, val name: String, val notes: String, val mandatory: Boolean, val size: Long)

    private const val CHECK_EVERY_MS = 3L * 3600 * 1000
    @Volatile private var busy = false

    /** Blocking. Newer version on the server, or null. */
    fun latest(): Info? {
        val o = Api.get("/api/update/${BuildConfig.FLAVOR}")
        val code = o.optInt("versionCode", 0)
        if (code <= BuildConfig.VERSION_CODE) return null
        return Info(code, o.optString("versionName"), o.optString("notes"), o.optBoolean("mandatory"), o.optLong("size"))
    }

    /**
     * Checks in the background and shows the update dialog if there is a newer version.
     * Automatic checks run at most every 3 h (always when the last check found a mandatory update).
     */
    fun checkAndPrompt(activity: Activity, manual: Boolean = false) {
        val prefs = activity.getSharedPreferences("updater", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!manual && !prefs.getBoolean("mandatory", false) && now - prefs.getLong("lastCheck", 0) < CHECK_EVERY_MS) return
        if (busy) return
        busy = true
        Thread {
            val result = runCatching { latest() }
            prefs.edit().putLong("lastCheck", now)
                .putBoolean("mandatory", result.getOrNull()?.mandatory == true).apply()
            activity.runOnUiThread {
                busy = false
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                val info = result.getOrNull()
                when {
                    info != null -> prompt(activity, info)
                    manual && result.isFailure -> activity.toast("ตรวจสอบอัปเดตไม่สำเร็จ")
                    manual -> activity.toast("แอปเป็นเวอร์ชันล่าสุดแล้ว (${BuildConfig.VERSION_NAME})")
                }
            }
        }.start()
    }

    private fun prompt(activity: Activity, info: Info) {
        val sizeMb = if (info.size > 0) " · %.0f MB".format(info.size / 1048576.0) else ""
        val b = AlertDialog.Builder(activity)
            .setTitle(if (info.mandatory) "ต้องอัปเดตแอป" else "มีเวอร์ชันใหม่ ${info.name}")
            .setMessage(
                buildString {
                    append("เวอร์ชันปัจจุบัน ${BuildConfig.VERSION_NAME} → ${info.name}$sizeMb")
                    if (info.notes.isNotBlank()) append("\n\n").append(info.notes)
                    if (info.mandatory) append("\n\nต้องอัปเดตก่อนจึงจะใช้งานต่อได้")
                }
            )
            .setPositiveButton("อัปเดต") { _, _ -> download(activity, info) }
            .setCancelable(!info.mandatory)
        if (!info.mandatory) b.setNegativeButton("ภายหลัง", null)
        else b.setNegativeButton("ออก") { _, _ -> activity.finishAffinity() }
        b.show()
    }

    private fun download(activity: Activity, info: Info) {
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val label = TextView(activity).apply { setTextColor(0xFFB0B0BC.toInt()); textSize = 13f }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24.dp, 16.dp, 24.dp, 0)
            addView(bar); addView(label)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("กำลังดาวน์โหลดอัปเดต")
            .setView(box)
            .setCancelable(false)
            .show()

        Thread {
            val file = File(activity.cacheDir, "update/update.apk")
            val result = runCatching {
                file.parentFile?.mkdirs()
                file.delete()
                val conn = URL("${BuildConfig.SERVER_URL}/api/update/${BuildConfig.FLAVOR}/apk")
                    .openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                when (BuildConfig.FLAVOR) {
                    "admin", "personal" -> conn.setRequestProperty("x-admin-key", BuildConfig.ADMIN_KEY)
                    "barber" -> conn.setRequestProperty("x-channel-key", BuildConfig.CHANNEL_KEY)
                    else -> {
                        conn.setRequestProperty("x-license-token", License.token(activity) ?: "")
                        conn.setRequestProperty("x-device", License.deviceId(activity))
                    }
                }
                if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.size
                var done = 0L
                var lastShown = -1
                conn.inputStream.use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            val pct = if (total > 0) (done * 100 / total).toInt() else 0
                            if (pct != lastShown) {
                                lastShown = pct
                                activity.runOnUiThread {
                                    bar.progress = pct
                                    label.text = "%d%% · %.0f MB".format(pct, done / 1048576.0)
                                }
                            }
                        }
                    }
                }
                if (total > 0 && done != total) error("ดาวน์โหลดไม่ครบ")
            }
            activity.runOnUiThread {
                runCatching { dialog.dismiss() }
                if (activity.isDestroyed) return@runOnUiThread
                if (result.isSuccess) install(activity, file)
                else activity.toast("ดาวน์โหลดอัปเดตไม่สำเร็จ: ${result.exceptionOrNull()?.message}")
            }
        }.start()
    }

    /** Opens the system installer; first asks for "install unknown apps" permission when needed. */
    fun install(activity: Activity, file: File) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(activity)
                .setTitle("อนุญาตการติดตั้ง")
                .setMessage("เปิด “อนุญาตจากแหล่งที่มานี้” ให้แอปนี้ แล้วกลับมากด “ติดตั้ง”")
                .setPositiveButton("ไปที่การตั้งค่า") { _, _ ->
                    activity.startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
                    )
                    // Ask again when the user is back.
                    AlertDialog.Builder(activity)
                        .setTitle("พร้อมติดตั้ง")
                        .setPositiveButton("ติดตั้ง") { _, _ -> install(activity, file) }
                        .setNegativeButton("ยกเลิก", null)
                        .show()
                }
                .setNegativeButton("ยกเลิก", null)
                .show()
            return
        }
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
        activity.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

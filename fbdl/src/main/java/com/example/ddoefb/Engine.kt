package com.example.ddoefb

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import android.os.Handler
import android.os.Looper
import android.net.Uri
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.util.concurrent.Executors

/** A problem the user can understand (private video, bad link, no internet…). */
class FbException(message: String, val detail: String = "") : Exception(message)

/** yt-dlp wrapper for Facebook links: one-time setup, video details, error explanations. */
object Engine {

    private val setup = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val waiting = mutableListOf<(Throwable?) -> Unit>()

    @Volatile var ready = false
        private set
    @Volatile private var error: Throwable? = null
    private var started = false

    fun init(context: Context, done: (Throwable?) -> Unit) {
        synchronized(this) {
            if (ready || error != null) {
                val e = error
                main.post { done(e) }
                return
            }
            waiting += done
            if (started) return
            started = true
        }
        val app = context.applicationContext
        setup.execute {
            try {
                YoutubeDL.getInstance().init(app)
                FFmpeg.getInstance().init(app)
                ready = true
            } catch (e: Throwable) {
                error = e
            }
            val callbacks = synchronized(this) { waiting.toList().also { waiting.clear() } }
            main.post { callbacks.forEach { it(error) } }
            if (ready) autoUpdate(app)
        }
    }

    /** Facebook changes its pages often; keep yt-dlp current (at most once a day). */
    private fun autoUpdate(app: Context) {
        val prefs = app.getSharedPreferences("app", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong("lastUpdate", 0L) < 24L * 3600 * 1000) return
        try { update(app) } catch (_: Exception) { }
    }

    /** True when yt-dlp was never updated on this phone (the one inside the app can be old). */
    fun neverUpdated(context: Context): Boolean =
        context.getSharedPreferences("app", Context.MODE_PRIVATE).getLong("lastUpdate", 0L) == 0L

    /** False right after an update attempt, so a failing link can't trigger update loops. */
    fun canUpdateNow(context: Context): Boolean =
        System.currentTimeMillis() - context.getSharedPreferences("app", Context.MODE_PRIVATE).getLong("lastUpdate", 0L) > 20 * 60_000L

    /** Blocking. True when a newer yt-dlp was installed. */
    @Synchronized
    fun update(context: Context): Boolean {
        val status = YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel._STABLE)
        context.getSharedPreferences("app", Context.MODE_PRIVATE).edit().putLong("lastUpdate", System.currentTimeMillis()).apply()
        return status == YoutubeDL.UpdateStatus.DONE
    }

    /** Blocking: asks yt-dlp itself, so it works even before the first update. */
    fun version(context: Context): String =
        runCatching { YoutubeDL.getInstance().execute(YoutubeDLRequest(emptyList<String>()).apply { addOption("--version") }).out.trim() }
            .getOrNull()?.takeIf { it.isNotBlank() && it.length < 30 }
            ?: YoutubeDL.getInstance().versionName(context.applicationContext)
            ?: YoutubeDL.getInstance().version(context.applicationContext) ?: "-"

    fun cancelProcess(processId: String) {
        YoutubeDL.getInstance().destroyProcessById(processId)
    }

    class Info(
        val url: String,
        val title: String,
        val uploader: String,
        val durationSec: Long,
        val thumbnail: String,
        /** Picture heights that exist (e.g. 720, 360), highest first; empty when only one unnamed quality. */
        val heights: List<Int>,
    )

    // ---- links ---------------------------------------------------------------------------

    private val hostRe = Regex("""^(?:[a-z0-9-]+\.)*(?:facebook\.com|fb\.watch|fb\.com)$""", RegexOption.IGNORE_CASE)

    /** The first Facebook link inside some text (a pasted link, or the text Facebook's Share menu sends). */
    fun extractLink(text: String?): String? {
        if (text.isNullOrBlank()) return null
        for (m in Regex("""https?://[^\s"'<>]+""").findAll(text)) {
            val url = m.value.trimEnd('.', ',', ')', ']', '!', '?')
            val host = runCatching { Uri.parse(url).host }.getOrNull() ?: continue
            if (hostRe.matches(host)) return url
        }
        return null
    }

    private const val BROWSER_UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    /**
     * Facebook "share" and fb.watch links are redirects. Follow them, so yt-dlp gets the real video page
     * and we can tell when the link only leads to a login page (= not public).
     */
    private fun resolve(url: String): String {
        if (!url.contains("/share/") && !url.contains("fb.watch")) return url
        val finalUrl = runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = true
            c.connectTimeout = 10_000; c.readTimeout = 10_000
            c.setRequestProperty("User-Agent", BROWSER_UA)
            c.responseCode
            val u = c.url.toString()
            c.disconnect()
            u
        }.getOrNull() ?: return url
        if (Regex("""facebook\.com/(?:login|checkpoint)""", RegexOption.IGNORE_CASE).containsMatchIn(finalUrl)) throw FbException(PRIVATE_MSG, "ลิงก์พาไปหน้าเข้าสู่ระบบ Facebook")
        return if (extractLink(finalUrl) != null) finalUrl else url
    }

    private const val PRIVATE_MSG = "ดาวน์โหลดวีดีโอนี้ไม่ได้ เพราะ Facebook ไม่ให้ดูถ้าไม่ได้ล็อกอิน (วีดีโอส่วนตัว / เฉพาะเพื่อน / ในกลุ่มปิด หรือถูกลบแล้ว)\n\nลองเปิดลิงก์นี้ในเบราว์เซอร์แบบไม่ล็อกอิน (โหมดไม่ระบุตัวตน) ถ้าเปิดดูวีดีโอไม่ได้ แปลว่าแอปนี้ดาวน์โหลดไม่ได้ เพราะรองรับเฉพาะวีดีโอสาธารณะ"

    /** Errors that usually mean "yt-dlp is out of date" rather than "the video is private". */
    fun looksOutdated(raw: String): Boolean {
        val m = raw.lowercase()
        return "no video found" in m || "unable to extract" in m || "cannot parse data" in m || "unsupported url" in m ||
            "please report this issue" in m || "no video formats" in m
    }

    // ---- details ---------------------------------------------------------------------------

    /** Blocking. Details of one video; throws [FbException] with a message fit for the user. */
    fun info(url: String): Info {
        val request = YoutubeDLRequest(resolve(url)).apply {
            addOption("--no-playlist")
            addOption("--dump-single-json")
            addOption("--skip-download")
            addOption("--no-warnings")
        }
        val out = try {
            YoutubeDL.getInstance().execute(request).out
        } catch (e: Exception) {
            val raw = e.message ?: ""
            throw FbException(explain(raw), raw.lines().lastOrNull { it.isNotBlank() }?.removePrefix("ERROR:")?.trim().orEmpty().take(300))
        }
        var j = runCatching { JSONObject(out) }.getOrNull() ?: throw FbException("อ่านข้อมูลวีดีโอไม่ได้ ลองอัปเดตตัวดึงวีดีโอแล้วลองใหม่")
        // A post with several videos: take the first one.
        j.optJSONArray("entries")?.let { arr -> if (arr.length() > 0) j = arr.optJSONObject(0) ?: j }
        val heights = sortedSetOf<Int>(Comparator { a, b -> b.compareTo(a) })
        j.optJSONArray("formats")?.let { f ->
            for (i in 0 until f.length()) {
                val o = f.optJSONObject(i) ?: continue
                val h = o.optInt("height", 0)
                val v = o.optString("vcodec", "")
                if (h > 0 && v != "none") heights += h
            }
        }
        fun str(key: String) = if (j.isNull(key)) "" else j.optString(key)
        val title = str("title").ifBlank { str("description").lines().firstOrNull().orEmpty() }.ifBlank { "วีดีโอ Facebook" }
        return Info(
            url = url,
            title = title.take(150),
            uploader = listOf("uploader", "channel", "uploader_id").map { str(it) }.firstOrNull { it.isNotBlank() } ?: "",
            durationSec = j.optDouble("duration", 0.0).let { if (it.isNaN()) 0L else it.toLong() },
            thumbnail = str("thumbnail"),
            heights = heights.toList(),
        )
    }

    fun explain(raw: String): String {
        val m = raw.lowercase()
        val last = raw.lines().lastOrNull { it.isNotBlank() }?.removePrefix("ERROR:")?.trim().orEmpty()
        return when {
            "unsupported url" in m -> "ลิงก์นี้ไม่ใช่วีดีโอ Facebook ที่รองรับ"
            "login" in m || "log in" in m || "logged-in" in m || "logged in" in m || "cookies" in m || "cannot parse data" in m ||
                "registered users" in m || "private" in m || "isn't available" in m || "not available" in m ||
                "no video found" in m || "no video formats" in m -> PRIVATE_MSG
            "unable to download" in m || "timed out" in m || "temporary failure" in m || "network" in m || "connection" in m ->
                "เชื่อมต่ออินเทอร์เน็ตไม่ได้ ตรวจสอบสัญญาณแล้วลองใหม่"
            else -> last.ifEmpty { "ดึงข้อมูลวีดีโอไม่สำเร็จ" }.take(200)
        }
    }
}

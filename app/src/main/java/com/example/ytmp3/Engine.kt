package com.example.ytmp3

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.util.concurrent.Executors

/** A YouTube video as shown in search results / the player screen. */
data class Video(
    val id: String,
    val title: String,
    val channel: String,
    val durationSec: Long,
    val views: Long,
    /** content:// uri of an audio file on this phone (then [id] starts with "dev:"); null for YouTube videos. */
    val localUri: String? = null,
) {
    val url get() = "https://www.youtube.com/watch?v=$id"
    val thumbnail get() = if (localUri != null) "" else "https://i.ytimg.com/vi/$id/mqdefault.jpg"
}

/** yt-dlp wrapper: one-time setup, search, video info and stream URLs. */
object Engine {

    private val setup = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val waiting = mutableListOf<(Throwable?) -> Unit>()

    @Volatile var ready = false
        private set
    @Volatile private var error: Throwable? = null
    private var started = false

    /** Starts initialisation once; [done] runs on the main thread when it finishes. */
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

    /** YouTube changes often; keep yt-dlp current (at most once a day). */
    private fun autoUpdate(app: Context) {
        val prefs = app.getSharedPreferences("app", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong("lastUpdate", 0L) < 24L * 3600 * 1000) return
        try {
            update(app)
        } catch (_: Exception) {
        }
    }

    /** Blocking. Returns true if a new version was installed. */
    fun update(context: Context): Boolean {
        val status = YoutubeDL.getInstance()
            .updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel._STABLE)
        context.getSharedPreferences("app", Context.MODE_PRIVATE).edit()
            .putLong("lastUpdate", System.currentTimeMillis()).apply()
        return status == YoutubeDL.UpdateStatus.DONE
    }

    fun version(context: Context): String =
        YoutubeDL.getInstance().versionName(context.applicationContext)
            ?: YoutubeDL.getInstance().version(context.applicationContext)
            ?: "-"

    /**
     * Blocking. A YouTube link returns that video (or the playlist's videos);
     * anything else is a YouTube search.
     */
    fun search(query: String, processId: String? = null): List<Video> {
        val target = extractUrl(query) ?: "ytsearch25:$query"
        val request = YoutubeDLRequest(target).apply {
            addOption("--flat-playlist")
            addOption("--dump-single-json")
            addOption("--no-warnings")
        }
        val json = JSONObject(YoutubeDL.getInstance().execute(request, processId).out)
        val entries = json.optJSONArray("entries")
            ?: return listOfNotNull(parseVideo(json))
        return (0 until entries.length()).mapNotNull { parseVideo(entries.optJSONObject(it)) }
    }

    /** Blocking. Full details for one video. */
    fun info(url: String): Video? {
        val request = YoutubeDLRequest(url).apply {
            addOption("--no-playlist")
            addOption("--dump-single-json")
            addOption("--skip-download")
            addOption("--no-warnings")
        }
        return parseVideo(JSONObject(YoutubeDL.getInstance().execute(request).out))
    }

    /**
     * Blocking. Direct stream URL(s) for in-app playback, up to 720p H.264:
     * either one muxed URL, or a video URL and an audio URL to be merged.
     */
    fun streamUrls(url: String, processId: String? = null, maxHeight: Int = 480, audioOnly: Boolean = false): List<String> {
        val request = YoutubeDLRequest(url).apply {
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption(
                "-f",
                if (audioOnly) "ba[ext=m4a][protocol^=http]/ba[protocol^=http]/b[ext=mp4][protocol^=http]/b[protocol^=http]"
                else "bv*[height<=$maxHeight][fps<=30][vcodec^=avc1][protocol^=http]+ba[ext=m4a][protocol^=http]" +
                    "/bv*[height<=$maxHeight][vcodec^=avc1][protocol^=http]+ba[ext=m4a][protocol^=http]" +
                    (if (Codecs.canDecode("video/x-vnd.on2.vp9")) "/bv*[height<=$maxHeight][vcodec^=vp][protocol^=http]+ba[protocol^=http]" else "") +
                    "/b[height<=$maxHeight][ext=mp4][protocol^=http]/b[ext=mp4][protocol^=http]/b[protocol^=http]"
            )
            addOption("-g")
        }
        return YoutubeDL.getInstance().execute(request, processId).out
            .lines().map { it.trim() }.filter { it.startsWith("http") }
    }

    fun cancel(processId: String) {
        YoutubeDL.getInstance().destroyProcessById(processId)
    }

    private fun parseVideo(o: JSONObject?): Video? {
        o ?: return null
        val id = o.optString("id").takeIf { it.length == 11 } ?: return null
        val title = o.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: return null
        val channel = listOf("channel", "uploader").map { o.optString(it) }
            .firstOrNull { it.isNotBlank() && it != "null" } ?: ""
        return Video(
            id = id,
            title = title,
            channel = channel,
            durationSec = o.optDouble("duration", 0.0).let { if (it.isNaN()) 0L else it.toLong() },
            views = o.optLong("view_count", 0L),
        )
    }

    fun extractUrl(text: String): String? = Regex("""https?://\S+""").find(text)?.value
}

fun formatDuration(sec: Long): String {
    if (sec <= 0) return ""
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatViews(n: Long): String = when {
    n <= 0 -> ""
    n >= 1_000_000_000 -> "%.1fB views".format(n / 1e9)
    n >= 1_000_000 -> "%.1fM views".format(n / 1e6)
    n >= 1_000 -> "%.1fK views".format(n / 1e3)
    else -> "$n views"
}.replace(".0", "").replace(" views", " ครั้ง").let { if (it.isEmpty()) it else "ดู $it" }

package com.example.ytmp3

import android.content.Context
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import java.util.concurrent.Executors

/**
 * Skips fixed intros at the start of videos from specific channels.
 * A channel matches by its @handle (resolved once to its channel ID) or by its name.
 */
object SkipIntro {

    private class Rule(val handle: String, val seconds: Int)

    /** GMM KARAOKE (@gmmkaraoke): 14 s intro before every karaoke song. */
    private val rules = listOf(Rule("gmmkaraoke", 14))

    private val pool = Executors.newSingleThreadExecutor()
    @Volatile private var channelIds: Map<String, String> = emptyMap()
    @Volatile private var loaded = false

    /** Loads cached channel IDs and resolves missing ones in the background (via NewPipe). */
    private var app: Context? = null

    fun prepare(context: Context) {
        app = context.applicationContext
        val prefs = context.applicationContext.getSharedPreferences("skip_intro", Context.MODE_PRIVATE)
        if (!loaded) {
            channelIds = rules.mapNotNull { r -> prefs.getString(r.handle, null)?.let { r.handle to it } }.toMap()
            loaded = true
        }
        val missing = rules.filter { it.handle !in channelIds }
        if (missing.isEmpty()) return
        pool.execute {
            for (r in missing) {
                val id = runCatching {
                    FastExtractor.ensureInit()
                    ChannelInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/@${r.handle}").id
                }.getOrNull() ?: continue
                prefs.edit().putString(r.handle, id).apply()
                channelIds = channelIds + (r.handle to id)
            }
        }
    }

    /** Milliseconds to skip at the start of [video], or 0. */
    fun skipMs(video: Video, uploaderUrl: String?): Long {
        // Add-on: only on devices where "skip intro" is unlocked (always in the admin app).
        val ctx = app ?: return 0L
        if (!Addons.isUnlocked(ctx, Addons.SKIP_INTRO)) return 0L
        val name = video.channel.lowercase().filter { it.isLetterOrDigit() }
        val rule = rules.firstOrNull { r ->
            name.contains(r.handle) ||
                (uploaderUrl != null && (
                    uploaderUrl.contains("/@${r.handle}", ignoreCase = true) ||
                        channelIds[r.handle]?.let { uploaderUrl.contains(it) } == true
                    ))
        } ?: return 0L
        val ms = rule.seconds * 1000L
        // Don't skip into (or past) the end of very short videos.
        return if (video.durationSec > 0 && video.durationSec * 1000 <= ms + 5_000) 0L else ms
    }
}

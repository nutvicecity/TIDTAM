package com.example.ytmp3

import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fast path using NewPipe Extractor (pure Java, runs in-process): no Python start-up,
 * so search and stream lookup take ~1–3 s instead of ~5–15 s with yt-dlp.
 * Callers fall back to [Engine] (yt-dlp) when this throws.
 */
object FastExtractor {

    const val BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    @Volatile private var initialised = false

    fun ensureInit() {
        if (initialised) return
        synchronized(this) {
            if (!initialised) {
                NewPipe.init(HttpDownloader)
                initialised = true
            }
        }
    }

    /** Blocking. YouTube search (videos only). */
    fun search(query: String): List<Video> {
        ensureInit()
        val service = ServiceList.YouTube
        val handler = service.searchQHFactory.fromQuery(
            query, listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), ""
        )
        return toVideos(SearchInfo.getInfo(service, handler).relatedItems)
    }

    private fun toVideos(items: List<*>?): List<Video> = (items ?: emptyList<Any>())
        .filterIsInstance<StreamInfoItem>()
        .filter { it.streamType == StreamType.VIDEO_STREAM }
        .mapNotNull { item ->
            val id = videoId(item.url) ?: return@mapNotNull null
            Video(
                id = id,
                title = item.name ?: return@mapNotNull null,
                channel = item.uploaderName ?: "",
                durationSec = item.duration.coerceAtLeast(0),
                views = item.viewCount.coerceAtLeast(0),
            )
        }

    /** Related videos ("up next" on YouTube) of a video; cached from [streamUrls]. Blocking. */
    fun related(video: Video): List<Video> {
        relatedVideos[video.id]?.let { return it }
        ensureInit()
        val list = toVideos(StreamInfo.getInfo(ServiceList.YouTube, video.url).relatedItems)
        relatedVideos[video.id] = list
        return list
    }

    private val relatedVideos = java.util.concurrent.ConcurrentHashMap<String, List<Video>>()

    /** Blocking. Details for one video link. */
    fun info(url: String): Video? {
        ensureInit()
        val info = StreamInfo.getInfo(ServiceList.YouTube, url)
        val id = videoId(info.url) ?: videoId(url) ?: return null
        return Video(id, info.name, info.uploaderName ?: "", info.duration, info.viewCount)
    }

    /**
     * Blocking. Progressive HTTP stream URL(s) for in-app playback, up to 720p:
     * an H.264 video-only stream + an M4A audio stream (merged by the player),
     * or a single muxed MP4 when that's all there is.
     */
    fun streamUrls(url: String, maxHeight: Int = 480, audioOnly: Boolean = false): List<String> {
        ensureInit()
        val info = StreamInfo.getInfo(ServiceList.YouTube, url)
        videoId(url)?.let { id ->
            info.uploaderUrl?.let { uploaderUrls[id] = it }
            relatedVideos[id] = toVideos(info.relatedItems)
        }

        val audio = info.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.format == MediaFormat.M4A }
            .maxByOrNull { it.averageBitrate }

        // Listening mode: only the audio stream (~128 kbps instead of 1-3 Mbps of picture).
        if (audioOnly && audio != null) {
            videoId(url)?.let { pickedLabel[it] = "เสียงอย่างเดียว" }
            return listOf(audio.content)
        }

        // Video-only stream up to [maxHeight] in a codec this phone can decode: H.264 first (works
        // everywhere), else VP9, else AV1 (some newer uploads have no H.264 at all). 30 fps is
        // preferred over 60 fps: the same height needs about 1.5x less data.
        val playable = info.videoOnlyStreams.filter {
            it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.height in 1..maxHeight
        }
        val video = codecPreference.firstNotNullOfOrNull { (prefixes, mime) ->
            if (!Codecs.canDecode(mime)) null
            else {
                val ofCodec = playable.filter { s -> prefixes.any { (s.codec ?: "").lowercase().startsWith(it) } }
                val pool = ofCodec.filter { it.fps <= 30 }.ifEmpty { ofCodec }
                pool.maxByOrNull { it.height * 1000 + it.fps }
            }
        }

        if (video != null && audio != null) {
            videoId(url)?.let { pickedLabel[it] = "${video.height}p${video.fps}" }
            return listOf(video.content, audio.content)
        }

        val muxedAll = info.videoStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.format == MediaFormat.MPEG_4 }
        val muxed = muxedAll.filter { it.height <= maxHeight }.maxByOrNull { it.height } ?: muxedAll.maxByOrNull { it.height }
        if (muxed != null) {
            videoId(url)?.let { pickedLabel[it] = "${muxed.height}p รวม" }
            return listOf(muxed.content)
        }

        throw IllegalStateException("no progressive stream")
    }

    /** What [streamUrls] picked for a video id (e.g. "480p30", "เสียงอย่างเดียว"), for the stream info line. */
    val pickedLabel = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Channel URL (".../channel/UC...") of videos looked up by [streamUrls], by video id. */
    private val uploaderUrls = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun uploaderUrlOf(videoId: String): String? = uploaderUrls[videoId]

    private val codecPreference = listOf(
        listOf("avc1", "avc3") to "video/avc",
        listOf("vp9", "vp09") to "video/x-vnd.on2.vp9",
        listOf("av01") to "video/av01",
    )

    private fun videoId(url: String?): String? =
        url?.let { Regex("""(?:v=|youtu\.be/|shorts/|embed/)([A-Za-z0-9_-]{11})""").find(it)?.groupValues?.get(1) }

    /** Minimal NewPipe [Downloader] on HttpURLConnection. */
    private object HttpDownloader : Downloader() {
        override fun execute(request: Request): Response {
            val conn = URL(request.url()).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.instanceFollowRedirects = true
                conn.requestMethod = request.httpMethod()
                conn.setRequestProperty("User-Agent", BROWSER_UA)
                request.headers().forEach { (name, values) ->
                    values.forEachIndexed { i, v ->
                        if (i == 0) conn.setRequestProperty(name, v) else conn.addRequestProperty(name, v)
                    }
                }
                request.dataToSend()?.let { body ->
                    conn.doOutput = true
                    conn.outputStream.use { it.write(body) }
                }
                val code = conn.responseCode
                if (code == 429) {
                    throw ReCaptchaException("reCaptcha Challenge requested", request.url())
                }
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                val body = stream?.use { it.readBytes().toString(Charsets.UTF_8) }
                val headers = conn.headerFields.filterKeys { it != null }
                return Response(code, conn.responseMessage, headers, body, conn.url.toString())
            } finally {
                conn.disconnect()
            }
        }
    }
}

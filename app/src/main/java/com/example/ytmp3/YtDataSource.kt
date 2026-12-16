package com.example.ytmp3

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.util.concurrent.atomic.AtomicInteger

/**
 * HTTP data source for YouTube stream URLs from [FastExtractor], sending requests the
 * way YouTube's own clients do (as NewPipe does): POST with a tiny body, a request
 * counter (`rn`), and client-matching headers. Without this YouTube may reject or
 * throttle the stream.
 */
@OptIn(UnstableApi::class)
object YtDataSource {

    private val POST_BODY = byteArrayOf(0x78, 0)

    fun factory(): DataSource.Factory {
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setKeepPostFor302Redirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
        val requestNumber = AtomicInteger(0)
        return ResolvingDataSource.Factory(http) { spec -> resolve(spec, requestNumber) }
    }

    private fun resolve(spec: DataSpec, requestNumber: AtomicInteger): DataSpec {
        if (spec.uri.path?.startsWith("/videoplayback") != true) return spec
        var url = spec.uri.toString()
        if (!url.contains("&rn=")) url += "&rn=" + requestNumber.incrementAndGet()

        val headers = HashMap(spec.httpRequestHeaders)
        headers["User-Agent"] = FastExtractor.BROWSER_UA
        if (YoutubeParsingHelper.isWebStreamingUrl(url)) {
            headers["Origin"] = "https://www.youtube.com"
            headers["Referer"] = "https://www.youtube.com"
            headers["Sec-Fetch-Dest"] = "empty"
            headers["Sec-Fetch-Mode"] = "cors"
            headers["Sec-Fetch-Site"] = "cross-site"
        } else if (YoutubeParsingHelper.isVisionOsStreamingUrl(url)) {
            headers["User-Agent"] = YoutubeParsingHelper.getVisionOsUserAgent(null)
        }
        headers["TE"] = "trailers"

        return spec.buildUpon()
            .setUri(Uri.parse(url))
            .setHttpRequestHeaders(headers)
            .setHttpMethod(DataSpec.HTTP_METHOD_POST)
            .setHttpBody(POST_BODY)
            .build()
    }
}

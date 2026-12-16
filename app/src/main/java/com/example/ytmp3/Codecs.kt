package com.example.ytmp3

import android.media.MediaCodecList

/** Which video codecs this phone can decode (cached). */
object Codecs {
    private val decoders: Set<String> by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder }
                .flatMap { it.supportedTypes.map(String::lowercase) }
                .toSet()
        }.getOrDefault(setOf("video/avc"))
    }

    fun canDecode(mime: String) = mime.lowercase() in decoders
}

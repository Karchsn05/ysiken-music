package com.ysiken.music.core.network.parser

import com.ysiken.music.domain.model.StreamFormat
import kotlinx.serialization.json.JsonObject

data class PlayerResult(
    val videoId: String,
    val title: String,
    val author: String,
    val durationSec: Long,
    val thumbnail: String,
    val formats: List<StreamFormat>,
    val ok: Boolean,
    val error: String? = null,
    /** YouTube dinlenme/görüntülenme sayısı (videoDetails.viewCount); 0 = bilinmiyor. */
    val viewCount: Long = 0,
) {
    /** Highest bitrate AAC/M4A stream — used for the lossless .m4a downloads. */
    fun bestM4a(): StreamFormat? = formats
        .filter { it.isM4a }
        .maxByOrNull { it.bitrate }

    /**
     * Klip kalite seçimi: önce muxed (tek URL, merge'siz); hiç yoksa adaptive
     * mp4 video (MergingMediaSource ile ses birleştirilir). [preferredHeight]
     * null = en iyi bitrate; aksi halde yüksekliğe en yakın. Muxed/adaptive
     * yoksa null döner (çağıran sese düşer) — sahte kalite üretilmez.
     */
    fun pickVideoFormat(preferredHeight: Int?): StreamFormat? {
        val muxed = formats.filter { it.hasVideo && it.isMuxed }
        val pool = muxed.ifEmpty {
            formats.filter { it.hasVideo && !it.isMuxed && it.mimeType.contains("mp4") }
        }
        if (pool.isEmpty()) return null
        return if (preferredHeight == null) {
            pool.maxByOrNull { it.bitrate }
        } else {
            pool.minByOrNull { kotlin.math.abs((it.height ?: 0) - preferredHeight) }
        }
    }

    /** Highest bitrate AUDIO stream — used for playback. Video formatlara düşmez. */
    fun bestPlayback(): StreamFormat? =
        formats.filter { !it.hasVideo }.maxByOrNull { it.bitrate } ?: bestM4a()
}

object PlayerParser {

    suspend fun parse(response: JsonObject, decipher: suspend (String) -> String?, deobfuscateN: (suspend (String) -> String)? = null): PlayerResult {
        val playability = response.obj("playabilityStatus")
        val status = playability?.str("status")
        if (status != "OK") {
            return PlayerResult(
                videoId = response.obj("videoDetails")?.str("videoId").orEmpty(),
                title = "", author = "", durationSec = 0, thumbnail = "",
                formats = emptyList(),
                ok = false,
                error = playability?.str("reason") ?: "Bu içerik çalınamıyor",
            )
        }

        val details = response.obj("videoDetails")
        val streaming = response.obj("streamingData")
        val formats = mutableListOf<StreamFormat>()
        // Adaptive formatlar: SES + VİDEO. Video-only formatlar (itag 137/136/135...)
        // klip modunda sesle MergingMediaSource üzerinden birleştirilir.
        for (format in streaming?.arr("adaptiveFormats").orEmpty()) {
            val formatObj = format.asObj() ?: continue
            val mimeType = formatObj.str("mimeType") ?: continue
            val isAudio = mimeType.startsWith("audio")
            val isVideo = mimeType.startsWith("video")
            if (!isAudio && !isVideo) continue

            val rawUrl = formatObj.str("url") ?: formatObj.str("signatureCipher")?.let { decipher(it) }
            if (rawUrl.isNullOrBlank()) continue
            val url = deobfuscateUrl(rawUrl, deobfuscateN)
            val playerLoudness = response.obj("playerConfig")?.obj("audioConfig")?.dbl("loudnessDb")

            formats.add(
                StreamFormat(
                    itag = formatObj.int("itag") ?: 0,
                    url = url,
                    mimeType = mimeType.substringBefore(';').trim(),
                    bitrate = formatObj.int("bitrate") ?: formatObj.long("bitrate")?.toInt() ?: 0,
                    contentLength = formatObj.long("contentLength")
                        ?: formatObj.long("approxContentLength") ?: 0,
                    loudnessDb = formatObj.dbl("loudnessDb") ?: playerLoudness,
                    hasVideo = isVideo,
                    height = formatObj.int("height"),
                )
            )
        }

        // Muxed klipler (video+ses tek URL, itag 18/22 vb.) — klip modu için
        for (format in streaming?.arr("formats").orEmpty()) {
            val formatObj = format.asObj() ?: continue
            val mimeType = formatObj.str("mimeType") ?: continue
            if (!mimeType.startsWith("video")) continue
            val rawUrl = formatObj.str("url") ?: formatObj.str("signatureCipher")?.let { decipher(it) }
            if (rawUrl.isNullOrBlank()) continue
            val url = deobfuscateUrl(rawUrl, deobfuscateN)
            val playerLoudness = response.obj("playerConfig")?.obj("audioConfig")?.dbl("loudnessDb")
            formats.add(
                StreamFormat(
                    itag = formatObj.int("itag") ?: 0,
                    url = url,
                    mimeType = mimeType.substringBefore(';').trim(),
                    bitrate = formatObj.int("bitrate") ?: formatObj.long("bitrate")?.toInt() ?: 0,
                    contentLength = formatObj.long("contentLength") ?: 0,
                    loudnessDb = formatObj.dbl("loudnessDb") ?: playerLoudness,
                    hasVideo = true,
                    height = formatObj.int("height"),
                    isMuxed = true,
                )
            )
        }

        return PlayerResult(
            videoId = details?.str("videoId").orEmpty(),
            title = details?.str("title").orEmpty(),
            author = details?.str("author").orEmpty(),
            durationSec = details?.long("lengthSeconds") ?: 0L,
            thumbnail = upgradeThumbnailQuality(
                details?.obj("thumbnail")?.arr("thumbnails")
                    ?.lastOrNull()?.asObj()?.str("url").orEmpty()
            ),
            formats = formats.sortedByDescending { it.bitrate },
            ok = formats.isNotEmpty(),
            error = if (formats.isEmpty()) "Ses akışı bulunamadı" else null,
            // "1234567" biçimli viewCount → Long (rakam dışı karakterler temizlenir)
            viewCount = details?.str("viewCount")
                ?.filter { it.isDigit() }?.toLongOrNull() ?: 0L,
        )
    }

    private val N_PARAM_REGEX = Regex("([?&]n=)([^&]+)")

    suspend fun deobfuscateUrl(
        url: String,
        deobfuscateN: (suspend (String) -> String)? = null,
    ): String {
        val nMatch = N_PARAM_REGEX.find(url) ?: return url
        val prefix = nMatch.groupValues[1]
        val nVal = nMatch.groupValues[2]
        if (nVal.isEmpty()) return url
        val resolvedN = deobfuscateN?.invoke(nVal) ?: nVal
        return url.replaceRange(nMatch.range, "$prefix$resolvedN")
    }
}
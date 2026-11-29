package com.ysiken.music.data.vk

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * VK API yanıtları için TOLERANSLI parse katmanı — kontrat testleriyle
 * korunur (VkParsingTest). VK şeması kayarsa/eksik alan gelirse uygulama
 * çökmez: bozuk satırlar sessizce atlanır, sağlamlar işlenir. Index sözleşmesi:
 *
 * al_audio.php data-audio dizisi:
 *   [0] audioId  [1] ownerId  [3] title  [4] artist  [5] duration  [13] hashes
 *   hashes "a/b/c/d/e/f" → actionHash=[2], urlHash=[5]  (reload_audio anahtarı)
 *
 * reload_audio yanıtı: data[0] = [ [audioId, ownerId, url], ... ]
 *   url "audio_api_unavailable" ise VkAudioDecoder, "index.m3u8" ise mp3'e yazılır.
 */
object VkAudioParsing {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val m3u8Regex = Regex("""/[0-9a-f]+(/audios)?/([0-9a-f]+)/index\.m3u8""")

    data class VkAudioEntry(
        val audioId: Long,
        val ownerId: Long,
        val title: String,
        val artist: String,
        val durationSec: Long,
        val actionHash: String,
        val urlHash: String,
    ) {
        val reloadId: String get() = "${ownerId}_${audioId}_${actionHash}_${urlHash}"
    }

    /** Tek data-audio satırını çözümler; bozuk/eksik satırda null (satır atlanır). */
    fun parseDataAudio(rawJson: String): VkAudioEntry? = runCatching {
        val cleanJson = rawJson
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("\\\"", "\"")
            .replace("\\/", "/")
        val arr = json.parseToJsonElement(cleanJson).jsonArray
        val audioId = arr.getOrNull(0)?.str()?.toLongOrNull() ?: return null
        val ownerId = arr.getOrNull(1)?.str()?.toLongOrNull() ?: return null
        val title = cleanHtmlText(arr.getOrNull(3)?.str().orEmpty())
        val artist = cleanHtmlText(arr.getOrNull(4)?.str().orEmpty())
        val duration = arr.getOrNull(5)?.str()?.toLongOrNull() ?: 0L

        val hashesStr = arr.getOrNull(13)?.str().orEmpty()
        val hashes = hashesStr.replace("\\/", "/").replace("\\", "").split("/")
        VkAudioEntry(
            audioId = audioId,
            ownerId = ownerId,
            title = title.ifBlank { "İsimsiz Şarkı" },
            artist = artist.ifBlank { "VK Sanatçı" },
            durationSec = duration,
            actionHash = hashes.getOrNull(2).orEmpty(),
            urlHash = hashes.getOrNull(5).orEmpty(),
        )
    }.getOrNull()

    /**
     * reload_audio yanıtını çözer: "ownerId_audioId" → çalınabilir URL.
     * Bozuk yanıt/eksik data → boş map (arayan ses fallback'ine düşer).
     */
    fun parseReloadChunk(body: String, userId: Long): Map<String, String> = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        val dataArr = root["data"]?.jsonArray?.getOrNull(0)?.jsonArray
            ?: return emptyMap()
        val result = mutableMapOf<String, String>()
        for (audioElem in dataArr) {
            val arr = audioElem.jsonArray
            val audioId = arr.getOrNull(0)?.str()?.toLongOrNull() ?: continue
            val ownerId = arr.getOrNull(1)?.str()?.toLongOrNull() ?: continue
            val rawUrl = arr.getOrNull(2)?.str().orEmpty()
            if (rawUrl.isBlank()) continue

            var finalUrl = if (rawUrl.contains("audio_api_unavailable")) {
                VkAudioDecoder.decode(rawUrl, userId)
            } else {
                rawUrl
            }
            if (finalUrl.contains("index.m3u8")) {
                finalUrl = rewriteM3u8(finalUrl)
            }
            if (finalUrl.isNotBlank()) {
                result["${ownerId}_${audioId}"] = finalUrl
            }
        }
        result
    }.getOrDefault(emptyMap())

    /** HLS index.m3u8 → doğrudan mp3 noktası (mevcut VK m3u8 yapısı sözleşmesi). */
    fun rewriteM3u8(url: String): String = m3u8Regex.replace(url, "$1/$2.mp3")

    private fun cleanHtmlText(text: String): String =
        text.replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()

    private fun JsonElement.str(): String? =
        (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
}

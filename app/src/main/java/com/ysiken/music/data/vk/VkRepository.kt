package com.ysiken.music.data.vk

import android.webkit.CookieManager
import com.ysiken.music.core.network.InnertubeClient
import com.ysiken.music.core.common.formatDuration
import com.ysiken.music.domain.model.HiFiResultItem
import com.ysiken.music.domain.model.HiFiTrack
import com.ysiken.music.domain.model.AudioFormatFilter
import com.ysiken.music.domain.model.HiFiSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLDecoder
import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class VkRepository @Inject constructor(
    private val client: InnertubeClient,
) {
    private val dataAudioRegex = Regex("""data-audio=\\?"(\[.+?\])\\?"(?:\s|>)""")

    /**
     * Searches VKontakte catalog for high quality and lossless music.
     * Uses the authentic VK Web session engine (al_audio.php + reload_audio).
     */
    suspend fun search(
        query: String,
        token: String,
        format: AudioFormatFilter,
        count: Int = 30,
    ): List<HiFiResultItem> = withContext(Dispatchers.IO) {
        val boundedCount = boundedVkSearchCount(count)
        val cleanToken = token.trim()
        val cookies = resolveCookies(cleanToken)

        // O6: arama sorgusu log'lanmaz (kişisel veri).
        Log.d("VkRepository", "search: cookiesLen=${cookies.length}, hasRemixsid=${cookies.contains("remixsid")}")

        if (cookies.isBlank()) {
            throw IllegalArgumentException("VKontakte oturumu bulunamadı. Lütfen Ayarlar'dan resmi giriş yapın.")
        }

        // Çözülemezse boş: hardcoded sahte owner_id göndermek yerine güvenli davran.
        val userId = resolveUserId(cleanToken, cookies).orEmpty()
        val searchQuery = when (format) {
            AudioFormatFilter.FLAC -> if (query.contains("flac", ignoreCase = true)) query else "$query flac"
            AudioFormatFilter.WAV -> if (query.contains("wav", ignoreCase = true)) query else "$query wav"
            AudioFormatFilter.MP3_320, AudioFormatFilter.ALL -> query
        }

        val results = searchAudio(searchQuery, cookies, userId, format, boundedCount)

        if (results.isEmpty() && (format == AudioFormatFilter.FLAC || format == AudioFormatFilter.WAV)) {
            // FLAC/WAV spesifik aramasında sonuç çıkmazsa orijinal sorguyu ara
            return@withContext searchAudio(query, cookies, userId, format, boundedCount)
        }

        results
    }

    /**
     * Searches VK music catalog via official al_audio.php endpoint.
     */
    private suspend fun searchAudio(
        query: String,
        cookies: String,
        userId: String,
        format: AudioFormatFilter,
        count: Int,
    ): List<HiFiResultItem> {
        val headers = mapOf(
            "Cookie" to cookies,
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
            "X-Requested-With" to "XMLHttpRequest",
            "Content-Type" to "application/x-www-form-urlencoded",
        )

        val formParams = mapOf(
            "al" to "1",
            "act" to "section",
            "claim" to "0",
            "is_layer" to "0",
            "owner_id" to userId,
            "section" to "search",
            "q" to query,
        )

        val responseHtml = runCatching {
            client.postForm("https://vk.com/al_audio.php", formParams, headers)
        }.recoverCatching {
            client.postForm("https://vk.ru/al_audio.php", formParams, headers)
        }.getOrElse { error ->
            // WP-09 (sınıf 1): iptal, "sunucuya bağlanılamadı" hatasına ÇEVRİLMEZ.
            if (error is kotlinx.coroutines.CancellationException) throw error
            Log.e("VkRepository", "al_audio.php failed: ${error.message}", error)
            throw IllegalStateException("VKontakte sunucusuna bağlanılamadı: ${error.message}")
        }

        if (responseHtml.contains("<!--4|") && responseHtml.contains("location.href")) {
            throw IllegalStateException("VKontakte oturumunuzun süresi dolmuş. Lütfen Ayarlar'dan yeniden giriş yapın.")
        }

        val matches = dataAudioRegex.findAll(responseHtml).map { it.groupValues[1] }.take(count).toList()
        Log.d("VkRepository", "searchAudio responseHtml len=${responseHtml.length}, matches=${matches.size}")
        if (matches.isEmpty()) {
            return emptyList()
        }

        val parsedTracks = mutableListOf<VkAudioParsing.VkAudioEntry>()
        val reloadIds = mutableListOf<String>()

        for (rawJson in matches) {
            // Toleranslı parse (VkAudioParsing): bozuk satır null döner → atlanır
            VkAudioParsing.parseDataAudio(rawJson)?.let { parsed ->
                parsedTracks.add(parsed)
                reloadIds.add(parsed.reloadId)
            }
        }

        if (reloadIds.isEmpty()) return emptyList()

        val streamUrls = runCatching {
            resolveStreamUrls(reloadIds, cookies, userId.toLongOrNull() ?: 0L, headers)
        // WP-09 (sınıf 1): CE yutulursa iptal, çözülememiş "vk:stream:" yer-tutucularıyla
        // sahte başarılı sonuç üretirdi; diğer hatalarda boş map fallback'i korunur.
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrDefault(emptyMap())
        Log.d("VkRepository", "searchAudio parsed=${parsedTracks.size}, streamsResolved=${streamUrls.size}")

        return parsedTracks.map { item ->
            val downloadUrl = streamUrls[item.reloadId] ?: "vk:stream:${item.reloadId}"
            val quality = vkAudioQuality(item.title, item.artist)

            val track = HiFiTrack(
                id = "vk:audio:${item.ownerId}_${item.audioId}",
                title = item.title,
                artist = item.artist,
                durationSec = item.durationSec,
                format = quality.format,
                qualityLabel = quality.label,
                downloadUrl = downloadUrl,
                source = HiFiSource.VK,
                sourceDetails = "VK Müzik (${quality.badge})",
            )

            HiFiResultItem(
                id = track.id,
                title = track.title,
                subtitle = "${track.artist} · ${quality.label} · ${formatDuration(item.durationSec)}",
                source = HiFiSource.VK,
                qualityBadge = quality.badge,
                isContainer = false,
                directTrack = track,
            )
        }
    }

    /**
     * Resolves single playable HTTP MP3/M3U8 stream on-demand.
     */
    suspend fun resolveStreamUrl(reloadId: String, token: String): String = withContext(Dispatchers.IO) {
        val cleanToken = token.trim()
        val cookies = resolveCookies(cleanToken)
        // userId çözülemese 0 ile devam: reload_audio yanıtı toleranslı parse edilir.
        val userId = resolveUserId(cleanToken, cookies)?.toLongOrNull() ?: 0L
        val headers = mapOf(
            "Cookie" to cookies,
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
            "X-Requested-With" to "XMLHttpRequest",
            "Content-Type" to "application/x-www-form-urlencoded",
        )
        val streamUrls = resolveStreamUrls(listOf(reloadId), cookies, userId, headers)
        streamUrls[reloadId].orEmpty()
    }

    /**
     * Resolves playable HTTP MP3 streams from reload_audio endpoint.
     */
    private suspend fun resolveStreamUrls(
        reloadIds: List<String>,
        cookies: String,
        userId: Long,
        headers: Map<String, String>,
    ): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val chunks = reloadIds.chunked(15)

        for (chunk in chunks) {
            runCatching {
                val reloadParams = mapOf(
                    "act" to "reload_audio",
                    "ids" to chunk.joinToString(","),
                )

                val body = runCatching {
                    client.postForm("https://m.vk.com/audio", reloadParams, headers)
                }.recoverCatching {
                    client.postForm("https://m.vk.ru/audio", reloadParams, headers)
                }.onFailure {
                    // WP-09 (sınıf 1): iptal chunk toleransına düşmez (aşağıdaki dış guard fırlatır).
                    if (it is kotlinx.coroutines.CancellationException) throw it
                }.getOrNull() ?: return@runCatching

                // Toleranslı parse (VkAudioParsing): bozuk yanıt → boş map → ses fallback
                val chunkMap = VkAudioParsing.parseReloadChunk(body, userId)
                for ((key, url) in chunkMap) {
                    val matchingReloadId = chunk.firstOrNull { it.startsWith("${key}_") }
                    if (matchingReloadId != null && url.isNotBlank()) {
                        result[matchingReloadId] = url
                    }
                }
            // WP-09 (sınıf 1): iç zincirden fırlayan CE burada da yutulmaz;
            // diğer chunk hatalarında tolerans (kısmi map) aynen korunur.
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }

        return result
    }

    private fun resolveCookies(token: String): String {
        val webCookies = runCatching {
            val cm = CookieManager.getInstance()
            val domains = listOf(
                "https://vk.com",
                "https://m.vk.com",
                "https://vk.ru",
                "https://m.vk.ru",
                "https://login.vk.com",
                "https://id.vk.com",
                "https://id.vk.ru"
            )
            // Domain'lerin cookie'leri aynı ada sahip anahtarlar (remixsid vb.)
            // içerir; düz birleştirme aynı cookie'yi ÇİFT gönderir ve VK sunucusu
            // oturum hataları verir. Birleşimde SON geçerli değer kazanır.
            val merged = linkedMapOf<String, String>()
            for (domain in domains) {
                for (pair in cm.getCookie(domain).orEmpty().split(";")) {
                    val part = pair.trim()
                    if (part.isBlank()) continue
                    val eq = part.indexOf('=')
                    if (eq <= 0) continue
                    merged[part.substring(0, eq).trim()] = part.substring(eq + 1).trim()
                }
            }
            merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }.getOrNull().orEmpty()

        return when {
            token.contains("remixsid") -> token
            webCookies.contains("remixsid") -> webCookies
            else -> webCookies.ifBlank { token }
        }
    }

    private fun resolveUserId(token: String, cookies: String): String? {
        val tokenMatch = Regex("""(?:VK-|user_id=)(\d+)""").find(token)?.groupValues?.getOrNull(1)
        if (!tokenMatch.isNullOrBlank()) return tokenMatch

        val cookieMatch = Regex("""(?:sui=|sua=[^#]*#|vk_id=)(\d+)""").find(cookies)?.groupValues?.getOrNull(1)
        if (!cookieMatch.isNullOrBlank()) return cookieMatch

        // Tahmin YOK: hardcoded bir userId başka kullanıcının oturumuyla istek
        // gönderilmesine yol açar; çağıran null'a güvenli davranır (boş/0).
        return null
    }

}

internal fun boundedVkSearchCount(count: Int): Int = count.coerceIn(1, 60)

internal data class VkAudioQuality(val format: String, val badge: String, val label: String)

internal fun vkAudioQuality(title: String, artist: String): VkAudioQuality {
    val isFlac = Regex("""\b(?:FLAC|Lossless)\b""", RegexOption.IGNORE_CASE)
        .containsMatchIn(title) || Regex("""\bFLAC\b""", RegexOption.IGNORE_CASE).containsMatchIn(artist)
    val isWav = Regex("""\bWAV\b""", RegexOption.IGNORE_CASE).containsMatchIn(title)
    return when {
        isFlac -> VkAudioQuality("flac", "FLAC", "FLAC (Kayıpsız)")
        isWav -> VkAudioQuality("wav", "WAV", "WAV (Ham Ses)")
        else -> VkAudioQuality("mp3", "MP3", "MP3 (bitrate bilinmiyor)")
    }
}
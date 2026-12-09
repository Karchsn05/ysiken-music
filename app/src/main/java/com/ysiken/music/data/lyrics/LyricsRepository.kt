package com.ysiken.music.data.lyrics

import android.content.Context
import androidx.compose.runtime.Immutable
import com.ysiken.music.core.common.LyricsSyncController
import com.ysiken.music.core.database.LyricsDao
import com.ysiken.music.core.database.LyricsEntity
import com.ysiken.music.core.network.InnertubeClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Immutable
data class LyricLine(val timeMs: Long, val text: String)

/** Söz araması adayı: LRCLIB'in genel `q` aramasından dönen şarkı kimliği. */
@Immutable
data class LrcTrackMatch(val trackName: String, val artistName: String)

/** Şarkının senkronize sözleri; synced yoksa düz metin fallback. */
@Immutable
data class SyncedLyrics(
    val lines: List<LyricLine>,
    val plainLyrics: String?,
) {
    /** positionMs'e göre aktif satırın indeksi (ikili arama; bulunamazsa -1). */
    fun activeLineIndex(positionMs: Long): Int =
        LyricsSyncController.lineIndexAt(lines.map { it.timeMs }, positionMs)
}

sealed interface LyricsLookupResult {
    data class Found(val lyrics: SyncedLyrics) : LyricsLookupResult
    data object NotFound : LyricsLookupResult
    data class NetworkError(val message: String? = null) : LyricsLookupResult
}

object LrcParser {
    /**
     * LRC metnini zaman damgalı satırlara çözer; bozuk satırlar atlanır.
     * "[mm:ss.xx] söz" / "[mm:ss:xxx] söz" biçimleri desteklenir.
     *
     * Çoklu damga (karaoke standardı): "[00:12.00][01:30.00] söz" — satır
     * başındaki BÜTÜN damga grupları tüketilir; her damga için AYRI satır
     * üretilir, metin = artan kısım (ham damga metne sızamaz).
     *
     * Eşzamanlı sözler aynı zaman damgasını korur. Kararlı sıralama, aynı
     * damgadaki satırların kaynak sırasını da korur.
     */
    fun parse(lrc: String): List<LyricLine> {
        if (lrc.isEmpty()) return emptyList()
        val out = ArrayList<LyricLine>()
        // Satırlar arası YENİDEN KULLANILAN damga tamponu: satır başına liste/boxing YOK.
        var timesBuf = LongArray(4)
        var globalOffsetMs = 0L
        val n = lrc.length
        var lineStart = 0
        while (lineStart <= n) {
            // Satır sınırı: '\n' veya '\r' (lineSequence ile aynı ayraç seti)
            var lineEnd = -1
            var k = lineStart
            while (k < n) {
                val c = lrc[k]
                if (c == '\n' || c == '\r') { lineEnd = k; break }
                k++
            }
            if (lineEnd < 0) lineEnd = n
            // Baş/son boşlukları kırp (trim() ile aynı alt sınır: ≤ ' ')
            var s = lineStart
            while (s < lineEnd && lrc[s] <= ' ') s++
            var e = lineEnd
            while (e > s && lrc[e - 1] <= ' ') e--

            // [offset:+/-ms] etiketini kontrol et ve ayrıştır
            if (e - s >= 9 && lrc.regionMatches(s, "[offset:", 0, 8, ignoreCase = true)) {
                val closeBracket = lrc.indexOf(']', s + 8)
                if (closeBracket in (s + 8)..e) {
                    val offsetStr = lrc.substring(s + 8, closeBracket).trim()
                    offsetStr.removePrefix("+").toLongOrNull()?.let { globalOffsetMs = it }
                }
                if (lineEnd >= n) break
                lineStart = if (lrc[lineEnd] == '\r' && lineEnd + 1 < n && lrc[lineEnd + 1] == '\n') lineEnd + 2 else lineEnd + 1
                continue
            }

            // ÖNDEKİ damgaları tüket: "[00:12.00][01:30.00] söz"
            var i = s
            var count = 0
            while (i < e && lrc[i] == '[') {
                if (count == timesBuf.size) timesBuf = timesBuf.copyOf(timesBuf.size * 2)
                val nextIndex = parseTimestamp(lrc, i, e, timesBuf, count)
                if (nextIndex < 0) break // bozuk damga: kalan metin söz sayılır (eski davranış)
                count++
                i = nextIndex
                // Damgalar arası boşluğa izin: "[00:12.00] [01:30.00] söz"
                while (i < e && lrc[i] == ' ') i++
            }
            if (count > 0) {
                val text = if (i < e) lrc.substring(i, e).trim() else ""
                for (t in 0 until count) out.add(LyricLine(timeMs = timesBuf[t], text = text))
            }
            if (lineEnd >= n) break
            lineStart = if (lrc[lineEnd] == '\r' && lineEnd + 1 < n && lrc[lineEnd + 1] == '\n') lineEnd + 2 else lineEnd + 1
        }
        if (globalOffsetMs != 0L) {
            for (idx in out.indices) {
                val line = out[idx]
                out[idx] = line.copy(timeMs = (line.timeMs + globalOffsetMs).coerceAtLeast(0L))
            }
        }
        // Kararlı sıralama → eşit damgalarda söz sırası korunur.
        out.sortBy { it.timeMs }
        return out
    }

    /**
     * Zaman damgalı satırları `[mm:ss.xx] text` (veya milisaniye hassasiyetinde `[mm:ss.xxx] text`)
     * biçiminde LRC metnine dönüştürür. `LrcParser.parse(LrcParser.format(lines))`
     * birebir aynı satırları verir.
     */
    fun format(lines: List<LyricLine>): String {
        if (lines.isEmpty()) return ""
        val sb = StringBuilder(lines.size * 32)
        for (idx in lines.indices) {
            val line = lines[idx]
            val totalMs = line.timeMs.coerceAtLeast(0L)
            val minutes = totalMs / 60_000L
            val seconds = (totalMs % 60_000L) / 1_000L
            val millis = totalMs % 1_000L
            sb.append('[')
            if (minutes < 10L) sb.append('0')
            sb.append(minutes)
            sb.append(':')
            if (seconds < 10L) sb.append('0')
            sb.append(seconds)
            sb.append('.')
            if (millis % 10L == 0L) {
                val cs = millis / 10L
                if (cs < 10L) sb.append('0')
                sb.append(cs)
            } else {
                if (millis < 100L) sb.append('0')
                if (millis < 10L) sb.append('0')
                sb.append(millis)
            }
            val cleanText = line.text.trim()
            if (cleanText.isNotEmpty()) {
                sb.append("] ")
                sb.append(cleanText)
            } else {
                sb.append(']')
            }
            if (idx < lines.lastIndex) sb.append('\n')
        }
        return sb.toString()
    }

    /**
     * "[mm:ss.xx]" / "[mm:ss:xxx]" damgasını [start, end) içinde Regex'siz çözer.
     * Başarıda sonraki karakter indeksini, hatada -1 döner. Tahsis yok; yalnız
     * ASCII rakam kabul edilir (eski regex `\d` ile birebir).
     */
    private fun parseTimestamp(
        s: String,
        start: Int,
        end: Int,
        times: LongArray,
        timeIndex: Int,
    ): Int {
        var i = start + 1 // '[' atlandı
        var minutes = 0L
        var digits = 0
        val maxMinutes = Long.MAX_VALUE / 60_000L
        while (i < end && s[i] in '0'..'9') {
            val digit = (s[i] - '0').toLong()
            if (minutes > (maxMinutes - digit) / 10L) return -1
            minutes = minutes * 10L + digit
            i++
            digits++
        }
        if (digits == 0 || i >= end || s[i] != ':') return -1
        i++
        var seconds = 0
        digits = 0
        while (i < end && digits < 2 && s[i] in '0'..'9') {
            seconds = seconds * 10 + (s[i] - '0')
            i++
            digits++
        }
        if (digits == 0) return -1
        if (seconds > 59) return -1
        var fractionMs = 0
        if (i < end && (s[i] == '.' || s[i] == ':')) {
            i++
            var fraction = 0
            digits = 0
            while (i < end && digits < 3 && s[i] in '0'..'9') {
                fraction = fraction * 10 + (s[i] - '0')
                i++
                digits++
            }
            if (digits == 0) return -1
            fractionMs = when (digits) {
                1 -> fraction * 100
                2 -> fraction * 10
                else -> fraction
            }
        }
        if (i >= end || s[i] != ']') return -1
        val minuteMs = minutes * 60_000L
        val remainderMs = seconds * 1_000L + fractionMs
        if (minuteMs > Long.MAX_VALUE - remainderMs) return -1
        times[timeIndex] = minuteMs + remainderMs
        return i + 1
    }
}

/**
 * Canlı altyazı kaynağı: LRCLIB (lrclib.net — ücretsiz, anahtar gerektirmez)
 * + Room (`lyrics` tablosu) ve yerel `.lrc` dosyası (`filesDir/lyrics/<videoId>.lrc`)
 * çift katmanlı kalıcı çevrimdışı önbellek.
 * Söz bulunamazsa null / NotFound döner; SAHTE SÖZ ÜRETİLMEZ (kullanıcı kuralı §6.5).
 */
@Singleton
class LyricsRepository @Inject constructor(
    private val innertubeClient: InnertubeClient,
    private val lyricsDao: com.ysiken.music.core.database.LyricsDao?,
    @ApplicationContext private val context: Context?,
) {
    constructor(innertubeClient: InnertubeClient) : this(innertubeClient, null, null)

    internal var lyricsDirOverride: File? = null
    internal var httpCallOverride: ((String) -> String?)? = null

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun sanitizeTitle(raw: String): String {
        return raw
            .replace(TITLE_FEATURE_REGEX, "")
            .replace(TITLE_REMIX_REGEX, "")
            .trim()
    }

    private fun sanitizeArtist(raw: String): String {
        return raw.split(ARTIST_SPLIT_REGEX).firstOrNull()?.trim() ?: raw.trim()
    }

    private companion object {
        val TITLE_FEATURE_REGEX = Regex("""(?i)\s*[\(\[](feat\.?|ft\.?|with|remix|official|video|audio|lyrics|live|extended|version|edit)[\s\S]*?[\)\]]""")
        val TITLE_REMIX_REGEX = Regex("""(?i)\s*-\s*(remix|radio edit|original mix|extended mix|official).*""")
        val ARTIST_SPLIT_REGEX = Regex("""(?i)\s+(feat\.?|ft\.?|&|,)\s+""")
    }

    private fun lrcFileFor(videoId: String): File? {
        val id = videoId.trim()
        if (id.isEmpty()) return null
        val baseDir = lyricsDirOverride ?: context?.filesDir?.let { File(it, "lyrics") } ?: return null
        return File(baseDir, "$id.lrc")
    }

    /**
     * Yerel önbellekten (önce Room `lyrics` tablosu, yoksa `filesDir/lyrics/$videoId.lrc`)
     * senkronize sözleri sıfır ağ isteğiyle okur.
     */
    suspend fun getCachedLyrics(videoId: String): SyncedLyrics? = withContext(Dispatchers.IO) {
        val id = videoId.trim()
        if (id.isEmpty()) return@withContext null

        val entity = runCatchingCancellable { lyricsDao?.byVideoId(id) }.getOrNull()
        if (entity != null) {
            val syncedText = entity.syncedLrc.orEmpty()
            val lines = if (syncedText.isNotBlank()) LrcParser.parse(syncedText) else emptyList()
            if (lines.isNotEmpty()) {
                return@withContext SyncedLyrics(
                    lines = lines,
                    plainLyrics = entity.plainLyrics,
                )
            }
        }

        val file = lrcFileFor(id)
        if (file != null && file.isFile && file.exists()) {
            val rawLrc = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            if (!rawLrc.isNullOrBlank()) {
                val lines = LrcParser.parse(rawLrc)
                if (lines.isNotEmpty()) {
                    val plain = lines.joinToString("\n") { it.text }.ifBlank { null }
                    runCatchingCancellable {
                        lyricsDao?.upsert(
                            LyricsEntity(
                                videoId = id,
                                syncedLrc = rawLrc,
                                plainLyrics = plain,
                            )
                        )
                    }
                    return@withContext SyncedLyrics(lines = lines, plainLyrics = plain)
                }
            }
        }
        null
    }

    /**
     * Sözleri hem Room `lyrics` tablosuna hem de `filesDir/lyrics/$videoId.lrc` dosyasına kaydeder.
     */
    suspend fun saveLyrics(videoId: String, lyrics: SyncedLyrics) = withContext(Dispatchers.IO) {
        val id = videoId.trim()
        if (id.isEmpty() || lyrics.lines.isEmpty()) return@withContext

        val formattedLrc = LrcParser.format(lyrics.lines)
        val plain = lyrics.plainLyrics ?: lyrics.lines.joinToString("\n") { it.text }.ifBlank { null }

        runCatchingCancellable {
            lyricsDao?.upsert(
                LyricsEntity(
                    videoId = id,
                    syncedLrc = formattedLrc,
                    plainLyrics = plain,
                    updatedAt = System.currentTimeMillis(),
                )
            )
        }

        runCatching {
            val file = lrcFileFor(id)
            if (file != null) {
                file.parentFile?.mkdirs()
                file.writeText(formattedLrc, Charsets.UTF_8)
            }
        }
    }

    /**
     * Önce yerel önbelleği (Room + `.lrc`) kontrol eder; yoksa LRCLIB'den sorgular,
     * bulursa yerel önbelleğe yazar. Ağ hatası (`IOException`) ile gerçek "söz bulunamadı"
     * durumunu ayırır (B4 çözümü).
     */
    suspend fun fetchSyncedLyricsResult(
        videoId: String,
        title: String,
        artist: String,
        durationSec: Long,
    ): LyricsLookupResult = withContext(Dispatchers.IO) {
        val id = videoId.trim()
        if (id.isNotEmpty()) {
            getCachedLyrics(id)?.let { cached ->
                return@withContext LyricsLookupResult.Found(cached)
            }
        }

        val cleanTitle = title.trim()
        if (cleanTitle.isBlank()) return@withContext LyricsLookupResult.NotFound

        val candidateQueries = mutableListOf<String>()
        // 1) Birebir arama
        candidateQueries.add(buildSearchUrl(cleanTitle, artist.trim(), durationSec))

        // 2) Temizlenmiş başlık & sanatçı araması
        val sanitizedT = sanitizeTitle(cleanTitle)
        val sanitizedA = sanitizeArtist(artist)
        if (sanitizedT != cleanTitle || sanitizedA != artist.trim()) {
            candidateQueries.add(buildSearchUrl(sanitizedT, sanitizedA, durationSec))
        }

        // 3) Genel sorgu (q=) fallback
        val fallbackQ = "$sanitizedT $sanitizedA".trim()
        if (fallbackQ.isNotBlank()) {
            candidateQueries.add("https://lrclib.net/api/search?q=" + java.net.URLEncoder.encode(fallbackQ, "UTF-8"))
        }

        var hadNetworkError = false
        var firstErrorMessage: String? = null

        for (url in candidateQueries) {
            // WP-09 (sınıf 1): sorgu gövdesi blocking execute() olduğundan
            // kooperatif iptal kontrolü sorgular arasında yapılır.
            currentCoroutineContext().ensureActive()
            when (val outcome = queryLrcLibOutcome(url, durationSec)) {
                is SingleQueryOutcome.Hit -> {
                    if (outcome.lyrics.lines.isNotEmpty()) {
                        if (id.isNotEmpty()) {
                            saveLyrics(id, outcome.lyrics)
                        }
                        return@withContext LyricsLookupResult.Found(outcome.lyrics)
                    }
                }
                is SingleQueryOutcome.Failure -> {
                    hadNetworkError = true
                    if (firstErrorMessage == null) firstErrorMessage = outcome.message
                }
                SingleQueryOutcome.Miss -> Unit
            }
        }

        if (hadNetworkError) {
            LyricsLookupResult.NetworkError(firstErrorMessage)
        } else {
            LyricsLookupResult.NotFound
        }
    }

    /**
     * İndirme sırasında (`DownloadEngine`) çağrılmak üzere; `getCachedLyrics(videoId)` varsa
     * `true`, yoksa `fetchSyncedLyricsResult` çağırıp `Found` ise `true` döner.
     */
    suspend fun prefetchAndSave(
        videoId: String,
        title: String,
        artist: String,
        durationSec: Long,
    ): Boolean = withContext(Dispatchers.IO) {
        val id = videoId.trim()
        if (id.isEmpty()) return@withContext false
        if (getCachedLyrics(id) != null) return@withContext true
        fetchSyncedLyricsResult(id, title, artist, durationSec) is LyricsLookupResult.Found
    }

    suspend fun fetchSyncedLyrics(
        title: String,
        artist: String,
        durationSec: Long,
    ): SyncedLyrics? = when (val res = fetchSyncedLyricsResult("", title, artist, durationSec)) {
        is LyricsLookupResult.Found -> res.lyrics
        else -> null
    }

    private fun buildSearchUrl(t: String, a: String, durationSec: Long): String = buildString {
        append("https://lrclib.net/api/search?")
        append("track_name=")
        append(java.net.URLEncoder.encode(t, "UTF-8"))
        if (a.isNotBlank()) {
            append("&artist_name=")
            append(java.net.URLEncoder.encode(a, "UTF-8"))
        }
        if (durationSec > 0) {
            append("&duration=")
            append(durationSec)
        }
    }

    private sealed interface SingleQueryOutcome {
        data class Hit(val lyrics: SyncedLyrics) : SingleQueryOutcome
        data object Miss : SingleQueryOutcome
        data class Failure(val message: String?) : SingleQueryOutcome
    }

    private fun queryLrcLibOutcome(url: String, durationSec: Long): SingleQueryOutcome {
        return try {
            val override = httpCallOverride
            val body = if (override != null) {
                override(url) ?: return SingleQueryOutcome.Miss
            } else {
                val request = okhttp3.Request.Builder()
                    .url(url)
                    .header("User-Agent", "YsikenMusic/1.0.0 (https://t.me/ysiken)")
                    .build()
                innertubeClient.rawClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return if (response.code >= 500 || response.code == 429) {
                            SingleQueryOutcome.Failure("HTTP ${response.code}")
                        } else {
                            SingleQueryOutcome.Miss
                        }
                    }
                    response.body?.string() ?: return SingleQueryOutcome.Miss
                }
            }
            val arr = json.parseToJsonElement(body).jsonArray
            if (arr.isEmpty()) return SingleQueryOutcome.Miss

            // Süresi en yakın ve synced lyrics'i DOLU olan kaydı seç
            var best: Pair<Int, Pair<String, String?>>? = null // diff to (synced, plain)
            for (item in arr) {
                val obj = item.jsonObject
                val synced = obj["syncedLyrics"]?.jsonPrimitive?.content.orEmpty()
                val plain = obj["plainLyrics"]?.jsonPrimitive?.content
                val dur = obj["duration"]?.jsonPrimitive?.content?.toDoubleOrNull()?.toInt() ?: 0
                if (synced.isBlank()) continue
                // durationSec 0 ise (örn. Shazam tanıma) süreyi cezalandırma (diff = 0)
                val diff = if (durationSec > 0) kotlin.math.abs(dur - durationSec.toInt()) else 0
                val current = diff to (synced to plain)
                if (best == null || current.first < best!!.first) best = current
            }
            val chosen = best?.second ?: return SingleQueryOutcome.Miss
            val lines = LrcParser.parse(chosen.first)
            if (lines.isEmpty()) return SingleQueryOutcome.Miss
            SingleQueryOutcome.Hit(SyncedLyrics(lines = lines, plainLyrics = chosen.second))
        } catch (e: IOException) {
            SingleQueryOutcome.Failure(e.message)
        } catch (_: Exception) {
            SingleQueryOutcome.Miss
        }
    }

    /**
     * SÖZDEN ŞARKI BULMA: LRCLIB genel araması (`q`) track adı, sanatçı ve
     * SÖZ metinlerinde arar — kullanıcının yazdığı söz parçasından şarkı
     * adayları (sanatçı+parça) döner. Sonra YTM aramasıyla gerçek şarkıya
     * çevrilir (SearchViewModel). Dürüst sonuç: eşleşme yoksa boş liste.
     */
    suspend fun findTracksByLyrics(query: String, limit: Int = 5): List<LrcTrackMatch> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isBlank()) return@withContext emptyList()
            runCatching {
                val request = okhttp3.Request.Builder()
                    .url("https://lrclib.net/api/search?q=" + java.net.URLEncoder.encode(q, "UTF-8"))
                    .header("User-Agent", "YsikenMusic/1.0.0 (https://t.me/ysiken)")
                    .build()
                innertubeClient.rawClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext emptyList()
                    val body = response.body?.string() ?: return@withContext emptyList()
                    val arr = json.parseToJsonElement(body).jsonArray
                    val out = mutableListOf<LrcTrackMatch>()
                    for (item in arr) {
                        val obj = item.jsonObject
                        val track = obj["trackName"]?.jsonPrimitive?.content?.trim().orEmpty()
                        val artist = obj["artistName"]?.jsonPrimitive?.content?.trim().orEmpty()
                        if (track.isBlank() || artist.isBlank()) continue
                        if (out.none { it.trackName.equals(track, true) && it.artistName.equals(artist, true) }) {
                            out.add(LrcTrackMatch(trackName = track, artistName = artist))
                        }
                        if (out.size >= limit) break
                    }
                    out
                }
            }.getOrDefault(emptyList())
        }
}

// WP-09 (sınıf 1): suspend DAO çağrılarında CancellationException yutulmaz;
// diğer hatalar eski runCatching davranışıyla yutulur (cache okuma fallback'i korunur).
private inline fun <R> runCatchingCancellable(block: () -> R): Result<R> {
    return try {
        Result.success(block())
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }
}

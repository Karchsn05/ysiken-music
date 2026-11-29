package com.ysiken.music.core.network.parser

import com.ysiken.music.domain.model.Album
import com.ysiken.music.domain.model.Artist
import com.ysiken.music.domain.model.PlaylistSummary
import com.ysiken.music.domain.model.Song
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val COUNT_REGEX = Regex("""([\d.,]+)\s*(Mr|Mn|B|K|M)?\s*(?:kez dinlendi|plays?)""", RegexOption.IGNORE_CASE)

/** Dinlenme sayısını kısa Türkçe biçime çevirir (1234567890 → "1,23 Mr"); 0 → boş.
 *  Türkçe ondalık AYIRICI virgüldür ("1,2 Mr" — nokta değil; "bozuk sayı" şikâyeti
 *  2026-10-03'te düzeltildi). Tam sayı değerde ",0" yazılmaz (175 → "175 Mn"). */
fun formatPlayCount(count: Long): String {
    if (count <= 0) return ""
    if (count < 1_000) return count.toString()
    val divisor: Long
    val suffix: String
    when {
        count >= 1_000_000_000L -> { divisor = 1_000_000_000L; suffix = " Mr" }
        count >= 1_000_000L -> { divisor = 1_000_000L; suffix = " Mn" }
        else -> { divisor = 1_000L; suffix = " B" }
    }
    // B4 — Onluğa (tenths) yuvarla: String.format/Locale/Formatter tahsisi YOK.
    // Kurallar birebir: 99,96 → "100" taşması korunur; tam sayıda ",0" yazılmaz.
    val tenths = kotlin.math.round(count / divisor.toDouble() * 10.0).toLong()
    val sb = StringBuilder(12)
    if (tenths >= 1000L || tenths % 10L == 0L) {
        sb.append(if (tenths >= 1000L) (tenths + 5L) / 10L else tenths / 10L)
    } else {
        sb.append(tenths / 10L).append(',').append(tenths % 10L)
    }
    return sb.append(suffix).toString()
}

internal fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
internal fun JsonElement?.asArr(): JsonArray? = this as? JsonArray

internal fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject
internal fun JsonObject.arr(name: String): JsonArray? = this[name] as? JsonArray
internal fun JsonObject.str(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

internal fun JsonObject.int(name: String): Int? =
    (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toIntOrNull()

internal fun JsonObject.long(name: String): Long? =
    (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toLongOrNull()

internal fun JsonObject.dbl(name: String): Double? =
    (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toDoubleOrNull()

internal fun List<JsonElement>?.textRuns(): String? {
    if (this == null || isEmpty()) return null
    // B4 — Tek geçiş + StringBuilder: mapNotNull/filter/joinToString zinciri (3 ara liste) kaldırıldı.
    var sb: StringBuilder? = null
    for (el in this) {
        val text = (el as? JsonObject)?.str("text") ?: continue
        if (text.isBlank()) continue
        (sb ?: StringBuilder(64).also { sb = it }).append(text)
    }
    return sb?.toString()
}

internal fun JsonObject.runsTextOf(vararg path: String): String? {
    var el: JsonElement? = this
    for (key in path) el = el?.asObj()?.get(key) ?: el?.asArr()
    return (el as? JsonArray)?.textRuns()
}

internal fun parseDuration(text: String?): Long {
    if (text.isNullOrBlank()) return 0
    // B4 — Tek geçiş, tahsissiz: split(":") + map/trim listeleri YOK.
    // "h:mm:ss" / "m:ss" / "ss"; parça içinde rakamdan sonra boşluk ("3 2") → 0,
    // parça çevresi boşluk serbest ("3 : 21" geçerli — eski trim davranışıyla aynı).
    var a = 0L; var b = 0L
    var parts = 1
    var value = 0L
    var digits = 0
    var spaceAfterDigit = false
    for (ch in text) {
        when {
            ch in '0'..'9' -> {
                if (spaceAfterDigit) return 0
                value = value * 10 + (ch - '0')
                if (++digits > 15) return 0
            }
            ch == ':' -> {
                if (digits == 0 || parts >= 3) return 0
                when (parts) { 1 -> a = value; 2 -> b = value }
                parts++
                value = 0; digits = 0; spaceAfterDigit = false
            }
            ch == ' ' || ch == '\t' -> if (digits > 0) spaceAfterDigit = true
            else -> return 0
        }
    }
    if (digits == 0) return 0
    return when (parts) {
        1 -> value
        2 -> a * 60 + value
        else -> a * 3600 + b * 60 + value
    }
}

fun highResThumbnail(url: String): String {
    if (url.isBlank()) return url
    return when {
        url.contains("googleusercontent.com") || url.contains("ggpht.com") -> {
            if (url.contains("=")) {
                url.substringBeforeLast("=") + "=w1200-h1200-l90-rj"
            } else {
                "$url=w1200-h1200-l90-rj"
            }
        }
        "ytimg.com" in url -> YTIMG_THUMB_FILE.replace(url, "maxresdefault.jpg")
        else -> url
    }
}

fun lowResThumbnail(url: String): String {
    if (url.isBlank()) return url
    return when {
        url.contains("googleusercontent.com") || url.contains("ggpht.com") -> {
            if (url.contains("=")) {
                url.substringBeforeLast("=") + "=w226-h226-l90-rj"
            } else {
                "$url=w226-h226-l90-rj"
            }
        }
        "ytimg.com" in url -> YTIMG_THUMB_FILE.replace(url, "mqdefault.jpg")
        else -> url
    }
}

/**
 * Matches any ytimg thumbnail filename variant (default / mqdefault / hqdefault /
 * sddefault / maxresdefault / hq720, including previously corrupted stacks like
 * "mqmqmqdefault.jpg") so replacement is a single idempotent normalization.
 * Plain String.replace("default.jpg", …) would also hit inside "mqdefault.jpg"
 * and compound the corruption on every re-processing pass.
 */
private val YTIMG_THUMB_FILE = Regex("""(?:maxres|sd|hq|mq)*default\.(?:jpg|webp)|hq720\.(?:jpg|webp)""")

fun upgradeThumbnailQuality(url: String): String = highResThumbnail(url)

internal fun bestThumbnail(container: JsonObject?, highRes: Boolean = false, videoId: String? = null): String {
    val fallback = if (!videoId.isNullOrBlank()) "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" else ""
    if (container == null) {
        return fallback
    }
    val thumbs = container.obj("musicThumbnailRenderer")?.obj("thumbnail")?.arr("thumbnails")
        ?: container.obj("thumbnail")?.obj("musicThumbnailRenderer")?.obj("thumbnail")?.arr("thumbnails")
        ?: container.obj("thumbnail")?.arr("thumbnails")
        ?: container.arr("thumbnails")
        ?: container.obj("thumbnailRenderer")?.obj("musicThumbnailRenderer")?.obj("thumbnail")?.arr("thumbnails")
        ?: emptyList()
    val raw = thumbs.lastOrNull()?.asObj()?.str("url").orEmpty()
    if (raw.isBlank()) {
        return fallback
    }
    return if (highRes) highResThumbnail(raw) else lowResThumbnail(raw)
}

internal fun watchVideoId(renderer: JsonObject): String? =
    renderer.obj("playlistItemData")?.str("videoId")
        ?: renderer.obj("navigationEndpoint")
            ?.obj("watchEndpoint")
            ?.str("videoId")
        ?: renderer.arr("flexColumns")?.firstOrNull()?.asObj()
            ?.obj("musicResponsiveListItemFlexColumnRenderer")
            ?.obj("text")?.arr("runs")?.firstOrNull()?.asObj()
            ?.obj("navigationEndpoint")?.obj("watchEndpoint")?.str("videoId")
        ?: renderer.obj("overlay")
            ?.obj("musicItemThumbnailOverlayRenderer")
            ?.obj("content")
            ?.obj("musicPlayButtonRenderer")
            ?.obj("playNavigationEndpoint")
            ?.obj("watchEndpoint")
            ?.str("videoId")

internal fun browse(renderer: JsonObject): JsonObject? =
    renderer.obj("navigationEndpoint")?.obj("browseEndpoint")
        ?: renderer.arr("flexColumns")?.firstOrNull()?.asObj()
            ?.obj("musicResponsiveListItemFlexColumnRenderer")
            ?.obj("text")?.arr("runs")?.firstOrNull()?.asObj()
            ?.obj("navigationEndpoint")?.obj("browseEndpoint")

internal fun browseIdOf(renderer: JsonObject): String? = browse(renderer)?.str("browseId")

/**
 * Holds the typed results while walking a shelf's item renderers, since a single
 * shelf can contain songs, albums, artists and playlists side by side.
 */
internal class ShelfContents {
    val songs = mutableListOf<Song>()
    val albums = mutableListOf<Album>()
    val artists = mutableListOf<Artist>()
    val playlists = mutableListOf<PlaylistSummary>()

    fun consume(renderer: JsonObject, isVideoShelf: Boolean = false, defaultArtist: String? = null) {
        val id = browseIdOf(renderer)
        val videoId = watchVideoId(renderer)
        when {
            id != null && id.startsWith("MPREb") -> parseAlbum(renderer)?.let(albums::add)
            id != null && id.startsWith("UC") -> parseArtist(renderer)?.let(artists::add)
            id != null && (id.startsWith("VL") || id.startsWith("PL")) -> parsePlaylist(renderer)?.let(playlists::add)
            videoId != null -> {
                val song = parseSong(renderer, videoId, isVideoShelf, defaultArtist)
                    ?: parseTwoRowSong(renderer, videoId, isVideoShelf, defaultArtist)
                song?.let(songs::add)
            }
        }
    }

    private fun parseSong(
        renderer: JsonObject,
        videoId: String,
        isVideo: Boolean,
        defaultArtist: String? = null,
    ): Song? {
        val columns = renderer.arr("flexColumns") ?: return null
        val title = columns.firstOrNull()?.asObj()
            ?.obj("musicResponsiveListItemFlexColumnRenderer")
            ?.obj("text")
            ?.arr("runs")
            ?.textRuns() ?: return null

        val subtitleRuns = columns.getOrNull(1)?.asObj()
            ?.obj("musicResponsiveListItemFlexColumnRenderer")
            ?.obj("text")
            ?.arr("runs")
            .orEmpty()

        val isNonSong = subtitleRuns.any {
            val t = it.asObj()?.str("text")?.trim().orEmpty()
            t.equals("Bölüm", ignoreCase = true) ||
                t.equals("Episode", ignoreCase = true) ||
                t.equals("Podcast", ignoreCase = true)
        }
        if (isNonSong) return null

        val artistBrowseId = subtitleRuns.firstNotNullOfOrNull {
            it.asObj()?.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId")
        }?.takeIf { it.startsWith("UC") }

        // B4: typeNames/isInvalidArtist artık companion'da tek örnek (item başına set+lambda yok)

        val parsedArtist = subtitleRuns.firstNotNullOfOrNull {
            val text = it.asObj()?.str("text")?.trim().orEmpty()
            val browseId = it.asObj()?.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId")
            if (browseId?.startsWith("UC") == true) text
            else if (!IS_INVALID_ARTIST(text)) text
            else null
        }

        val artist = when {
            !parsedArtist.isNullOrBlank() -> parsedArtist
            !defaultArtist.isNullOrBlank() -> defaultArtist
            else -> subtitleRuns.mapNotNull { it.asObj()?.str("text")?.trim() }
                .firstOrNull { !IS_INVALID_ARTIST(it) }
                .orEmpty()
        }

        val durationText = columns.asSequence()
            .flatMap { col ->
                col.asObj()?.obj("musicResponsiveListItemFlexColumnRenderer")
                    ?.obj("text")?.arr("runs").orEmpty().asSequence()
            }
            .mapNotNull { it.asObj()?.str("text") }
            .firstOrNull { DURATION_REGEX.matches(it.trim()) }

        var albumId: String? = null
        var albumName: String? = null
        for (colIdx in 2 until columns.size) {
            val col = columns[colIdx]
            val runs = col.asObj()?.obj("musicResponsiveListItemFlexColumnRenderer")
                ?.obj("text")?.arr("runs").orEmpty()
            val browseId = runs.firstOrNull()?.asObj()
                ?.obj("navigationEndpoint")?.obj("browseEndpoint")
                ?.str("browseId")
            if (browseId?.startsWith("MPREb") == true) {
                albumId = browseId
                albumName = runs.textRuns()
                break
            }
        }

        // Tür + dinlenme sayısı: resmi katalog şarkısı ("Şarkı") öne alınır,
        // "X kez dinlendi" / "X plays" metni playCount'a çevrilir. İki dil:
        // Türkçe Mr/Mn/B (milyar/milyon/bin) VE YTM İngilizce M/B/K (million/
        // billion/thousand) — "B" iki dilde farklı anlam taşıdığı için dil,
        // eşleşen metne göre seçilir (sıralama sözleşmesi playCount'a bağlı).
        var kind = ""
        var playCount = 0L
        for (run in subtitleRuns) {
            val text = run.asObj()?.str("text")?.trim().orEmpty()
            if (kind.isEmpty() && text in TYPE_NAMES && text != "•" && text != " • ") kind = text
            COUNT_REGEX.find(text)?.let { m ->
                val number = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: 0.0
                val multiplier = if (text.contains("play", ignoreCase = true)) {
                    when (m.groupValues[2].uppercase()) {
                        "M" -> 1_000_000L
                        "B" -> 1_000_000_000L
                        "K" -> 1_000L
                        else -> 1L
                    }
                } else {
                    when (m.groupValues[2].uppercase()) {
                        "MR" -> 1_000_000_000L
                        "MN" -> 1_000_000L
                        "B", "K" -> 1_000L
                        else -> 1L
                    }
                }
                playCount = (number * multiplier).toLong()
            }
        }

        val thumb = bestThumbnail(renderer.obj("thumbnail") ?: renderer.obj("thumbnailRenderer"), videoId = videoId)
            .ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" }
        return Song(
            videoId = videoId,
            title = title,
            artist = artist,
            durationSec = parseDuration(durationText),
            thumbnail = thumb,
            albumId = albumId,
            albumName = albumName,
            artistBrowseId = artistBrowseId,
            isVideo = isVideo,
            playCount = playCount,
            kind = kind,
        )
    }

    private fun parseTwoRowSong(
        renderer: JsonObject,
        videoId: String,
        isVideo: Boolean,
        defaultArtist: String? = null,
    ): Song? {
        val title = renderer.runsTextOf("title", "runs") ?: return null
        val subtitleRuns = renderer.obj("subtitle")?.arr("runs").orEmpty()
        val parsedArtist = subtitleRuns.firstNotNullOfOrNull {
            val text = it.asObj()?.str("text")?.trim().orEmpty()
            val browseId = it.asObj()?.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId")
            if (browseId?.startsWith("UC") == true) text else null
        }
        val artist = when {
            !parsedArtist.isNullOrBlank() -> parsedArtist
            !defaultArtist.isNullOrBlank() -> defaultArtist
            else -> renderer.runsTextOf("subtitle", "runs")?.substringBefore(" • ")?.trim().orEmpty()
        }
        val durationText = subtitleRuns.mapNotNull { it.asObj()?.str("text") }
            .firstOrNull { DURATION_REGEX.matches(it.trim()) }
        val thumb = bestThumbnail(renderer.obj("thumbnailRenderer") ?: renderer.obj("thumbnail"), videoId = videoId)
            .ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" }
        return Song(
            videoId = videoId,
            title = title,
            artist = artist,
            durationSec = parseDuration(durationText),
            thumbnail = thumb,
            isVideo = isVideo,
        )
    }

    private fun itemTitle(renderer: JsonObject): String? =
        renderer.runsTextOf("title", "runs")
            ?: renderer.arr("flexColumns")?.firstOrNull()?.asObj()
                ?.obj("musicResponsiveListItemFlexColumnRenderer")
                ?.obj("text")?.arr("runs")?.textRuns()

    private fun itemSubtitle(renderer: JsonObject): String? =
        renderer.runsTextOf("subtitle", "runs")
            ?: renderer.arr("flexColumns")?.getOrNull(1)?.asObj()
                ?.obj("musicResponsiveListItemFlexColumnRenderer")
                ?.obj("text")?.arr("runs")?.textRuns()

    private fun parseAlbum(renderer: JsonObject): Album? {
        val title = itemTitle(renderer) ?: return null
        val subtitle = itemSubtitle(renderer).orEmpty()
        val year = DURATION_YEAR_REGEX.find(subtitle)?.value
        val artist = subtitle.substringBefore(" • ").trim()
        return Album(
            browseId = browseIdOf(renderer) ?: return null,
            title = title,
            artist = artist,
            thumbnail = bestThumbnail(renderer.obj("thumbnailRenderer") ?: renderer.obj("thumbnail")),
            year = year,
        )
    }

    private fun parseArtist(renderer: JsonObject): Artist? {
        val title = itemTitle(renderer) ?: return null
        return Artist(
            browseId = browseIdOf(renderer) ?: return null,
            name = title,
            thumbnail = bestThumbnail(renderer.obj("thumbnailRenderer") ?: renderer.obj("thumbnail")),
        )
    }

    private fun parsePlaylist(renderer: JsonObject): PlaylistSummary? {
        val title = itemTitle(renderer) ?: return null
        return PlaylistSummary(
            playlistId = browseIdOf(renderer)
                ?: browse(renderer)?.str("playlistId")
                ?: return null,
            title = title,
            thumbnail = bestThumbnail(renderer.obj("thumbnailRenderer") ?: renderer.obj("thumbnail")),
        )
    }

    companion object {
        private val DURATION_REGEX = Regex("""\d{1,2}:\d{2}(:\d{2})?""")
        internal val DURATION_YEAR_REGEX = Regex("""\b(19|20)\d{2}\b""")

        /** B4 — parseSong sıcak yolu: set/lambda item başına KURULMAZ (tek örnek). */
        internal val TYPE_NAMES =
            setOf("Şarkı", "Song", "Video", "Tekli", "Single", "Albüm", "Album", "EP", "•", " • ")

        internal val IS_INVALID_ARTIST: (String) -> Boolean = { s ->
            s.isBlank() || s in TYPE_NAMES || DURATION_REGEX.matches(s) ||
                s.all { c -> c.isDigit() || c == ':' || c == '.' || c == '•' || c.isWhitespace() }
        }
    }
}

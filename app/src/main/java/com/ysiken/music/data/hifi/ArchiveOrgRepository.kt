package com.ysiken.music.data.hifi

import com.ysiken.music.core.network.InnertubeClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Internet Archive (archive.org) Hi-Fi source. The Live Music Archive / etree
 * collections host trade-friendly and Creative-Commons recordings with real
 * FLAC uploads — fully legal to search and download without authentication.
 */
typealias ArchiveOrgScraper = ArchiveOrgRepository

@Singleton
class ArchiveOrgRepository @Inject constructor(
    private val client: InnertubeClient,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Full-text search over audio items, filtered by format. */
    suspend fun search(
        query: String,
        format: com.ysiken.music.ui.hifi.AudioFormatFilter = com.ysiken.music.ui.hifi.AudioFormatFilter.ALL,
        rows: Int = 25,
    ): List<ArchiveItem> {
        val formatQuery = when (format) {
            com.ysiken.music.ui.hifi.AudioFormatFilter.FLAC -> "format:Flac"
            com.ysiken.music.ui.hifi.AudioFormatFilter.MP3_320 -> "(format:\"VBR MP3\" OR format:MP3)"
            com.ysiken.music.ui.hifi.AudioFormatFilter.WAV -> "format:WAV"
            com.ysiken.music.ui.hifi.AudioFormatFilter.ALL -> "(format:Flac OR format:MP3 OR format:WAV)"
        }
        val q = java.net.URLEncoder.encode("$query AND mediatype:audio AND $formatQuery", "UTF-8")
        val url = "https://archive.org/advancedsearch.php" +
            "?q=$q" +
            "&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=creator" +
            "&rows=$rows&page=1&sort%5B%5D=downloads+desc&output=json"
        val body = client.getBody(url, mapOf("User-Agent" to "YsikenMusic/1.0"))
        val root = json.parseToJsonElement(body).jsonObject
        val docs = root.objOf("response")?.arrOf("docs") ?: return emptyList()
        return docs.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o.strOf("identifier") ?: return@mapNotNull null
            ArchiveItem(
                identifier = id,
                title = o.strOf("title") ?: id,
                creator = archiveCreator(o["creator"]),
            )
        }
    }

    /** Audio tracks inside an item, filtered by format filter and sorted by track number. */
    suspend fun tracks(
        identifier: String,
        filter: com.ysiken.music.ui.hifi.AudioFormatFilter = com.ysiken.music.ui.hifi.AudioFormatFilter.ALL,
    ): List<com.ysiken.music.domain.model.HiFiTrack> {
        val body = client.getBody("https://archive.org/metadata/$identifier", mapOf("User-Agent" to "YsikenMusic/1.0"))
        val root = json.parseToJsonElement(body).jsonObject
        val files = root.arrOf("files") ?: return emptyList()
        return files.mapNotNull { el ->
            val f = el as? JsonObject ?: return@mapNotNull null
            val formatStr = f.strOf("format").orEmpty()
            val isFlac = formatStr.contains("Flac", ignoreCase = true)
            val isMp3 = formatStr.contains("MP3", ignoreCase = true)
            val isWav = formatStr.contains("WAV", ignoreCase = true)

            val matchesFilter = when (filter) {
                com.ysiken.music.ui.hifi.AudioFormatFilter.FLAC -> isFlac
                com.ysiken.music.ui.hifi.AudioFormatFilter.MP3_320 -> isMp3
                com.ysiken.music.ui.hifi.AudioFormatFilter.WAV -> isWav
                com.ysiken.music.ui.hifi.AudioFormatFilter.ALL -> isFlac || isMp3 || isWav
            }
            if (!matchesFilter) return@mapNotNull null

            val name = f.strOf("name") ?: return@mapNotNull null
            val ext = if (isFlac) "flac" else if (isWav) "wav" else "mp3"
            val qualityLabel = archiveQualityLabel(formatStr)

            val safeId = java.net.URLEncoder.encode(identifier.trim(), "UTF-8").replace("+", "%20")
            val safePath = encodePathSegments(name)
            val cleanName = name.trim().trimStart('/')

            com.ysiken.music.domain.model.HiFiTrack(
                id = "archive:$safeId/$cleanName",
                title = f.strOf("title") ?: name,
                artist = archiveCreator(f["creator"]),
                album = f.strOf("album").orEmpty(),
                durationSec = parseLength(f.strOf("length")),
                sizeBytes = f.strOf("size")?.toLongOrNull() ?: 0L,
                format = ext,
                qualityLabel = qualityLabel,
                downloadUrl = "https://archive.org/download/$safeId/$safePath",
                source = com.ysiken.music.ui.hifi.HiFiSource.ARCHIVE,
                sourceDetails = "Archive.org ($qualityLabel)",
            )
        }
    }

    private fun parseLength(length: String?): Long {
        if (length.isNullOrBlank()) return 0L
        // "21.71" (seconds) or "5:21" (mm:ss)
        return if (length.contains(':')) {
            length.split(':').fold(0L) { acc, part -> acc * 60 + (part.toLongOrNull() ?: 0L) }
        } else {
            length.toDoubleOrNull()?.toLong() ?: 0L
        }
    }

    private fun JsonElement?.objOf(name: String): JsonObject? =
        (this as? JsonObject)?.get(name) as? JsonObject

    private fun JsonElement?.arrOf(name: String) =
        (this as? JsonObject)?.get(name) as? kotlinx.serialization.json.JsonArray

    private fun JsonElement.strOf(name: String): String? =
        ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content

    companion object {
        /**
         * Safely encodes URL path segments preserving directory separators ('/').
         * Prevents multi-segment track paths (e.g. "CD1/01.flac") from having their '/'
         * encoded into '%2F', which causes HTTP 404 on Archive.org servers.
         */
        fun encodePathSegments(path: String): String =
            path.trim().trimStart('/')
                .split('/')
                .joinToString("/") { segment ->
                    java.net.URLEncoder.encode(segment, "UTF-8")
                        .replace("+", "%20")
                        .replace("%21", "!")
                        .replace("%27", "'")
                        .replace("%28", "(")
                        .replace("%29", ")")
                        .replace("%7E", "~")
                }
    }
}

internal fun archiveCreator(value: JsonElement?): String = when (value) {
    is JsonPrimitive -> value.takeIf { value !is kotlinx.serialization.json.JsonNull }?.content.orEmpty()
    is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } }
        .joinToString(", ")
    else -> ""
}

internal fun archiveQualityLabel(format: String): String = when {
    format.contains("Flac", ignoreCase = true) -> "FLAC (Kayıpsız)"
    format.contains("WAV", ignoreCase = true) -> "WAV (Ham Ses)"
    format.contains("MP3", ignoreCase = true) -> "MP3 (bitrate bilinmiyor)"
    else -> "Ses kalitesi bilinmiyor"
}

data class ArchiveItem(
    val identifier: String,
    val title: String,
    val creator: String,
)

package com.ysiken.music.data.importer

import java.net.URI

val VALID_PLAYLIST_REGEX = Regex(
    """^(?:VL)?(PL[\w-]+|RD[\w-]*|OLAK5uy[\w-]*|LM|MPREb_[\w-]+|VL[\w-]+)$"""
)

/**
 * Turns a pasted link (or bare id) into (platform, source playlist id).
 * Accepts full URLs, mobile/share links and bare playlist ids.
 */
object PlaylistLinkParser {

    val VALID_PLAYLIST_REGEX = com.ysiken.music.data.importer.VALID_PLAYLIST_REGEX

    fun isValidPlaylistId(id: String): Boolean = VALID_PLAYLIST_REGEX.matches(id.trim())

    sealed interface Parsed {
        data class Playlist(val platform: ImportPlatform, val id: String) : Parsed
        data object Unsupported : Parsed
    }

    fun parse(input: String): Parsed {
        var raw = input.trim()
        if (raw.isEmpty()) return Parsed.Unsupported

        if (raw.startsWith("spotify:playlist:")) {
            val id = raw.substringAfterLast(':')
            return id.takeIf { it.isNotBlank() }
                ?.let { Parsed.Playlist(ImportPlatform.SPOTIFY, it) }
                ?: Parsed.Unsupported
        }

        // Bare ids pasted without a URL
        if (!raw.contains("://") && !raw.contains(".") && !raw.contains(" ")) {
            return if (VALID_PLAYLIST_REGEX.matches(raw)) {
                val normalizedId = if (raw.startsWith("VL") && raw != "VL") raw.removePrefix("VL") else raw
                Parsed.Playlist(ImportPlatform.YOUTUBE, normalizedId)
            } else {
                Parsed.Unsupported
            }
        }

        // Scheme-less pastes ("music.youtube.com/playlist?list=…") are common;
        // default to https so java.net.URI can split host/path/query.
        if (!raw.contains("://")) raw = "https://$raw"

        val uri = runCatching { URI(raw) }.getOrNull() ?: return Parsed.Unsupported
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return Parsed.Unsupported
        val path = uri.path ?: ""

        return when {
            isDomain(host, "youtube.com") || host == "youtu.be" -> {
                val listId = queryParam(uri, "list")
                    ?: path.substringAfter("/playlist/", "").takeIf { it.isNotBlank() }
                if (listId != null && (VALID_PLAYLIST_REGEX.matches(listId) || listId.isNotBlank())) {
                    val normalizedId = if (listId.startsWith("VL") && listId != "VL") listId.removePrefix("VL") else listId
                    Parsed.Playlist(ImportPlatform.YOUTUBE, normalizedId)
                } else Parsed.Unsupported
            }
            isDomain(host, "spotify.com") -> {
                // /playlist/{id}, /intl-{xx}/playlist/{id}
                val segments = path.split('/').filter { it.isNotBlank() }
                val idx = segments.indexOf("playlist")
                val id = segments.getOrNull(idx + 1)
                if (idx >= 0 && !id.isNullOrBlank()) Parsed.Playlist(ImportPlatform.SPOTIFY, id)
                else Parsed.Unsupported
            }
            isDomain(host, "deezer.com") || isDomain(host, "dzr.page.link") -> {
                val segments = path.split('/').filter { it.isNotBlank() }
                val idx = segments.indexOf("playlist")
                val id = segments.getOrNull(idx + 1)
                if (idx >= 0 && !id.isNullOrBlank() && id.all(Char::isDigit)) {
                    Parsed.Playlist(ImportPlatform.DEEZER, id)
                } else {
                    val rawTarget = queryParam(uri, "dest")
                        ?: queryParam(uri, "awf")
                        ?: queryParam(uri, "link")
                        ?: uri.rawQuery
                    if (rawTarget != null) {
                        val decoded = decodeParam(rawTarget)
                        val match = Regex("""playlist/(\d+)""").find(decoded)
                        if (match != null) {
                            Parsed.Playlist(ImportPlatform.DEEZER, match.groupValues[1])
                        } else Parsed.Unsupported
                    } else Parsed.Unsupported
                }
            }
            isDomain(host, "apple.com") -> {
                // /{storefront}/playlist/{slug}/{id} or /{storefront}/playlist/{id};
                // ids are numeric adam ids or "pl.<hex>" playlist ids.
                val segments = path.split('/').filter { it.isNotBlank() }
                val idx = segments.indexOf("playlist")
                val id = segments.lastOrNull()?.takeIf {
                    idx >= 0 && (it.all(Char::isDigit) || it.startsWith("pl."))
                }
                if (id != null) Parsed.Playlist(ImportPlatform.APPLE_MUSIC, id)
                else Parsed.Unsupported
            }
            else -> Parsed.Unsupported
        }
    }

    private fun isDomain(host: String, domain: String): Boolean =
        host == domain || host.endsWith(".$domain")

    private fun queryParam(uri: URI, name: String): String? {
        val query = uri.rawQuery ?: return null
        return query.split('&')
            .firstOrNull { it.substringBefore('=') == name }
            ?.substringAfter('=', "")
            ?.takeIf { it.isNotBlank() }
    }

    private fun decodeParam(value: String): String {
        var result = value
        for (i in 0..1) {
            val next = runCatching { java.net.URLDecoder.decode(result, "UTF-8") }.getOrNull() ?: break
            if (next == result) break
            result = next
        }
        return result
    }
}

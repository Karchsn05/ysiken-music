package com.ysiken.music.data.importer

import com.ysiken.music.core.network.InnertubeClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pulls public playlist track lists from Spotify / Deezer / Apple Music without
 * any authentication. YouTube/YT Music playlists go through Innertube directly
 * (see PlaylistImporter), since the app already ships a native parser.
 */
interface PlaylistFetcher {
    val platform: ImportPlatform
    suspend fun fetch(id: String): ImportedPlaylist
}

typealias SpotifyScraper = SpotifyPlaylistFetcher

@Singleton
class SpotifyPlaylistFetcher @Inject constructor(
    private val client: InnertubeClient,
) : PlaylistFetcher {
    override val platform = ImportPlatform.SPOTIFY

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun fetch(id: String): ImportedPlaylist {
        // Gömülü sayfa sunucu tarafında, yetkisiz olarak üretilir ve parça
        // listesini doğrudan HTML içinde taşır
        // in __NEXT_DATA__ (first ~100 tracks of public playlists).
        val html = client.getBody(
            "https://open.spotify.com/embed/playlist/$id",
            mapOf(
                "User-Agent" to DESKTOP_UA,
                "Accept-Language" to "en,tr;q=0.9",
            ),
        )
        val script = SPOTIFY_DATA_REGEX.find(html)?.groupValues?.get(1)
            ?: error("Spotify sayfası okunamadı (liste gizli mi?)")

        val entity = json.parseToJsonElement(script).jsonObject
            .getOrNull("props")?.jsonObject
            ?.getOrNull("pageProps")?.jsonObject
            ?.getOrNull("state")?.jsonObject
            ?.getOrNull("data")?.jsonObject
            ?.getOrNull("entity")?.jsonObject
            ?: error("Spotify verisi çözümlenemedi")

        val name = entity.strOrNull("name").orEmpty().ifBlank { "Spotify Listesi" }
        val rawTracks = entity.getOrNull("trackList") as? kotlinx.serialization.json.JsonArray
            ?: kotlinx.serialization.json.JsonArray(emptyList())
        val tracks = rawTracks.mapNotNull { el ->
            val t = el as? JsonObject ?: return@mapNotNull null
            ImportedTrack(
                title = t.strOrNull("title") ?: return@mapNotNull null,
                artist = t.strOrNull("subtitle").orEmpty(),
                durationMs = t.durationMsOf("duration"),
            )
        }.orEmpty()
        if (tracks.isEmpty()) error("Spotify listesinde çalınabilir parça yok")
        // FAZ 4 — embed yanıtı ~100 parçada kesilir; sayı tam limite ulaştıysa
        // liste büyük olasılıkla kesilmiştir → Done ekranına uyarı taşınır.
        return ImportedPlaylist(
            platform = platform,
            name = name,
            tracks = tracks,
            notice = if (rawTracks.size >= SPOTIFY_EMBED_LIMIT || tracks.size < rawTracks.size) {
                importTruncationNotice(platform)
            } else {
                null
            },
        )
    }

    companion object {
        const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

        /** FAZ 4 — Spotify embed sayfasının bilinen parça üst sınırı. */
        const val SPOTIFY_EMBED_LIMIT = 100

        /** Attribute-agnostic regex matching __NEXT_DATA__ script payload regardless of attribute order or quotes. */
        val SPOTIFY_DATA_REGEX = Regex(
            """<script[^>]*\bid\s*=\s*["']__NEXT_DATA__["'][^>]*>(.*?)</script>""",
            RegexOption.DOT_MATCHES_ALL,
        )
    }
}

@Singleton
class DeezerPlaylistFetcher @Inject constructor(
    private val client: InnertubeClient,
) : PlaylistFetcher {
    override val platform = ImportPlatform.DEEZER

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun fetch(id: String): ImportedPlaylist {
        val root = fetchJson("https://api.deezer.com/playlist/$id")
        root.getOrNull("error")?.jsonObject?.strOrNull("message")?.let { error("Deezer: $it") }

        val name = root.strOrNull("title").orEmpty().ifBlank { "Deezer Listesi" }
        val tracks = mutableListOf<ImportedTrack>()

        // Şarkıları https://api.deezer.com/playlist/$id/tracks?limit=100 adresinden sayfalandırarak çek
        var page: JsonObject? = fetchJson("https://api.deezer.com/playlist/$id/tracks?limit=100")
        var pagesFetched = 0
        var incomplete = false
        while (page != null && pagesFetched < MAX_PAGES && tracks.size < MAX_IMPORT_TRACKS) {
            val data = page.getOrNull("data")?.jsonArray
                ?: error("Deezer parça sayfası anlaşılamadı")
            for (el in data) {
                val t = el as? JsonObject
                if (t == null) {
                    incomplete = true
                    continue
                }
                val artist = t.getOrNull("artist")?.strOrNull("name").orEmpty()
                val album = t.getOrNull("album")?.strOrNull("title")
                val title = t.strOrNull("title")
                if (title == null) {
                    incomplete = true
                    continue
                }
                tracks += ImportedTrack(
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = (t.longOf("duration") ?: 0L) * 1000L,
                )
                if (tracks.size >= MAX_IMPORT_TRACKS) break
            }
            pagesFetched++
            val next = page.strOrNull("next")?.takeIf { it.isNotBlank() }
            if (next == null) {
                page = null
            } else if (pagesFetched >= MAX_PAGES || tracks.size >= MAX_IMPORT_TRACKS) {
                incomplete = true
                page = null
            } else {
                page = fetchJson(next)
            }
        }
        if (tracks.isEmpty()) error("Deezer listesinde parça bulunamadı")
        return ImportedPlaylist(
            platform,
            name,
            tracks,
            notice = if (incomplete) importTruncationNotice(platform) else null,
        )
    }

    private suspend fun fetchJson(url: String): JsonObject {
        val body = client.getBody(url, mapOf("User-Agent" to "YsikenMusic/1.0"))
        return json.parseToJsonElement(body) as? JsonObject ?: error("Deezer yanıtı anlaşılamadı")
    }

    private companion object {
        const val MAX_IMPORT_TRACKS = 1000
        const val MAX_PAGES = 15
    }
}

@Singleton
class AppleMusicPlaylistFetcher @Inject constructor(
    private val client: InnertubeClient,
) : PlaylistFetcher {
    override val platform = ImportPlatform.APPLE_MUSIC

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun fetch(id: String): ImportedPlaylist {
        // Slug-less URL redirects to the canonical page; we only need the HTML payload.
        val html = client.getBody(
            "https://music.apple.com/tr/playlist/$id",
            mapOf("User-Agent" to DESKTOP_UA),
        )

        val fromServerData = parseSerializedServerData(html)
        val tracks = if (fromServerData.isNotEmpty()) fromServerData else parseJsonLd(html)
        if (tracks.isEmpty()) error("Apple Music listesinde parça bulunamadı")

        val name = Regex("""<title>(.*?)\s*-\s*Playlist""", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1)
            ?.trim()?.trimStart('\u200E', '\u200F')
            ?: "Apple Music Listesi"
        return ImportedPlaylist(platform, name, tracks)
    }

    /** Primary source: <script id="serialized-server-data"> with rich track items. */
    private fun parseSerializedServerData(html: String): List<ImportedTrack> {
        val script = APPLE_DATA_REGEX.find(html)?.groupValues?.get(1) ?: return emptyList()

        val data = runCatching { json.parseToJsonElement(script).jsonObject }.getOrNull()
            ?: return emptyList()
        val sections = data.getOrNull("data")?.jsonArray
            ?.firstOrNull()?.jsonObject
            ?.getOrNull("data")?.jsonObject
            ?.getOrNull("sections")?.jsonArray
            ?: return emptyList()

        val trackSection = sections.mapNotNull { it as? JsonObject }
            .firstOrNull { it.strOrNull("id")?.startsWith("track-list") == true }
            ?: sections.firstOrNull { it.getOrNull("items") != null }
            ?: return emptyList()

        return trackSection.getOrNull("items")?.jsonArray?.mapNotNull { el ->
            val item = el as? JsonObject ?: return@mapNotNull null
            ImportedTrack(
                title = item.strOrNull("title") ?: return@mapNotNull null,
                artist = item.strOrNull("artistName").orEmpty(),
                durationMs = item.longOf("duration") ?: 0L,
            )
        }.orEmpty()
    }

    /** Yedek: JSON-LD MusicRecording listesi (ad + ISO-8601 süre içerir, sanatçı yok). */
    private fun parseJsonLd(html: String): List<ImportedTrack> {
        val script = Regex(
            """<script[^>]*type="application/ld\+json"[^>]*>(.*?)</script>""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(html)?.groupValues?.get(1) ?: return emptyList()

        val root = runCatching { json.parseToJsonElement(script).jsonObject }.getOrNull()
            ?: return emptyList()
        val trackList = root.getOrNull("track") as? kotlinx.serialization.json.JsonArray
            ?: return emptyList()
        return trackList.mapNotNull { el ->
            val t = el as? JsonObject ?: return@mapNotNull null
            if (t.strOrNull("@type") != "MusicRecording") return@mapNotNull null
            ImportedTrack(
                title = t.strOrNull("name") ?: return@mapNotNull null,
                artist = "",
                durationMs = parseIsoDuration(t.strOrNull("duration")),
            )
        }
    }

    private fun parseIsoDuration(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        val m = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""").find(iso) ?: return 0L
        val h = m.groupValues[1].toLongOrNull() ?: 0L
        val min = m.groupValues[2].toLongOrNull() ?: 0L
        val s = m.groupValues[3].toLongOrNull() ?: 0L
        return (h * 3600 + min * 60 + s) * 1000L
    }

    companion object {
        const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

        /** Attribute-agnostic regex matching serialized-server-data script tag. */
        val APPLE_DATA_REGEX = Regex(
            """<script[^>]*\bid\s*=\s*["']serialized-server-data["'][^>]*>(.*?)</script>""",
            RegexOption.DOT_MATCHES_ALL,
        )
    }
}

// --- shared tiny JSON helpers (all defined on JsonElement? so they chain) ---

internal fun JsonElement?.getOrNull(name: String): JsonElement? =
    (this as? JsonObject)?.get(name)?.takeUnless { it is kotlinx.serialization.json.JsonNull }

internal fun JsonElement?.strOrNull(name: String): String? =
    (getOrNull(name) as? JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content

internal fun JsonElement?.longOf(name: String): Long? =
    strOrNull(name)?.toLongOrNull() ?: strOrNull(name)?.toDoubleOrNull()?.toLong()

/** Milliseconds out of "181270", 181270.0 or "3:45"-style fields. */
internal fun JsonElement?.durationMsOf(name: String): Long {
    val s = strOrNull(name) ?: return 0L
    s.toLongOrNull()?.let { return it }
    s.toDoubleOrNull()?.let { return it.toLong() }
    return com.ysiken.music.core.network.parser.parseDuration(s) * 1000L
}

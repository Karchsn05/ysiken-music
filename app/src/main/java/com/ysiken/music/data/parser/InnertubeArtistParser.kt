package com.ysiken.music.data.parser

import com.ysiken.music.core.network.parser.BrowseParser
import com.ysiken.music.core.network.parser.bestThumbnail
import com.ysiken.music.core.network.parser.runsTextOf
import com.ysiken.music.domain.model.Album
import com.ysiken.music.domain.model.Artist
import com.ysiken.music.domain.model.BrowseResult
import com.ysiken.music.domain.model.Song
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

typealias ArtistParser = InnertubeArtistParser

/**
 * Innertube artist parser and dynamic endpoint extractor.
 *
 * Dynamically traverses InnerTube headers, section renderers, and items to extract artist
 * browse identifiers from navigation endpoints (`browseEndpoint.browseId` or
 * `navigationEndpoint.browseEndpoint`) when identifiers are nested deeply within responses.
 */
object InnertubeArtistParser {

    private const val ARTIST_CHANNEL_PREFIX = "UC"
    private const val PRIVATE_ARTIST_PREFIX = "FEmusic_library_privately_owned_artist_"

    /**
     * Checks if a browse identifier represents a valid artist channel or library artist.
     */
    fun isArtistBrowseId(id: String?): Boolean {
        if (id.isNullOrBlank()) return false
        return id.startsWith(ARTIST_CHANNEL_PREFIX) || id.startsWith(PRIVATE_ARTIST_PREFIX)
    }

    /**
     * Extracts the primary artist browseId from a navigation endpoint or browse endpoint.
     */
    fun extractArtistIdFromEndpoint(endpoint: JsonObject?): String? {
        if (endpoint == null) return null

        // Direct browseEndpoint: {"browseEndpoint": {"browseId": "UC..."}}
        endpoint.obj("browseEndpoint")?.str("browseId")?.takeIf(::isArtistBrowseId)?.let { return it }

        // Nested navigationEndpoint: {"navigationEndpoint": {"browseEndpoint": {"browseId": "UC..."}}}
        endpoint.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId")
            ?.takeIf(::isArtistBrowseId)?.let { return it }

        // Raw browseId: {"browseId": "UC..."}
        endpoint.str("browseId")?.takeIf(::isArtistBrowseId)?.let { return it }

        // Subscribe / channelId: {"channelId": "UC..."}
        endpoint.str("channelId")?.takeIf(::isArtistBrowseId)?.let { return it }
        endpoint.obj("subscribeEndpoint")?.arr("channelIds")?.firstOrNull()?.asPrimitive()
            ?.takeIf(::isArtistBrowseId)?.let { return it }

        return null
    }

    /**
     * Dynamically extracts the first artist browse identifier found anywhere in [root]
     * using iterative depth-first traversal.
     */
    fun extractArtistBrowseId(root: JsonElement?): String? {
        if (root == null) return null

        val stack = ArrayDeque<JsonElement>()
        stack.add(root)
        var fallbackCandidate: String? = null

        while (stack.isNotEmpty()) {
            when (val element = stack.removeLast()) {
                is JsonObject -> {
                    // 1. Direct endpoint check
                    extractArtistIdFromEndpoint(element)?.let { return it }

                    // 2. Specific header button / channel checks
                    element.obj("subscribeButtonRenderer")?.str("channelId")
                        ?.takeIf(::isArtistBrowseId)?.let { return it }
                    element.obj("subscriptionButton")?.obj("subscribeButtonRenderer")?.str("channelId")
                        ?.takeIf(::isArtistBrowseId)?.let { return it }

                    // 3. Fallback candidate (any browseId if no UC yet)
                    val rawBrowseId = element.obj("browseEndpoint")?.str("browseId")
                        ?: element.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId")
                    if (rawBrowseId != null && fallbackCandidate == null && !rawBrowseId.startsWith("VL") && !rawBrowseId.startsWith("MPREb")) {
                        fallbackCandidate = rawBrowseId
                    }

                    // Traverse children
                    for (value in element.values) {
                        if (value is JsonObject || value is JsonArray) {
                            stack.addLast(value)
                        }
                    }
                }
                is JsonArray -> {
                    for (item in element) {
                        if (item is JsonObject || item is JsonArray) {
                            stack.addLast(item)
                        }
                    }
                }
                else -> Unit
            }
        }

        return fallbackCandidate
    }

    /**
     * Extracts all unique artist browse IDs found in navigation endpoints within [root].
     */
    fun extractAllArtistBrowseIds(root: JsonElement?): List<String> {
        if (root == null) return emptyList()

        val result = LinkedHashSet<String>()
        val stack = ArrayDeque<JsonElement>()
        stack.add(root)

        while (stack.isNotEmpty()) {
            when (val element = stack.removeLast()) {
                is JsonObject -> {
                    extractArtistIdFromEndpoint(element)?.let { result.add(it) }

                    element.obj("subscribeButtonRenderer")?.str("channelId")
                        ?.takeIf(::isArtistBrowseId)?.let { result.add(it) }
                    element.obj("subscriptionButton")?.obj("subscribeButtonRenderer")?.str("channelId")
                        ?.takeIf(::isArtistBrowseId)?.let { result.add(it) }

                    for (value in element.values) {
                        if (value is JsonObject || value is JsonArray) {
                            stack.addLast(value)
                        }
                    }
                }
                is JsonArray -> {
                    for (item in element) {
                        if (item is JsonObject || item is JsonArray) {
                            stack.addLast(item)
                        }
                    }
                }
                else -> Unit
            }
        }

        return result.toList()
    }

    /**
     * Extracts artist ID specifically from InnerTube header sections.
     */
    fun extractArtistIdFromHeader(response: JsonObject?): String? {
        if (response == null) return null
        val header = response.obj("header") ?: response
        val immersive = header.obj("musicImmersiveHeaderRenderer")
        val visual = header.obj("musicVisualHeaderRenderer")
        val basic = header.obj("musicHeaderRenderer")
        val detail = header.obj("musicDetailHeaderRenderer")
        val editable = header.obj("musicEditableHeaderRenderer")

        return extractArtistBrowseId(immersive)
            ?: extractArtistBrowseId(visual)
            ?: extractArtistBrowseId(basic)
            ?: extractArtistBrowseId(detail)
            ?: extractArtistBrowseId(editable)
            ?: extractArtistBrowseId(header)
    }

    /**
     * Parses an [Artist] domain model from an item or shelf renderer.
     */
    fun parseArtist(renderer: JsonObject): Artist? {
        val target = renderer.obj("musicTwoRowItemRenderer")
            ?: renderer.obj("musicResponsiveListItemRenderer")
            ?: renderer.obj("musicCardShelfRenderer")
            ?: renderer

        val browseId = extractArtistBrowseId(target) ?: return null
        val title = target.runsTextOf("title", "runs")
            ?: target.runsTextOf("header", "musicCardShelfHeaderBasicRenderer", "title", "runs")
            ?: target.str("title")
            ?: return null

        val thumb = bestThumbnail(target.obj("thumbnailRenderer") ?: target.obj("thumbnail"))
        return Artist(
            browseId = browseId,
            name = title,
            thumbnail = thumb,
        )
    }

    /**
     * Parses a full artist browse response into [BrowseResult.ArtistDetail], dynamically
     * resolving the artist browse identifier from navigation endpoints if not known upfront.
     */
    fun parseArtistDetail(response: JsonObject, browseId: String? = null): BrowseResult.ArtistDetail? {
        val resolvedId = browseId?.takeIf(::isArtistBrowseId)
            ?: extractArtistIdFromHeader(response)
            ?: extractArtistBrowseId(response)
            ?: return null

        val parsed = BrowseParser.parse(response, resolvedId) as? BrowseResult.ArtistDetail
        if (parsed != null) return parsed

        // Fallback reconstruction if BrowseParser did not hit ArtistDetail branch
        val header = response.obj("header")?.obj("musicImmersiveHeaderRenderer")
            ?: response.obj("header")?.obj("musicVisualHeaderRenderer")
            ?: response.obj("header")?.obj("musicDetailHeaderRenderer")
            ?: response.obj("header")

        val name = header?.runsTextOf("title", "runs") ?: "Bilinmeyen Sanatçı"
        val thumbnail = bestThumbnail(header?.obj("thumbnail"))

        return BrowseResult.ArtistDetail(
            artist = Artist(
                browseId = resolvedId,
                name = name,
                thumbnail = thumbnail,
            ),
            songs = emptyList(),
            albums = emptyList(),
        )
    }

    // --- JSON extraction helpers ---

    private fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject
    private fun JsonObject.arr(name: String): JsonArray? = this[name] as? JsonArray
    private fun JsonObject.str(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
    private fun JsonElement.asPrimitive(): String? =
        (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
}

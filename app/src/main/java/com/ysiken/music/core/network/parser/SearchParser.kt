package com.ysiken.music.core.network.parser

import com.ysiken.music.domain.model.SearchResult
import com.ysiken.music.domain.model.Shelf
import com.ysiken.music.domain.model.Song
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

object SearchParser {

    fun parse(response: JsonObject): SearchResult {
        val sectionList = response
            .obj("contents")?.obj("tabbedSearchResultsRenderer")
            ?.arr("tabs")?.firstOrNull()?.asObj()
            ?.obj("tabRenderer")?.obj("content")
            ?.obj("sectionListRenderer")
        val sections = sectionList?.arr("contents").orEmpty()

        val generalContents = ShelfContents()
        val shelves = mutableListOf<Shelf>()
        for (section in sections) {
            val renderer = section.asObj() ?: continue
            val itemSection = renderer.obj("itemSectionRenderer")
            if (itemSection != null) {
                val itemContents = itemSection.arr("contents").orEmpty()
                for (item in itemContents) {
                    val itemObj = item.asObj() ?: continue
                    parseMusicShelf(itemObj.obj("musicShelfRenderer"))?.let(shelves::add)
                    parseCardShelf(itemObj.obj("musicCardShelfRenderer"))?.let(shelves::add)
                    itemObj.obj("musicResponsiveListItemRenderer")?.let { generalContents.consume(it) }
                }
            }
            parseMusicShelf(renderer.obj("musicShelfRenderer"))?.let(shelves::add)
            parseCardShelf(renderer.obj("musicCardShelfRenderer"))?.let(shelves::add)
        }
        val chipElements = sectionList?.obj("header")?.obj("chipCloudRenderer")?.arr("chips").orEmpty()
        var songsFilterParams: String? = null
        var albumsFilterParams: String? = null
        var artistsFilterParams: String? = null
        var videosFilterParams: String? = null
        for (chip in chipElements) {
            val chipRenderer = chip.asObj()?.obj("chipCloudChipRenderer") ?: continue
            val chipText = chipRenderer.runsTextOf("text", "runs") ?: chipRenderer.str("text") ?: ""
            val chipParams = chipRenderer.obj("navigationEndpoint")
                ?.obj("searchEndpoint")?.str("params") ?: continue
            when {
                chipText.contains("Şarkı", ignoreCase = true) || chipText.contains("Song", ignoreCase = true) ->
                    songsFilterParams = chipParams
                chipText.contains("Albüm", ignoreCase = true) || chipText.contains("Album", ignoreCase = true) ->
                    albumsFilterParams = chipParams
                chipText.contains("Sanatçı", ignoreCase = true) || chipText.contains("Artist", ignoreCase = true) ->
                    artistsFilterParams = chipParams
                chipText.contains("Video", ignoreCase = true) ->
                    videosFilterParams = chipParams
            }
        }

        val existingSongsShelfIndex = shelves.indexOfFirst {
            it.title.equals("Şarkılar", ignoreCase = true) || it.title.equals("Songs", ignoreCase = true)
        }
        if (existingSongsShelfIndex >= 0) {
            val existing = shelves[existingSongsShelfIndex]
            shelves[existingSongsShelfIndex] = existing.copy(
                songs = (existing.songs + generalContents.songs).distinctBy { it.videoId },
                filterParams = songsFilterParams ?: existing.filterParams,
            )
        } else if (!generalContents.isEmpty() || songsFilterParams != null) {
            shelves.add(
                Shelf(
                    title = "Şarkılar",
                    songs = generalContents.songs,
                    albums = generalContents.albums,
                    artists = generalContents.artists,
                    playlists = generalContents.playlists,
                    filterParams = songsFilterParams,
                    continuation = null,
                )
            )
        }

        val enrichedShelves = shelves.map { shelf ->
            val titleLower = shelf.title.lowercase()
            when {
                titleLower.contains("şarkı") || titleLower.contains("song") ->
                    if (shelf.filterParams == null && songsFilterParams != null) shelf.copy(filterParams = songsFilterParams) else shelf
                titleLower.contains("albüm") || titleLower.contains("album") ->
                    if (shelf.filterParams == null && albumsFilterParams != null) shelf.copy(filterParams = albumsFilterParams) else shelf
                titleLower.contains("sanatçı") || titleLower.contains("artist") ->
                    if (shelf.filterParams == null && artistsFilterParams != null) shelf.copy(filterParams = artistsFilterParams) else shelf
                titleLower.contains("video") ->
                    if (shelf.filterParams == null && videosFilterParams != null) shelf.copy(filterParams = videosFilterParams) else shelf
                else -> shelf
            }
        }

        val mainContinuation = sectionList?.nextContinuationToken()
            ?: sections.continuationItemToken()
            ?: enrichedShelves.firstNotNullOfOrNull { it.continuation }

        return SearchResult(
            shelves = enrichedShelves.filterNot { it.isEmpty() && it.filterParams == null },
            continuation = mainContinuation,
        )
    }

    /** Parses a single filter/continuation shelf (used for tabbed + paged search). */
    fun parseShelf(response: JsonObject): Shelf? {
        val continuation = response.obj("continuationContents")?.obj("musicShelfContinuation")
        if (continuation != null) return parseMusicShelf(continuation, defaultTitle = "Şarkılar")

        val actions = response.arr("onResponseReceivedActions").orEmpty().mapNotNull { it.asObj() }
        val appendedContainer = actions.firstNotNullOfOrNull { action ->
            val container = action.obj("appendContinuationItemsAction")
                ?: action.obj("reloadContinuationItemsCommand")
            container?.arr("continuationItems")?.takeIf { it.isNotEmpty() }?.let { container }
        }
        if (appendedContainer != null) {
            val items = appendedContainer.arr("continuationItems").orEmpty()
            val contents = ShelfContents()
            for (item in items) {
                val itemObj = item.asObj() ?: continue
                itemObj.obj("musicResponsiveListItemRenderer")?.let { contents.consume(it) }
                itemObj.obj("musicTwoRowItemRenderer")?.let { contents.consume(it) }
            }
            val nextContinuation = items.continuationItemToken() ?: appendedContainer.nextContinuationToken()
            if (!contents.isEmpty() || nextContinuation != null) {
                return Shelf(
                    title = "Şarkılar",
                    songs = contents.songs,
                    albums = contents.albums,
                    artists = contents.artists,
                    playlists = contents.playlists,
                    filterParams = null,
                    continuation = nextContinuation,
                )
            }
        }

        val sectionContinuation = response.obj("continuationContents")?.obj("sectionListContinuation")
        if (sectionContinuation != null) {
            val contents = ShelfContents()
            val sectionItems = sectionContinuation.arr("contents").orEmpty()
            var shelfContinuation: String? = null
            for (item in sectionItems) {
                val itemObj = item.asObj() ?: continue
                val shelfObj = itemObj.obj("musicShelfRenderer")
                if (shelfObj != null) {
                    val shelfItems = shelfObj.arr("contents").orEmpty()
                    for (cItem in shelfItems) {
                        cItem.asObj()?.obj("musicResponsiveListItemRenderer")?.let { contents.consume(it) }
                    }
                    if (shelfContinuation == null) {
                        shelfContinuation = shelfItems.continuationItemToken() ?: shelfObj.nextContinuationToken()
                    }
                }
                itemObj.obj("musicResponsiveListItemRenderer")?.let { contents.consume(it) }
            }
            val nextContinuation = sectionContinuation.nextContinuationToken()
                ?: sectionItems.continuationItemToken()
                ?: shelfContinuation
            return Shelf(
                title = "Şarkılar",
                songs = contents.songs,
                albums = contents.albums,
                artists = contents.artists,
                playlists = contents.playlists,
                filterParams = null,
                continuation = nextContinuation,
            )
        }

        val sectionList = response
            .obj("contents")?.obj("tabbedSearchResultsRenderer")
            ?.arr("tabs")?.firstOrNull()?.asObj()
            ?.obj("tabRenderer")?.obj("content")
            ?.obj("sectionListRenderer")
            ?: return null

        val sections = sectionList.arr("contents").orEmpty()
        val contents = ShelfContents()
        var continuationToken: String? = sectionList.nextContinuationToken()
            ?: sections.continuationItemToken()

        for (section in sections) {
            val renderer = section.asObj() ?: continue
            val itemSection = renderer.obj("itemSectionRenderer")
            if (itemSection != null) {
                val itemSectionContents = itemSection.arr("contents").orEmpty()
                for (item in itemSectionContents) {
                    val itemObj = item.asObj() ?: continue
                    itemObj.obj("musicResponsiveListItemRenderer")?.let { contents.consume(it) }
                    val ms = itemObj.obj("musicShelfRenderer")
                    if (ms != null) {
                        val msItems = ms.arr("contents").orEmpty()
                        for (c in msItems) {
                            c.asObj()?.obj("musicResponsiveListItemRenderer")?.let { contents.consume(it) }
                        }
                        if (continuationToken == null) {
                            continuationToken = msItems.continuationItemToken() ?: ms.nextContinuationToken()
                        }
                    }
                }
                if (continuationToken == null) {
                    continuationToken = itemSectionContents.continuationItemToken()
                }
            }
            val ms = renderer.obj("musicShelfRenderer")
            if (ms != null) {
                val msItems = ms.arr("contents").orEmpty()
                for (c in msItems) {
                    c.asObj()?.obj("musicResponsiveListItemRenderer")?.let { contents.consume(it) }
                }
                if (continuationToken == null) {
                    continuationToken = msItems.continuationItemToken() ?: ms.nextContinuationToken()
                }
            }
            val card = renderer.obj("musicCardShelfRenderer")
            if (card != null) {
                val cardTitle = card.runsTextOf("title", "runs")
                    ?: card.runsTextOf("header", "musicCardShelfHeaderBasicRenderer", "title", "runs")
                contents.consume(card, defaultArtist = cardTitle)
                for (item in card.arr("contents").orEmpty()) {
                    item.asObj()?.obj("musicResponsiveListItemRenderer")?.let { contents.consume(it, defaultArtist = cardTitle) }
                }
            }
            renderer.obj("musicResponsiveListItemRenderer")?.let { contents.consume(it) }
        }

        if (contents.isEmpty() && continuationToken == null) return null
        return Shelf(
            title = "Sonuçlar",
            songs = contents.songs,
            albums = contents.albums,
            artists = contents.artists,
            playlists = contents.playlists,
            filterParams = null,
            continuation = continuationToken,
        )
    }

    private fun parseMusicShelf(renderer: JsonObject?, defaultTitle: String = "Şarkılar"): Shelf? {
        if (renderer == null) return null
        val contents = ShelfContents()
        val isVideoShelf = renderer.runsTextOf("title", "runs")
            ?.contains("Video", ignoreCase = true) == true
        val items = renderer.arr("contents").orEmpty()
        for (item in items) {
            item.asObj()?.obj("musicResponsiveListItemRenderer")?.let { contents.consume(it, isVideoShelf) }
        }
        val filterParams = renderer.obj("bottomEndpoint")
            ?.obj("searchEndpoint")?.str("params")
        val continuationToken = items.continuationItemToken() ?: renderer.nextContinuationToken()
        val title = renderer.runsTextOf("title", "runs") ?: defaultTitle
        if (contents.isEmpty() && continuationToken == null) return null
        return Shelf(
            title = title,
            songs = contents.songs,
            albums = contents.albums,
            artists = contents.artists,
            playlists = contents.playlists,
            filterParams = filterParams,
            continuation = continuationToken,
        )
    }

    private fun JsonObject.nextContinuationToken(): String? =
        arr("continuations").orEmpty()
            .firstNotNullOfOrNull { it.asObj()?.obj("nextContinuationData")?.str("continuation") }
            ?.takeIf { it.isNotBlank() }

    private fun List<JsonElement>.continuationItemToken(): String? =
        firstNotNullOfOrNull { item ->
            item.asObj()?.obj("continuationItemRenderer")
                ?.obj("continuationEndpoint")
                ?.obj("continuationCommand")
                ?.str("token")
                ?.takeIf { it.isNotBlank() }
        }

    private fun parseCardShelf(renderer: JsonObject?): Shelf? {
        if (renderer == null) return null
        val contents = ShelfContents()
        val cardTitle = renderer.runsTextOf("title", "runs")
            ?: renderer.runsTextOf("header", "musicCardShelfHeaderBasicRenderer", "title", "runs")
        contents.consume(renderer, defaultArtist = cardTitle)
        for (item in renderer.arr("contents").orEmpty()) {
            item.asObj()?.obj("musicResponsiveListItemRenderer")?.let { contents.consume(it, defaultArtist = cardTitle) }
        }
        if (contents.isEmpty()) return null
        return Shelf(
            title = "En iyi sonuç",
            songs = contents.songs,
            albums = contents.albums,
            artists = contents.artists,
            playlists = contents.playlists,
            filterParams = null,
            continuation = null,
        )
    }

    private fun ShelfContents.isEmpty() = songs.isEmpty() && albums.isEmpty() && artists.isEmpty() && playlists.isEmpty()

    /**
     * YouTube Web aramasından (Clients.WEB) dönen video sonuçlarını Song nesnelerine ayrıştırır.
     * YouTube Music kataloğunda bulunmayan bağımsız/nadir parçalar için yedek arama hattıdır.
     */
    fun parseYouTubeWeb(response: JsonObject): List<Song> {
        val contents = response.obj("contents")
            ?.obj("twoColumnSearchResultsRenderer")
            ?.obj("primaryContents")
            ?.obj("sectionListRenderer")
            ?.arr("contents").orEmpty()

        val songs = mutableListOf<Song>()
        for (sec in contents) {
            val secObj = sec.asObj() ?: continue
            val itemSec = secObj.obj("itemSectionRenderer") ?: continue
            for (item in itemSec.arr("contents").orEmpty()) {
                val vr = item.asObj()?.obj("videoRenderer") ?: continue
                val videoId = vr.str("videoId") ?: continue
                val title = vr.runsTextOf("title", "runs") ?: vr.obj("title")?.str("simpleText") ?: continue
                val artist = vr.runsTextOf("ownerText", "runs")
                    ?: vr.runsTextOf("longBylineText", "runs")
                    ?: vr.runsTextOf("shortBylineText", "runs")
                    ?: ""
                val lengthText = vr.obj("lengthText")?.str("simpleText") ?: ""
                val durationSec = parseDurationText(lengthText)
                val thumbs = vr.obj("thumbnail")?.arr("thumbnails").orEmpty()
                val thumbnail = thumbs.lastOrNull()?.asObj()?.str("url") ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

                songs.add(
                    Song(
                        videoId = videoId,
                        title = title,
                        artist = artist,
                        durationSec = durationSec,
                        thumbnail = thumbnail,
                        kind = "Video",
                        isVideo = true,
                    )
                )
            }
        }
        return songs
    }

    private fun parseDurationText(text: String): Long {
        if (text.isBlank()) return 0L
        val parts = text.split(":")
        return when (parts.size) {
            1 -> parts[0].toLongOrNull() ?: 0L
            2 -> (parts[0].toLongOrNull() ?: 0L) * 60 + (parts[1].toLongOrNull() ?: 0L)
            3 -> (parts[0].toLongOrNull() ?: 0L) * 3600 + (parts[1].toLongOrNull() ?: 0L) * 60 + (parts[2].toLongOrNull() ?: 0L)
            else -> 0L
        }
    }
}

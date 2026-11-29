package com.ysiken.music.core.network.parser

import com.ysiken.music.domain.model.Album
import com.ysiken.music.domain.model.Artist
import com.ysiken.music.domain.model.BrowseResult
import com.ysiken.music.domain.model.PlaylistSummary
import com.ysiken.music.domain.model.Song
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** B4 — liste başlığı parse'ında Regex item başına derlenmez (tek örnek). */
private val TRACK_COUNT_REGEX =
    Regex("""([\d\s.,]+)\s*(?:şarkı|parça|video|song|track)s?""", RegexOption.IGNORE_CASE)

object BrowseParser {

    fun parse(response: JsonObject, browseId: String): BrowseResult? {
        // YTM-native pages render single-column; playlists coming from youtube.com
        // links render two-column with the tracks under secondaryContents.
        val singleColumn = response
            .obj("contents")?.obj("singleColumnBrowseResultsRenderer")
        val twoColumn = response.obj("contents")?.obj("twoColumnBrowseResultsRenderer")
        val tabSections = singleColumn
            ?.arr("tabs").orEmpty().flatMap { tab ->
                tab.asObj()?.obj("tabRenderer")?.obj("content")
                    ?.obj("sectionListRenderer")?.arr("contents").orEmpty()
            }
        val sections = if (tabSections.isNotEmpty()) tabSections else {
            twoColumn
                ?.obj("secondaryContents")?.obj("sectionListRenderer")
                ?.arr("contents").orEmpty()
        }

        val contents = ShelfContents()
        val albums = mutableListOf<Album>()
        var playlistContinuation: String? = null

        for (section in sections) {
            val renderer = section.asObj() ?: continue

            // 1) musicShelfRenderer (responsive list & two row)
            renderer.obj("musicShelfRenderer")?.let { shelf ->
                // Beğenilen Müzik gibi bazı listeler musicShelfRenderer
                // kullanır; devam token'ı burada da yakalanmalı.
                if (playlistContinuation == null) playlistContinuation = continuationTokenOf(shelf)
                shelf.arr("contents").orEmpty().forEach { item ->
                    val obj = item.asObj() ?: return@forEach
                    val responsive = obj.obj("musicResponsiveListItemRenderer")
                    val twoRow = obj.obj("musicTwoRowItemRenderer")
                    val target = responsive ?: twoRow ?: obj
                    contents.consume(target)
                }
            }

            // 2) musicCarouselShelfRenderer: tekil obje VEYA dizi desteği
            val carousels = listOfNotNull(renderer.obj("musicCarouselShelfRenderer")) +
                renderer.arr("musicCarouselShelfRenderer").orEmpty().mapNotNull { it.asObj() }
            for (carouselObj in carousels) {
                for (item in carouselObj.arr("contents").orEmpty()) {
                    val obj = item.asObj() ?: continue
                    val responsive = obj.obj("musicResponsiveListItemRenderer")
                    val twoRow = obj.obj("musicTwoRowItemRenderer")
                    val target = responsive ?: twoRow ?: obj
                    val videoId = watchVideoId(target)
                    val id = browseIdOf(target)
                    when {
                        videoId != null -> contents.consume(target)
                        id != null && id.startsWith("MPREb") -> {
                            // B4: subtitle bir kez çözülür (artist + yıl aynı kaynaktan);
                            // yıl Regex'i ParseHelpers'taki derli ortak deseni kullanır.
                            val subtitleRuns = target.runsTextOf("subtitle", "runs")
                            Album(
                                browseId = id,
                                title = target.runsTextOf("title", "runs").orEmpty(),
                                artist = subtitleRuns
                                    ?.substringBefore(" • ")?.trim().orEmpty(),
                                thumbnail = bestThumbnail(target.obj("thumbnailRenderer") ?: target.obj("thumbnail")),
                                year = subtitleRuns?.let {
                                    ShelfContents.DURATION_YEAR_REGEX.find(it)?.value
                                },
                            )?.let(albums::add)
                        }
                        else -> contents.consume(target)
                    }
                }
            }

            // 3) musicPlaylistShelfRenderer (responsive list & two row)
            renderer.obj("musicPlaylistShelfRenderer")?.let { shelf ->
                if (playlistContinuation == null) {
                    playlistContinuation = continuationTokenOf(shelf)
                }
                shelf.arr("contents").orEmpty().forEach { item ->
                    val obj = item.asObj() ?: return@forEach
                    val responsive = obj.obj("musicResponsiveListItemRenderer")
                    val twoRow = obj.obj("musicTwoRowItemRenderer")
                    val target = responsive ?: twoRow ?: obj
                    contents.consume(target)
                }
            }

            // 4) musicCardShelfRenderer (sanatçı spotlight / öne çıkan kartlar)
            renderer.obj("musicCardShelfRenderer")?.let { card ->
                if (watchVideoId(card) != null) contents.consume(card)
                card.arr("contents").orEmpty().forEach { item ->
                    item.asObj()?.let { contents.consume(it) }
                }
            }
        }

        // Two-column pages carry no top-level header; the title lives in a
        // musicResponsiveHeaderRenderer inside the first tab.
        val detailHeader = response.obj("header")?.obj("musicDetailHeaderRenderer")
        val responsiveHeader = twoColumn
            ?.arr("tabs")?.firstOrNull()?.asObj()
            ?.obj("tabRenderer")?.obj("content")
            ?.obj("sectionListRenderer")?.arr("contents").orEmpty()
            .firstNotNullOfOrNull { it.asObj()?.obj("musicResponsiveHeaderRenderer") }

        val uniqueSongs = contents.songs.distinctBy { it.videoId }
        val uniqueAlbums = albums.distinctBy { it.browseId }

        return when {
            browseId.startsWith("MPREb") -> {
                BrowseResult.AlbumDetail(
                    album = Album(
                        browseId = browseId,
                        title = detailHeader?.runsTextOf("title", "runs").orEmpty(),
                        artist = detailHeader?.runsTextOf("subtitle", "runs")
                            ?.substringBefore(" • ")?.trim().orEmpty(),
                        thumbnail = bestThumbnail(detailHeader?.obj("thumbnail")),
                    ),
                    songs = uniqueSongs,
                )
            }
            browseId.startsWith("UC") -> {
                val header = response.obj("header")?.obj("musicImmersiveHeaderRenderer")
                    ?: response.obj("header")?.obj("musicVisualHeaderRenderer")
                    ?: detailHeader
                BrowseResult.ArtistDetail(
                    artist = Artist(
                        browseId = browseId,
                        name = header?.runsTextOf("title", "runs").orEmpty(),
                        thumbnail = bestThumbnail(header?.obj("thumbnail")),
                    ),
                    songs = uniqueSongs,
                    albums = uniqueAlbums,
                )
            }
            else -> {
                val title = detailHeader?.runsTextOf("title", "runs")
                    ?: responsiveHeader?.runsTextOf("title", "runs")
                    ?: ""
                val secondSubtitle = detailHeader?.runsTextOf("secondSubtitle", "runs")
                    ?: responsiveHeader?.runsTextOf("secondSubtitle", "runs")
                val trackCount = secondSubtitle?.let { sub ->
                    TRACK_COUNT_REGEX
                        .find(sub)?.groupValues?.get(1)?.filter(Char::isDigit)?.toIntOrNull()
                }
                BrowseResult.PlaylistDetail(
                    playlist = PlaylistSummary(
                        playlistId = browseId,
                        title = title,
                        thumbnail = bestThumbnail(detailHeader?.obj("thumbnail"))
                            .ifEmpty { bestThumbnail(responsiveHeader?.obj("thumbnail")) },
                        count = trackCount,
                    ),
                    songs = uniqueSongs,
                    continuation = playlistContinuation,
                )
            }
        }
    }

    /**
     * FAZ 4 — 1000'lik listeler: musicPlaylistShelfRenderer altındaki devam
     * token'ı YTM yanıtlarında iki farklı yapıda gelebiliyor; hangisi varsa
     * odur (ikisi de desteklenir):
     *  1) shelf `contents` sonundaki continuationItemRenderer →
     *     continuationEndpoint.continuationCommand.token
     *  2) shelf `continuations[0]` → nextContinuationData.continuation
     */
    private fun continuationTokenOf(shelf: JsonObject): String? =
        continuationTokenFromItems(shelf.arr("contents").orEmpty()) ?: shelf.continuationsToken()

    /** Items/continuations[] seviyesi fallback:
     *  `continuations[0].nextContinuationData.continuation`. */
    private fun JsonObject.continuationsToken(): String? =
        arr("continuations").orEmpty().firstNotNullOfOrNull { el ->
            el.asObj()?.obj("nextContinuationData")?.str("continuation")
        }

    /** Tekton token çıkarımı: öğe listesinin SONUNDAKİ continuationItemRenderer
     *  → continuationEndpoint.continuationCommand.token (YTM both shelf ve
     *  append-continuation yanıtlarında token HER ZAMAN bu yerde — KANIT B1). */
    private fun continuationTokenFromItems(items: List<JsonElement>): String? =
        items.firstNotNullOfOrNull { item ->
            item.asObj()?.obj("continuationItemRenderer")
                ?.obj("continuationEndpoint")
                ?.obj("continuationCommand")
                ?.str("token")
        }

    /**
     * FAZ 4 — browse devam sayfası: yeni şarkılar + varsa yeni continuation
     * token. Şekil tanınmazsa null döner; çağıran elde topladığıyla durur.
     *
     * KANIT B1 (2026-10-16, LEAD canlı ağ): Günümüz YTM devam yanıtları
     * `continuationContents` İÇERMEZ; şarkılar artık
     * `onResponseReceivedActions[].appendContinuationItemsAction.continuationItems`
     * altında geliyor (token son öğedeki continuationItemRenderer'da). Bu yüzden:
     *  1) YENİ ŞEKİL: onResponseReceivedActions[].appendContinuationItemsAction
     *  2) guard varyantı: onResponseReceivedActions[].reloadContinuationItemsCommand
     *  3) ESKİ ŞEKİL (geri uyumluluk): continuationContents.musicPlaylistShelfContinuation
     *     / musicShelfContinuation — korunur.
     */
    fun parsePlaylistContinuation(response: JsonObject): PlaylistPage? {
        val shelf = response.obj("continuationContents")?.obj("musicPlaylistShelfContinuation")
            ?: response.obj("continuationContents")?.obj("musicShelfContinuation")
        val actions = response.arr("onResponseReceivedActions").orEmpty().mapNotNull { it.asObj() }
        // append/reload CONTAINER'ı (continuationItems + olası items-seviyesi
        // continuations[] aynı yerde yaşar) birlikte yakalanır.
        val appendedContainer = actions.firstNotNullOfOrNull { action ->
            val container = action.obj("appendContinuationItemsAction")
                ?: action.obj("reloadContinuationItemsCommand")
            container?.arr("continuationItems")?.takeIf { it.isNotEmpty() }?.let { container }
        }
        // 2026-10 canlı yanıt: `next` artık `continuationContents` /
        // `onResponseReceivedActions` değil, normal browse gibi `contents`
        // döndürüyor. Shelf'i sarmalayıcıdan bağımsız bul.
        val browseShelf = response.obj("contents")?.let { findMusicShelf(it) }
        if (shelf == null && appendedContainer == null && browseShelf == null) return null

        val items: List<JsonElement> = shelf?.arr("contents").orEmpty() +
            appendedContainer?.arr("continuationItems").orEmpty() +
            browseShelf?.arr("contents").orEmpty()
        val contents = ShelfContents()
        for (item in items) {
            val obj = item.asObj() ?: continue
            val responsive = obj.obj("musicResponsiveListItemRenderer")
            val twoRow = obj.obj("musicTwoRowItemRenderer")
            contents.consume(responsive ?: twoRow ?: obj)
        }
        // Token önceliği: 1) öğelerin SONUNDAN continuationItemRenderer (KANIT_B1
        // konumu), 2) items (container) seviyesindeki continuations[] fallback,
        // 3) shelf-seviyesi continuations[] (eski continuationContents şekli).
        return PlaylistPage(
            songs = contents.songs.distinctBy { it.videoId },
            continuation = shelf?.let { continuationTokenOf(it) }
                ?: continuationTokenFromItems(items)
                ?: appendedContainer?.continuationsToken()
                ?: browseShelf?.let { continuationTokenOf(it) },
        )
    }

    /** `contents` sarmalayıcısı değişse de müzik listesi shelf'ini bulur. */
    private fun findMusicShelf(root: JsonObject): JsonObject? {
        root.obj("musicShelfRenderer")?.let { return it }
        root.obj("musicPlaylistShelfRenderer")?.let { return it }
        for (value in root.values) {
            when (value) {
                is JsonObject -> findMusicShelf(value)?.let { return it }
                is JsonArray -> for (item in value) {
                    if (item is JsonObject) findMusicShelf(item)?.let { return it }
                }
                else -> Unit
            }
        }
        return null
    }

    /** FAZ 4 — devam sayfası sonucu: yeni şarkılar + yeni token (son sayfada null). */
    data class PlaylistPage(
        val songs: List<Song>,
        val continuation: String?,
    )
}

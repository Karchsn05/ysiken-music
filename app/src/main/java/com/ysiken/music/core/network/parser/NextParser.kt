package com.ysiken.music.core.network.parser

import com.ysiken.music.domain.model.Song
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Kuyruk sayfası domain tipidir; parser bu tipi üretir (domain → network
 * bağımlılığı yok). Dosya düzeyi alias, eski `parser.QueuePage` adını da
 * aynı domain tipine çözer; `NextParser` iç sınıfı artık yoktur.
 */
typealias QueuePage = com.ysiken.music.domain.model.QueuePage

object NextParser {

    fun parseQueue(response: JsonObject): QueuePage {
        // 1. Standart ilk yanıt: singleColumnMusicWatchNextResultsRenderer -> playlistPanelRenderer
        val panel = response
            .obj("contents")?.obj("singleColumnMusicWatchNextResultsRenderer")
            ?.obj("tabbedRenderer")?.obj("watchNextTabbedResultsRenderer")
            ?.arr("tabs")?.firstOrNull()?.asObj()
            ?.obj("tabRenderer")?.obj("content")
            ?.obj("musicQueueRenderer")?.obj("content")
            ?.obj("playlistPanelRenderer")
            // 2026-10 canlı VLLM devamı: aynı watch-next ağacı farklı
            // sarmalayıcı seviyeleriyle geliyor; paneli ağaçta ara.
            ?: response.obj("contents")?.let { findPlaylistPanel(it) }

        // 2. Devam yanıtı biçim 1: continuationContents.playlistPanelContinuation
        val continuationPanel = response
            .obj("continuationContents")?.obj("playlistPanelContinuation")

        // 3. Devam yanıtı biçim 2: onResponseReceivedActions[].appendContinuationItemsAction
        val actions = response.arr("onResponseReceivedActions").orEmpty().mapNotNull { it.asObj() }
        val appendedContainer = actions.firstNotNullOfOrNull { action ->
            val container = action.obj("appendContinuationItemsAction")
                ?: action.obj("reloadContinuationItemsCommand")
            container?.arr("continuationItems")?.takeIf { it.isNotEmpty() }?.let { container }
        }

        val rawItems: List<JsonElement> = (panel?.arr("contents")
            ?: continuationPanel?.arr("contents")
            ?: appendedContainer?.arr("continuationItems")).orEmpty()

        val songs = mutableListOf<Song>()
        var foundContinuationToken: String? = null

        for (entry in rawItems) {
            val renderer = entry.asObj() ?: continue

            // Şarkı öğesi
            val video = renderer.obj("playlistPanelVideoRenderer")
            if (video != null) {
                val videoId = video.str("videoId") ?: continue
                songs.add(
                    Song(
                        videoId = videoId,
                        title = video.runsTextOf("title", "runs").orEmpty(),
                        artist = video.runsTextOf("shortBylineText", "runs").orEmpty(),
                        durationSec = parseDuration(video.runsTextOf("lengthText", "runs")),
                        thumbnail = bestThumbnail(video.obj("thumbnail"), videoId = videoId)
                            .ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" },
                    )
                )
                continue
            }

            // Öğe dizisi sonundaki devam belirteci
            val contItem = renderer.obj("continuationItemRenderer")
            if (contItem != null) {
                val token = contItem.obj("continuationEndpoint")
                    ?.obj("continuationCommand")
                    ?.str("token")
                    ?: contItem.obj("nextContinuationData")?.str("continuation")
                if (!token.isNullOrBlank()) {
                    foundContinuationToken = token
                }
            }
        }

        // Panel seviyesindeki continuations[] listesi (panel veya continuationPanel)
        val panelContinuation = (panel?.arr("continuations") ?: continuationPanel?.arr("continuations"))
            .orEmpty()
            .firstNotNullOfOrNull {
                it.asObj()?.obj("nextContinuationData")?.str("continuation")
            }

        val finalContinuation = foundContinuationToken ?: panelContinuation

        return QueuePage(songs, finalContinuation)
    }

    /** Watch-next ağacındaki playlist panelini sarmalayıcıdan bağımsız bulur. */
    private fun findPlaylistPanel(root: JsonObject): JsonObject? {
        root.obj("playlistPanelRenderer")?.let { return it }
        for (value in root.values) {
            when (value) {
                is JsonObject -> findPlaylistPanel(value)?.let { return it }
                is JsonArray -> for (item in value) {
                    if (item is JsonObject) findPlaylistPanel(item)?.let { return it }
                }
                else -> Unit
            }
        }
        return null
    }
}

package com.ysiken.music.data.repository

import com.ysiken.music.core.network.ConnectivityPolicy
import com.ysiken.music.core.network.EffectiveNetworkState
import com.ysiken.music.core.network.Innertube
import com.ysiken.music.core.network.parser.PlayerResult
import com.ysiken.music.domain.model.PlayerStream
import com.ysiken.music.domain.model.QueuePage
import com.ysiken.music.domain.model.SearchResult
import com.ysiken.music.domain.model.Shelf
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.MusicRepository
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MusicRepositoryImpl @Inject constructor(
    private val innertube: Innertube,
    private val settingsRepository: com.ysiken.music.data.settings.SettingsRepository,
    private val connectivityPolicy: ConnectivityPolicy? = null,
) : MusicRepository {

    override suspend fun search(query: String, params: String?): Result<SearchResult> =
        runCatchingCancellable { innertube.search(query, params) }

    override suspend fun searchSuggestions(query: String): Result<List<String>> =
        runCatchingCancellable { innertube.searchSuggestions(query) }

    override suspend fun searchFiltered(query: String, params: String): Result<Shelf?> =
        runCatchingCancellable { innertube.searchFiltered(query, params) }

    override suspend fun searchContinuation(continuation: String, params: String): Result<Shelf?> =
        runCatchingCancellable { innertube.searchContinuation(continuation, params) }

    override suspend fun resolveStream(
        videoId: String,
        wantVideo: Boolean,
        audioQuality: String?,
    ): Result<PlayerStream> =
        runCatchingCancellable {
            val isMeteredDataSaver = connectivityPolicy?.state?.value == EffectiveNetworkState.METERED_DATA_SAVER
            // Muxed klip formatları yalnız WEB_REMIX player yanıtında gelir;
            // klip istenirse player çağrısı WEB_REMIX'i zorlar (veri tasarrufu kapalıysa).
            val player: PlayerResult = if (wantVideo && !isMeteredDataSaver) {
                innertube.player(videoId, wantMuxed = true)
            } else {
                innertube.player(videoId)
            }
            if (!player.ok) error(player.error ?: "Akış çözümlenemedi")
            val quality = audioQuality ?: settingsRepository.settings.value.audioQuality
            val format = selectStreamFormat(
                player = player,
                wantVideo = wantVideo && !isMeteredDataSaver,
                audioQuality = quality,
                videoQuality = settingsRepository.settings.value.videoQuality,
                isMeteredDataSaver = isMeteredDataSaver,
            ) ?: error("Uygun ses akışı yok")
            PlayerStream(
                videoId = videoId,
                url = format.url,
                isM4a = format.isM4a,
                isVideo = format.hasVideo,
                contentLength = format.contentLength,
                loudnessDb = format.loudnessDb,
                author = player.author,
                title = player.title,
                thumbnailUrl = player.thumbnail,
                itag = format.itag,
                height = format.height,
            )
        }

    override suspend fun videoQualities(videoId: String): List<Int> =
        runCatchingCancellable {
            innertube.player(videoId, wantMuxed = true)
                .formats
                .filter { it.hasVideo }
                .mapNotNull { it.height }
                .distinct()
                .sortedDescending()
        }.getOrDefault(emptyList())

    override suspend fun viewCount(videoId: String): Result<Long> =
        runCatchingCancellable { innertube.player(videoId).viewCount }

    override suspend fun resolveSong(videoId: String): Song? =
        runCatchingCancellable { innertube.resolveSong(videoId) }.getOrNull()

    override suspend fun radio(videoId: String): List<Song> =
        runCatchingCancellable { innertube.radio(videoId).songs }.getOrDefault(emptyList())

    override suspend fun radioPage(
        videoId: String,
        mode: com.ysiken.music.domain.model.RadioMode,
        continuation: String?,
    ): QueuePage =
        runCatchingCancellable { innertube.radio(videoId, mode, continuation) }
            .getOrDefault(QueuePage(emptyList(), null))

    override suspend fun artistRadio(
        artistBrowseId: String,
    ): QueuePage =
        runCatchingCancellable { innertube.artistRadio(artistBrowseId) }
            .getOrDefault(QueuePage(emptyList(), null))

    override suspend fun browse(browseId: String): Result<com.ysiken.music.domain.model.BrowseResult?> =
        runCatchingCancellable { innertube.browse(browseId) }

    companion object {
        /**
         * PlayerDataSourceFactory currently opens one URL per item. Only a muxed
         * format can therefore be selected as video without silently dropping audio.
         * If the player response only has adaptive video-only formats, keep playback
         * audible by falling back to an audio format.
         */
        internal fun selectStreamFormat(
            player: PlayerResult,
            wantVideo: Boolean,
            audioQuality: String,
            videoQuality: Int?,
            isMeteredDataSaver: Boolean = false,
        ): com.ysiken.music.domain.model.StreamFormat? {
            if (isMeteredDataSaver) {
                // Restrict streaming format resolution to 48–64 kbps Opus streams
                val opusCandidates = player.formats.filter {
                    !it.hasVideo && (it.mimeType.contains("opus", ignoreCase = true) || it.mimeType.contains("webm", ignoreCase = true))
                }
                val format48_64 = opusCandidates.firstOrNull { it.itag == 249 || it.bitrate in 48_000..64_000 }
                    ?: opusCandidates.filter { it.bitrate in 40_000..75_000 }.minByOrNull { kotlin.math.abs(it.bitrate - 50_000) }
                    ?: opusCandidates.minByOrNull { it.bitrate }
                    ?: player.formats.filterNot { it.hasVideo }.minByOrNull { it.bitrate }
                if (format48_64 != null) return format48_64
            }
            if (wantVideo) {
                player.pickVideoFormat(videoQuality)
                    ?.takeIf { it.isMuxed }
                    ?.let { return it }
            }
            return pickFormat(player.formats.filterNot { it.hasVideo }, audioQuality)
                ?: player.bestM4a()
                ?: player.bestPlayback()
        }

        /**
         * Quality tier picker over the player formats (already sorted by bitrate
         * descending). low → smallest usable, medium → ≤192 kbps ceiling, high → best.
         */
        fun pickFormat(formats: List<com.ysiken.music.domain.model.StreamFormat>, quality: String)
            : com.ysiken.music.domain.model.StreamFormat? {
            if (formats.isEmpty()) return null
            val m4a = formats.filter { it.isM4a }.sortedBy { it.bitrate }
            val pool = m4a.ifEmpty { formats.sortedBy { it.bitrate } }
            return when (quality) {
                "low" -> pool.firstOrNull { it.bitrate >= 48_000 } ?: pool.first()
                "medium" -> pool.lastOrNull { it.bitrate <= 192_000 } ?: pool.last()
                else -> pool.last()
            }
        }
    }
}

// WP-09 (sınıf 1): suspend Innertube çağrılarında CancellationException yutulmaz;
// diğer hatalar eski runCatching davranışıyla Result/default'a çevrilir.
private inline fun <R> runCatchingCancellable(block: () -> R): Result<R> {
    return try {
        Result.success(block())
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }
}

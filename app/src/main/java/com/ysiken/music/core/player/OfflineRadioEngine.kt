package com.ysiken.music.core.player

import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.data.repository.FeedbackRepository
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.LibraryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ln

/**
 * Rapor B11 & D.14 — Çevrimdışı Yerel Radyo Motoru.
 *
 * İnternet bağlantısı yokken veya çevrimdışı mod aktifken kuyruk sonuna gelindiğinde,
 * cihazdaki indirilmiş ve tam önbelleklenmiş (SimpleCache) şarkı havuzundan tohum şarkıya
 * en uygun devam kuyruğunu üretir.
 */
@Singleton
class OfflineRadioEngine @Inject constructor(
    private val libraryRepository: LibraryRepository,
    private val playableIndex: PlayableIndex,
    private val feedbackRepository: FeedbackRepository,
) {

    suspend fun generateLocalRadio(
        seedVideoId: String,
        existingQueueIds: Set<String>,
        limit: Int = 15,
    ): List<Song> = withContext(Dispatchers.IO) {
        if (limit <= 0) return@withContext emptyList()

        // WP-09: iptal yutulmaz; diğer hatalarda boş liste fallback'i korunur.
        val downloaded = runCatching { libraryRepository.downloadedSongsOnce() }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())
            .filter { it.downloaded && !it.hidden }

        val byId = LinkedHashMap<String, SongEntity>(downloaded.size + 32)
        for (entity in downloaded) {
            byId[entity.videoId] = entity
        }

        val extraPlayableIds = playableIndex.awaitInitialSnapshot().filter { it !in byId }
        if (extraPlayableIds.isNotEmpty()) {
            extraPlayableIds.chunked(500).forEach { chunk ->
                // WP-09: iptal yutulmaz; diğer hatalarda boş liste fallback'i korunur.
                val entities = runCatching { libraryRepository.getSongsByIds(chunk) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
                for (entity in entities) {
                    if (!entity.hidden) {
                        byId[entity.videoId] = entity
                    }
                }
            }
        }

        if (byId.isEmpty()) return@withContext emptyList()

        // WP-09: iptal yutulmaz; diğer hatalarda null/boş küme fallback'i korunur.
        val seed = byId[seedVideoId] ?: runCatching { libraryRepository.songById(seedVideoId) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        val coOccurringIds = runCatching {
            libraryRepository.coOccurringPlaylistVideoIds(seedVideoId).toSet()
        }.onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptySet())

        val firstPass = scoreOfflineCandidates(
            seed = seed,
            candidates = byId.values.toList(),
            existingQueueIds = existingQueueIds + seedVideoId,
            coOccurringIds = coOccurringIds,
            limit = limit,
            isExcludedByFeedback = { videoId, artist ->
                feedbackRepository.isBlacklisted(videoId, artist) ||
                    feedbackRepository.isHighSkipRatio(videoId, artist)
            },
            random = kotlin.random.Random.Default,
        )
        if (firstPass.isNotEmpty()) return@withContext firstPass

        // Havuz tükenmesi (Queue starvation fallback - FAZ 1):
        // existingQueueIds tamamen sıfırlanmaz; kuyruktaki son 30 şarkı kayan pencereyle
        // (sliding exclusion window) kesin kara listeye alınır.
        val candidatesList = byId.values.toList()
        val maxExclude = (candidatesList.size - 1).coerceAtLeast(1).coerceAtMost(30)
        val slidingExclusion = existingQueueIds.toList().takeLast(maxExclude).toSet() + seedVideoId

        val fallbackPass = scoreOfflineCandidates(
            seed = seed,
            candidates = candidatesList,
            existingQueueIds = slidingExclusion,
            coOccurringIds = coOccurringIds,
            limit = limit,
            isExcludedByFeedback = { videoId, artist ->
                feedbackRepository.isBlacklisted(videoId, artist) ||
                    feedbackRepository.isHighSkipRatio(videoId, artist)
            },
            random = kotlin.random.Random.Default,
        )
        if (fallbackPass.isNotEmpty()) return@withContext fallbackPass

        // Eğer havuz hala yetersizse (çok küçük yerel kütüphanede), tohumu dışlayıp global karıştır
        scoreOfflineCandidates(
            seed = seed,
            candidates = candidatesList.shuffled(),
            existingQueueIds = setOf(seedVideoId),
            coOccurringIds = coOccurringIds,
            limit = limit,
            isExcludedByFeedback = { videoId, artist ->
                feedbackRepository.isBlacklisted(videoId, artist) ||
                    feedbackRepository.isHighSkipRatio(videoId, artist)
            },
            random = kotlin.random.Random.Default,
        )
    }
}

private data class ScoredOfflineCandidate(
    val entity: SongEntity,
    val score: Double,
)

/**
 * B11 — Saf çevrimdışı radyo aday puanlama ve çeşitlilik dengeleme fonksiyonu.
 *
 * Puanlama ağırlıkları:
 * - Aynı sanatçı (`artist` case-insensitive veya `artistBrowseId` eşleşmesi): +30.0
 * - Aynı çalma listesinde birlikte geçme (`coOccurringIds`): +25.0
 * - Aynı albüm (`albumId` veya `albumName` eşleşmesi): +12.0
 * - Beğenilmiş (`liked`): +10.0
 * - Dinlenme sayısı (`ln(playCount + 1) * 5.0`)
 * - Recency cezası: Son 4 saat -15.0, Son 24 saat -8.0
 */
internal fun scoreOfflineCandidates(
    seed: SongEntity?,
    candidates: List<SongEntity>,
    existingQueueIds: Set<String>,
    coOccurringIds: Set<String>,
    limit: Int = 15,
    isExcludedByFeedback: (videoId: String, artist: String) -> Boolean = { _, _ -> false },
    random: kotlin.random.Random? = null,
): List<Song> {
    if (limit <= 0 || candidates.isEmpty()) return emptyList()

    val seedId = seed?.videoId
    val seedArtist = seed?.artist?.trim()?.lowercase().orEmpty()
    val seedArtistBrowseId = seed?.artistBrowseId?.takeIf { it.isNotBlank() }
    val seedAlbumId = seed?.albumId?.takeIf { it.isNotBlank() }
    val seedAlbumName = seed?.albumName?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
    val now = System.currentTimeMillis()

    val scored = ArrayList<ScoredOfflineCandidate>(candidates.size)

    for (candidate in candidates) {
        val vid = candidate.videoId
        if (vid.isBlank() || vid == seedId || vid in existingQueueIds) continue
        if (candidate.hidden) continue
        if (isExcludedByFeedback(vid, candidate.artist)) continue

        var score = 0.0

        val candidateArtist = candidate.artist.trim().lowercase()
        val sameBrowseId = seedArtistBrowseId != null && seedArtistBrowseId == candidate.artistBrowseId
        val sameArtistName = seedArtist.isNotEmpty() && seedArtist == candidateArtist
        if (sameBrowseId || sameArtistName) {
            score += 30.0
        }

        if (vid in coOccurringIds) {
            score += 25.0
        }

        val sameAlbumId = seedAlbumId != null && seedAlbumId == candidate.albumId
        val candidateAlbumName = candidate.albumName?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        val sameAlbumName = seedAlbumName != null && seedAlbumName == candidateAlbumName
        if (sameAlbumId || sameAlbumName) {
            score += 12.0
        }

        if (candidate.liked) {
            score += 10.0
        }

        val safePlays = candidate.playCount.coerceAtLeast(0L)
        score += ln((safePlays + 1L).toDouble()) * 5.0

        // Jitter: Deterministik A-B-A-B döngüsünü kırmak için ±8.0 kontrollü rastgele jitter
        if (random != null) {
            score += random.nextDouble(-8.0, 8.0)
        } else {
            // Eşit puanlarda alfabetik sıranın sıkıcılığını kıran mikro jitter (-0.05..+0.05)
            val seedHash = seedId?.hashCode() ?: 0
            val microJitter = (((candidate.videoId.hashCode() xor seedHash) and 0x7FFF) % 100) / 1000.0 - 0.05
            score += microJitter
        }

        // Recency cezası: Son 1 saatte çalınanlara -80.0, son 4 saattekilere -40.0, son 24 saattekilere -8.0
        val lastPlayed = candidate.lastPlayedAt
        if (lastPlayed != null && lastPlayed > 0L) {
            val ageMs = now - lastPlayed
            if (ageMs in 0 until 1 * 3600_000L) {
                score -= 80.0
            } else if (ageMs in 1 * 3600_000L until 4 * 3600_000L) {
                score -= 40.0
            } else if (ageMs in 4 * 3600_000L until 24 * 3600_000L) {
                score -= 8.0
            }
        }

        scored.add(ScoredOfflineCandidate(candidate, score))
    }

    if (scored.isEmpty()) return emptyList()

    scored.sortWith(
        compareByDescending<ScoredOfflineCandidate> { it.score }
            .thenBy { it.entity.lastPlayedAt ?: 0L }
            .thenBy { it.entity.videoId }
    )

    // Ardışık aynı sanatçı yığılmasını önleyen çeşitlilik seçimi
    val remaining = scored.toMutableList()
    val result = ArrayList<Song>(minOf(limit, remaining.size))
    var lastArtistKey: String? = null

    while (result.size < limit && remaining.isNotEmpty()) {
        val pickIndex = if (!lastArtistKey.isNullOrEmpty()) {
            remaining.indexOfFirst {
                it.entity.artist.trim().lowercase() != lastArtistKey
            }.let { if (it >= 0) it else 0 }
        } else {
            0
        }
        val chosen = remaining.removeAt(pickIndex)
        val artistKey = chosen.entity.artist.trim().lowercase()
        lastArtistKey = artistKey.ifEmpty { null }
        result.add(chosen.entity.toOfflineRadioSong())
    }

    return result
}

private fun SongEntity.toOfflineRadioSong(): Song = Song(
    videoId = videoId,
    title = title,
    artist = artist,
    durationSec = durationSec,
    thumbnail = thumbnail,
    thumbnailHigh = thumbnailHigh,
    localThumbPath = localThumbPath,
    localCoverPath = localCoverPath,
    albumId = albumId,
    albumName = albumName,
    artistBrowseId = artistBrowseId,
    playCount = playCount,
)

package com.ysiken.music.data.recognition

import com.ysiken.music.core.database.RecognitionHistoryDao
import com.ysiken.music.core.database.RecognitionHistoryEntity
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.MusicRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "Sesle Bulunanlar" deposu (Görev K): yüzen baloncuk/QS Tile ile Shazam
 * protokolüyle tanınan şarkıların KALICI listesi (dinleme geçmişi gibi).
 *
 * Kayıt sözleşmesi: tanınan HER şarkı kayda girer; aynı şarkı yeniden
 * tanınırsa mevcut satır en üste taşınır (satır tekilleşir — kitaplıkta
 * videoId bazlı anahtar kullanımı güvenli kalır).
 *
 * YTM çözümü: Shazam yalnız başlık/sanatçı/kapak verir; çalmak için kendi
 * Innertube aramamızla gerçek şarkıya çevrilir (SearchScreen "Buldum" kartı
 * akışının aynısı). Çözümleme başarısızsa satır "shazam:" metin anahtarıyla
 * kalır — dokunuşta yeniden çözülür, çözülemiyorsa dürüstçe sessiz kalır.
 */
@Singleton
class RecognitionHistoryRepository @Inject constructor(
    private val dao: RecognitionHistoryDao,
    private val musicRepository: MusicRepository,
) {
    private val mutationMutex = Mutex()

    val all: Flow<List<RecognitionHistoryEntity>> = dao.all()
    val count: Flow<Int> = dao.count()

    /** Tanıma sonucunu kayda geçirir (videoId çözülmüş ya da metin anahtarı). */
    suspend fun record(track: RecognizedTrack, videoId: String?) {
        withContext(NonCancellable) {
            mutationMutex.withLock {
                val key = videoId?.takeIf { it.isNotBlank() } ?: fallbackKey(track)
                val now = System.currentTimeMillis()
                val existing = dao.byVideoId(key)
                val fallback = if (key == fallbackKey(track)) null else dao.byVideoId(fallbackKey(track))
                when {
                    existing != null -> {
                        dao.touch(existing.autoId, track.title, track.artist, track.artworkUrl, now)
                        fallback?.takeIf { it.autoId != existing.autoId }?.let { dao.removeById(it.autoId) }
                    }
                    fallback != null -> dao.rekeyAndTouch(
                        fallback.autoId,
                        key,
                        track.title,
                        track.artist,
                        track.artworkUrl,
                        now,
                    )
                    else -> dao.insert(
                        RecognitionHistoryEntity(
                            videoId = key,
                            title = track.title,
                            artist = track.artist,
                            thumbnail = track.artworkUrl,
                            recognizedAt = now,
                        ),
                    )
                }
            }
        }
    }

    /** Promotes an already-recorded fallback row once its playable YTM id is known. */
    suspend fun resolveHistoryEntry(track: RecognizedTrack, videoId: String?) {
        val resolvedId = videoId?.takeIf { it.isNotBlank() } ?: return
        withContext(NonCancellable) {
            mutationMutex.withLock {
                val fallback = dao.byVideoId(fallbackKey(track)) ?: return@withLock
                val existing = dao.byVideoId(resolvedId)
                val now = System.currentTimeMillis()
                if (existing != null && existing.autoId != fallback.autoId) {
                    dao.touch(existing.autoId, track.title, track.artist, track.artworkUrl, now)
                    dao.removeById(fallback.autoId)
                } else {
                    dao.rekeyAndTouch(
                        fallback.autoId,
                        resolvedId,
                        track.title,
                        track.artist,
                        track.artworkUrl,
                        now,
                    )
                }
            }
        }
    }

    suspend fun removeByVideoId(videoId: String) {
        mutationMutex.withLock {
            dao.byVideoId(videoId)?.let { dao.removeById(it.autoId) }
        }
    }

    /**
     * Liste satırı dokunuşu → çalınabilir [Song]. "shazam:" metin anahtarı
     * taşıyan satırlar YTM aramasıyla çözülür (12 sn sınırı; çözülemezse null).
     */
    suspend fun resolveSong(song: Song): Song? {
        if (!song.videoId.startsWith(KEY_PREFIX)) return song
        val track = RecognizedTrack(song.title, song.artist, song.thumbnail)
        return resolveVideoId("${song.title} ${song.artist}")?.let { videoId ->
            resolveHistoryEntry(track, videoId)
            song.copy(videoId = videoId)
        }
    }

    /** Başlık+sanatçıyı kendi Innertube aramamızla YTM şarkısına çevirir. */
    suspend fun resolveVideoId(query: String): String? = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
        musicRepository.search(query).getOrNull()
            ?.shelves
            ?.flatMap { it.songs }
            ?.firstOrNull { it.kind == "Şarkı" || it.kind == null }
            ?.videoId
    }

    companion object {
        const val KEY_PREFIX = "shazam:"
        private const val RESOLVE_TIMEOUT_MS = 12_000L

        /** videoId çözülemediğindeki metin anahtarı (kitaplıkta yeniden çözülür). */
        fun fallbackKey(track: RecognizedTrack): String =
            KEY_PREFIX + track.title.trim().lowercase() + "|" + track.artist.trim().lowercase()
    }
}

internal fun recognizedTargetId(resolvedId: String?, track: RecognizedTrack?): String? =
    resolvedId?.takeIf { it.isNotBlank() } ?: track?.let { RecognitionHistoryRepository.fallbackKey(it) }

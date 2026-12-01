package com.ysiken.music.data.repository

import android.util.Log
import com.ysiken.music.core.database.LibraryDao
import com.ysiken.music.core.database.LocalCoverUpdate
import com.ysiken.music.core.database.PlaylistCoverSongTuple
import com.ysiken.music.core.database.PlaylistEntity
import com.ysiken.music.core.database.SearchHistoryDao
import com.ysiken.music.core.database.SearchHistoryEntity
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.data.downloader.AudioTagger
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.LibraryRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** REV9 A2 — ters-reconcile yaş eşiği: musicDir'de hiçbir songs.filePath'ın
 *  referans etmediği dosyalardan YAŞI en az bu kadar olanlar silinir. Eşik,
 *  in-flight indirmeleri (merge bitmiş, addDownloaded henüz çalışmamış dosya)
 *  ve taze kopyaları korur. */
internal const val ORPHAN_MIN_AGE_MS = 24L * 60 * 60 * 1000

/** REV9 A2 — saf karar: dosya "yetim indirme artığı" mı?
 *  musicDir'deki dosyalardan (1) hiçbir songs.filePath'ının referans
 *  etmediği VE (2) lastModified ≥ 24 saat eski olanlar yetimdir
 *  (cancel-during-tag / Hi-Fi "(n)" kopyaları / süreç ölümü artıkları).
 *  Dizinler yetim SAYILMAZ; covers/ ayrı ağaçta olduğundan bu tarama zaten
 *  girmez (listFiles non-recursive). */
internal fun isOrphanDownloadFile(
    file: File,
    referencedPaths: Set<String>,
    nowMs: Long,
    minAgeMs: Long = ORPHAN_MIN_AGE_MS,
): Boolean =
    file.isFile &&
        file.absolutePath !in referencedPaths &&
        file.lastModified() <= nowMs - minAgeMs

/**
 * REV11 D — yerel dinleme kaydı birleştirmesi (saf; unit test kontratı —
 * RecordPlayMergeContractTest). Kullanıcı kararı gereği yerel playCount
 * (kullanıcının dinleme sayısı) VERİ OLARAK SÜRMEK ZORUNDA — oynatıcı
 * yüzeyindeki uzak-sayaç ayırımı ([com.ysiken.music.core.player.viewCountForSurface])
 * bu veriyi SİLMEZ, yalnız yüzeye göndermez. Sözleşme:
 *  - mevcut satır VARSA playCount +1, lastPlayedAt taze, liked/downloaded
 *    vb. alanlar AYNEN korunur (copy mevcut satırdan türer);
 *  - satır YOKSA toEntity'den yeni satır, playCount=1 ile yazılır.
 */
internal fun recordPlayEntity(
    existing: SongEntity?,
    fresh: SongEntity,
    source: String?,
    nowMs: Long,
): SongEntity = (existing ?: fresh).copy(
    playCount = (existing?.playCount ?: 0) + 1,
    lastPlayedAt = nowMs,
    playSource = source ?: existing?.playSource,
)

/**
 * Şarkı listelerini karşılaştırırken playCount, lastPlayedAt ve playSource alanlarındaki
 * güncellemeleri göz ardı eder. Bu sayede bir şarkı çalındığında veya oynatma sayacı
 * arttığında beğenilenler veya indirilenler listesinin tamamının gereksiz yere UI'a
 * yeniden yayılmasını (re-emission) ve recomposition fırtınasını engeller.
 */
internal fun areSongListsEquivalentIgnoringPlayCount(old: List<SongEntity>, new: List<SongEntity>): Boolean {
    if (old === new) return true
    if (old.size != new.size) return false
    for (i in old.indices) {
        val o = old[i]
        val n = new[i]
        if (o.videoId != n.videoId ||
            o.title != n.title ||
            o.artist != n.artist ||
            o.durationSec != n.durationSec ||
            o.thumbnail != n.thumbnail ||
            o.thumbnailHigh != n.thumbnailHigh ||
            o.localThumbPath != n.localThumbPath ||
            o.localCoverPath != n.localCoverPath ||
            o.albumId != n.albumId ||
            o.albumName != n.albumName ||
            o.artistBrowseId != n.artistBrowseId ||
            o.liked != n.liked ||
            o.likedAt != n.likedAt ||
            o.downloaded != n.downloaded ||
            o.filePath != n.filePath ||
            o.fileSizeBytes != n.fileSizeBytes ||
            o.downloadedAt != n.downloadedAt ||
            o.hidden != n.hidden
        ) {
            return false
        }
    }
    return true
}

@Singleton
class LibraryRepositoryImpl @Inject constructor(
    private val libraryDao: LibraryDao,
    private val searchHistoryDao: SearchHistoryDao,
    private val audioTagger: AudioTagger,
) : LibraryRepository {

    override fun downloadedSongs(): Flow<List<SongEntity>> =
        libraryDao.downloadedSongs().distinctUntilChanged(::areSongListsEquivalentIgnoringPlayCount)
    override fun likedSongs(): Flow<List<SongEntity>> =
        libraryDao.likedSongs().distinctUntilChanged(::areSongListsEquivalentIgnoringPlayCount)
    override fun recentlyPlayed(limit: Int): Flow<List<SongEntity>> = libraryDao.recentlyPlayed(limit)
    override fun playHistoryAll(): Flow<List<SongEntity>> = libraryDao.playHistoryAll()
    override fun likedAll(): Flow<List<SongEntity>> =
        libraryDao.likedAll().distinctUntilChanged(::areSongListsEquivalentIgnoringPlayCount)
    // REV11 Görev B — pencere varyantları (LIMIT'li; davranış EKLEME, kırpmı YOK).
    override fun playHistoryWindow(limit: Int): Flow<List<SongEntity>> =
        libraryDao.playHistoryWindow(limit)
    override fun playHistoryCount(): Flow<Int> = libraryDao.playHistoryCount().distinctUntilChanged()
    override fun likedWindow(limit: Int): Flow<List<SongEntity>> =
        libraryDao.likedWindow(limit).distinctUntilChanged(::areSongListsEquivalentIgnoringPlayCount)
    override fun likedCount(): Flow<Int> = libraryDao.likedCount().distinctUntilChanged()
    override fun downloadedWindow(limit: Int): Flow<List<SongEntity>> =
        libraryDao.downloadedWindow(limit).distinctUntilChanged(::areSongListsEquivalentIgnoringPlayCount)
    override fun downloadedVisibleCount(): Flow<Int> = libraryDao.downloadedVisibleCount().distinctUntilChanged()
    override suspend fun removeFromHistory(videoId: String) = libraryDao.removeFromHistory(videoId)
    override suspend fun clearHistory() = libraryDao.clearHistory()
    override fun downloadedArtists(): Flow<List<String>> = libraryDao.downloadedArtists().distinctUntilChanged()
    override fun downloadedSongsByArtist(artist: String): Flow<List<SongEntity>> =
        libraryDao.downloadedSongsByArtist(artist).distinctUntilChanged(::areSongListsEquivalentIgnoringPlayCount)
    override fun totalDownloadedBytes(): Flow<Long> = libraryDao.totalDownloadedBytes().distinctUntilChanged()
    override fun downloadedCount(): Flow<Int> = libraryDao.downloadedCount().distinctUntilChanged()
    override fun playlists(): Flow<List<PlaylistEntity>> = libraryDao.playlists().distinctUntilChanged()
    override fun playlistSongs(playlistId: Long): Flow<List<SongEntity>> =
        libraryDao.playlistSongs(playlistId).distinctUntilChanged(::areSongListsEquivalentIgnoringPlayCount)
    override fun playlistSongWindow(playlistId: Long, limit: Int): Flow<List<SongEntity>> =
        libraryDao.playlistSongWindow(playlistId, limit).distinctUntilChanged(::areSongListsEquivalentIgnoringPlayCount)
    override fun playlistSongCountFlow(playlistId: Long): Flow<Int> =
        libraryDao.playlistSongCountFlow(playlistId).distinctUntilChanged()
    override fun playlistCoverSongTuples(): Flow<List<PlaylistCoverSongTuple>> =
        libraryDao.playlistCoverSongTuples().distinctUntilChanged()
    override fun downloadedVideoIds(): Flow<List<String>> =
        libraryDao.downloadedVideoIds().distinctUntilChanged()
    override fun likedVideoIds(): Flow<List<String>> =
        libraryDao.likedVideoIds().distinctUntilChanged()
    override fun searchHistory(): Flow<List<SearchHistoryEntity>> = searchHistoryDao.history().distinctUntilChanged()

    override suspend fun songById(videoId: String): SongEntity? = libraryDao.songById(videoId)
    override suspend fun getSongsByIds(videoIds: List<String>): List<SongEntity> =
        if (videoIds.isEmpty()) emptyList()
        else videoIds.chunked(900).flatMap { libraryDao.getSongsByIds(it) }
    override suspend fun recentlyDownloaded(limit: Int): List<SongEntity> =
        libraryDao.recentlyDownloaded(limit)

    /** REV9 K2 köprüsü — indirilen satırların bir-kerelik okuması. */
    override suspend fun downloadedSongsOnce(): List<SongEntity> =
        libraryDao.downloadedSongsOnce()

    /** Açılışta çalışır (AppViewModel init): İKİ yön.
     *  1) DB→disk (mevcut): dosyası kaybolan "downloaded" satırları işaretsizleşir.
     *  2) REV9 A2 disk→DB (yeni): musicDir'de hiçbir satırın referans etmediği
     *     VE yaşı ≥ 24 saat olan dosyalar silinir — cancel-during-tag /
     *     Hi-Fi "(n)" kopyaları / süreç ölümü yetimleri birikmez. In-flight
     *     indirmeler yaş eşiğiyle korunur; covers/ alt klasörüne GİRİLMEZ
     *     (ayrı ağaç + non-recursive listFiles). */
    override suspend fun reconcileDownloads(): Int {
        // K1 — hidden (pasif Hi-Fi) satırlar DAHİL: dosyaları "yetim" sayılmaz.
        val refs = libraryDao.downloadedFileRefs()
        val staleRefs = refs.filter { r ->
            r.filePath.isNullOrBlank() ||
                !File(r.filePath).exists() ||
                File(r.filePath).length() <= 0L
        }
        val stale = staleRefs.map { it.videoId }
        if (stale.isNotEmpty()) {
            libraryDao.markNotDownloadedChunked(stale)
            for (r in staleRefs) {
                val path = r.filePath
                if (!path.isNullOrBlank()) {
                    val f = File(path)
                    if (f.exists() && f.length() <= 0L) {
                        runCatching { f.delete() }
                    }
                }
            }
        }
        reverseReconcileOrphanFiles(
            musicDir = audioTagger.musicDir,
            referencedPaths = refs.mapNotNullTo(HashSet()) { it.filePath },
        )
        return stale.size
    }

    /** REV9 A2 — disk→DB ters-reconcile gövdesi (karar [isOrphanDownloadFile]). */
    private suspend fun reverseReconcileOrphanFiles(musicDir: File, referencedPaths: Set<String>) {
        val files: List<File> =
            runCatching { musicDir.listFiles()?.toList().orEmpty() }.getOrDefault(emptyList())
        if (files.isEmpty()) return
        val nowMs = System.currentTimeMillis()
        var removed = 0
        for (file in files) {
            if (!isOrphanDownloadFile(file, referencedPaths, nowMs)) continue
            if (runCatching { file.delete() }.getOrDefault(false)) removed++
        }
        if (removed > 0) Log.i(TAG, "Ters-reconcile: $removed yetim indirme dosyası silindi")
    }

    /** REV9 B2 — "İndirileni Sil" TEK kaynak gövdesi: ses + thumb + cover
     *  dosyaları ve DB işaretleri BURADAN temizlenir (eski 3 kopya inceltildi).
     *  Kapak dosyaları (filesDir/covers/<id>_thumb.jpg / _cover.jpg) artık
     *  OptionsSheet ve R2 yollarında da yetim bırakılmaz. */
    override suspend fun deleteDownloadedFiles(videoId: String): Boolean {
        val entity = libraryDao.songById(videoId) ?: return false
        var deletedAny = false
        entity.filePath?.let { path ->
            deletedAny = runCatching { File(path).delete() }.getOrDefault(false) || deletedAny
        }
        entity.localThumbPath?.let { path -> runCatching { File(path).delete() } }
        entity.localCoverPath?.let { path -> runCatching { File(path).delete() } }
        libraryDao.markNotDownloaded(videoId)
        libraryDao.clearLocalCovers(videoId)
        return deletedAny
    }

    override suspend fun deleteDownloadedFilesBatch(entities: List<SongEntity>): Int {
        if (entities.isEmpty()) return 0
        libraryDao.markNotDownloadedChunked(entities.map { it.videoId })
        var deleted = 0
        for (e in entities) {
            e.filePath?.let { path ->
                if (runCatching { File(path).delete() }.getOrDefault(false)) deleted++
            }
            e.localThumbPath?.let { path -> runCatching { File(path).delete() } }
            e.localCoverPath?.let { path -> runCatching { File(path).delete() } }
            libraryDao.clearLocalCovers(e.videoId)
        }
        return deleted
    }

    override suspend fun unlikeAll(ids: Collection<String>) {
        if (ids.isEmpty()) return
        libraryDao.unlikeChunked(ids.toList(), System.currentTimeMillis())
    }

    override suspend fun removeFromHistoryAll(ids: Collection<String>) {
        if (ids.isEmpty()) return
        libraryDao.removeFromHistoryChunked(ids.toList())
    }

    override suspend fun toggleLike(song: Song): Boolean {
        return libraryDao.ensureAndToggleLikeAtomic(song.toEntity(), System.currentTimeMillis())
    }

    override suspend fun setLiked(song: Song, liked: Boolean): Boolean {
        return libraryDao.ensureAndSetLikedAtomic(song.toEntity(), liked, System.currentTimeMillis())
    }

    override suspend fun recordPlay(song: Song, source: String?) {
        libraryDao.recordPlayAtomic(song.toEntity(), System.currentTimeMillis(), source)
    }

    override suspend fun addDownloaded(
        song: Song,
        filePath: String,
        sizeBytes: Long,
        localThumbPath: String?,
        localCoverPath: String?,
    ) {
        libraryDao.addDownloadedAtomic(
            song = song.toEntity(),
            filePath = filePath,
            sizeBytes = sizeBytes,
            localThumbPath = localThumbPath,
            localCoverPath = localCoverPath,
            downloadedAt = System.currentTimeMillis(),
        )
    }

    override suspend fun removeDownload(videoId: String) {
        libraryDao.markNotDownloaded(videoId)
    }

    /** TÜM indirilen dosyalar — hidden/pasif olanlar dahil (Hi-Fi dosya yönetimi). */
    override fun downloadedFilesIncludingHidden(): Flow<List<SongEntity>> =
        libraryDao.downloadedFilesIncludingHidden().distinctUntilChanged(::areSongListsEquivalentIgnoringPlayCount)

    /** Hi-Fi aktif/pasif anahtarı (şema değişikliği yok — hidden kolonu MIGRATION_3_4). */
    override suspend fun setFileHidden(videoId: String, hidden: Boolean) =
        libraryDao.setHidden(videoId, hidden)

    override suspend fun createPlaylist(name: String): Long =
        libraryDao.insertPlaylist(PlaylistEntity(name = name, createdAt = System.currentTimeMillis()))

    /** FAZ 2 — playlist silme: özel kapak DOSYASI da temizlenir. Yol, kayıt
     *  silinmeden ÖNCE okunur; dosya varsa satır silindikten SONRA silinir
     *  (dosya yoksa/silinemezse sessizce geçilir — mevcut runCatching deseni). */
    override suspend fun deletePlaylist(id: Long) {
        val customCoverPath = libraryDao.playlistById(id)?.customCoverPath
        libraryDao.deletePlaylist(id)
        customCoverPath?.let { path -> runCatching { File(path).delete() } }
    }
    override suspend fun renamePlaylist(id: Long, name: String) = libraryDao.renamePlaylist(id, name)

    /** Görev P — playlist "Otomatik İndir" anahtarı (MIGRATION_6_7 kolonu). */
    override suspend fun setPlaylistAutoDownload(id: Long, enabled: Boolean) =
        libraryDao.setPlaylistAutoDownload(id, enabled)

    /** FAZ 3 — özel kapak işareti (kolon MIGRATION_9_10): yalnız DB yolu yazılır;
     *  dosya yaşam döngüsü çağıranda (CoverStorageHelper) yönetilir. */
    override suspend fun updateCustomCover(playlistId: Long, path: String?) =
        libraryDao.updateCustomCover(playlistId, path)

    /** FAZ 3 — taze playlist okuması (kapak değişiminde eski yol için). */
    override suspend fun playlistById(id: Long): PlaylistEntity? = libraryDao.playlistById(id)

    override suspend fun addToPlaylist(playlistId: Long, song: Song) =
        libraryDao.appendSongToPlaylist(playlistId, song.toEntity())

    /** FAZ 4 — toplu import yazımı (tek transaction; bkz. LibraryDao.appendSongsBatch). */
    override suspend fun addToPlaylistBatch(playlistId: Long, songs: List<Song>) =
        libraryDao.appendSongsBatch(playlistId, songs.map { it.toEntity() })

    /** Görev R2 — çıkarma + koşullu disk temizliğinin DAO passthrough'u. */
    override suspend fun removeSongFromPlaylist(playlistId: Long, videoId: String) =
        libraryDao.removeSongFromPlaylist(playlistId, videoId)

    override suspend fun removeSongFromPlaylistDense(playlistId: Long, videoId: String): Int? =
        libraryDao.removeSongFromPlaylistDense(playlistId, videoId)

    override suspend fun restoreSongToPlaylist(playlistId: Long, song: Song, position: Int?) =
        libraryDao.restoreSongToPlaylist(playlistId, song.toEntity(), position)

    override suspend fun playlistCountOfSong(videoId: String, excludePlaylistId: Long): Int =
        libraryDao.playlistCountOfSong(videoId, excludePlaylistId)

    override suspend fun addSearchHistory(query: String) =
        searchHistoryDao.insert(SearchHistoryEntity(query.trim(), System.currentTimeMillis()))

    override suspend fun deleteSearchHistory(query: String) = searchHistoryDao.delete(query)

    override suspend fun clearSearchHistory() = searchHistoryDao.clearAll()

    /**
     * LIMIT'siz tüm `songs` tablosunu heap'e alıp SIMD rank etmek yerine önce
     * SQL LIKE ön-filtresi (Daos.searchLocalSongs; hidden = 0, LIMIT 100)
     * çalıştırır; ranker yalnız aday kümesi üzerinde döner.
     *
     * Neden fallback var: LIKE, SQLite'ta yalnız ASCII büyük/küçük harf
     * duyarsızdır ve Türkçe diakritik/kesme işareti normalizasyonunu
     * (SearchRanker.normalize: "Ulaş'a" → "ulasa") bilmez; ayrıca ranker'ın
     * fuzzy (yazım hatası) eşleşmelerini üretemez. Aday kümesi istenen
     * limit'i dolduramadığında kalite kaybı olmaması için mevcut tam-tablo
     * ranker yolu korunur. Geniş eşleşmelerde (tipik ön-ek aramaları) tam
     * tablo yükü tamamen atlanır.
     */
    override suspend fun searchLocalSongs(query: String, limit: Int): List<SongEntity> {
        val q = query.trim()
        if (q.isEmpty() || limit <= 0) return emptyList()
        val candidates = libraryDao.searchLocalSongs(q, SEARCH_PREFILTER_MAX)
        if (candidates.size >= limit) {
            return com.ysiken.music.core.native.NativeBridge.rankSongEntities(q, candidates).take(limit)
        }
        val allSongs = libraryDao.getAllSearchableSongs()
        return com.ysiken.music.core.native.NativeBridge.rankSongEntities(q, allSongs).take(limit)
    }

    override suspend fun playlistNamesForVideoIds(videoIds: List<String>): Map<String, List<String>> {
        if (videoIds.isEmpty()) return emptyMap()
        return videoIds.chunked(900)
            .flatMap { libraryDao.playlistNamesForVideoIds(it) }
            .groupBy({ it.videoId }, { it.playlistName })
    }

    override suspend fun downloadedSongsMissingCovers(): List<SongEntity> =
        libraryDao.downloadedSongsMissingCovers()

    override suspend fun updateLocalCovers(
        videoId: String,
        localThumbPath: String?,
        localCoverPath: String?,
        thumbnailHigh: String?,
    ) = libraryDao.updateLocalCovers(videoId, localThumbPath, localCoverPath, thumbnailHigh)

    override suspend fun updateLocalCoversBatch(updates: List<LocalCoverUpdate>) {
        if (updates.isEmpty()) return
        libraryDao.updateLocalCoversBatch(updates)
    }

    override suspend fun smartOfflineMixCandidates(
        since: Long,
        minPlays: Int,
        limit: Int,
    ): List<SongEntity> = libraryDao.smartOfflineMixCandidates(since, minPlays, limit)

    override suspend fun smartOfflineMixDownloadedBytes(
        since: Long,
        minPlays: Int,
    ): Long = libraryDao.smartOfflineMixDownloadedBytes(since, minPlays)

    override suspend fun likedNotDownloadedSongs(): List<SongEntity> =
        libraryDao.likedNotDownloadedSongs()

    override suspend fun forgottenDownloadedSongs(cutoff: Long, limit: Int): List<SongEntity> =
        libraryDao.forgottenDownloadedSongs(cutoff, limit)

    override suspend fun coOccurringPlaylistVideoIds(seedVideoId: String): List<String> =
        libraryDao.coOccurringPlaylistVideoIds(seedVideoId)


    private companion object {
        const val TAG = "LibraryRepository"

        /** LibraryDao.searchLocalSongs'in SQL tarafındaki üst sınırı (100).
         *  Ön-filtre aday tavanı bu tavanla aynıdır. */
        const val SEARCH_PREFILTER_MAX = 100
    }

    private fun Song.toEntity() = SongEntity(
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
    )
}

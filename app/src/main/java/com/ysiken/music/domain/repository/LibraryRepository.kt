package com.ysiken.music.domain.repository

import com.ysiken.music.core.database.LocalCoverUpdate
import com.ysiken.music.core.database.PlaylistCoverSongTuple
import com.ysiken.music.core.database.PlaylistEntity
import com.ysiken.music.core.database.SearchHistoryEntity
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.domain.model.Song
import kotlinx.coroutines.flow.Flow

interface LibraryRepository {
    fun downloadedSongs(): Flow<List<SongEntity>>
    fun likedSongs(): Flow<List<SongEntity>>
    fun recentlyPlayed(limit: Int): Flow<List<SongEntity>>
    /** Geçmiş — sonsuz kapasiteli, kalıcı özel liste (kitaplıkta görünür). */
    fun playHistoryAll(): Flow<List<SongEntity>>
    fun likedAll(): Flow<List<SongEntity>>

    // REV11 Görev B — LIMIT'li pencere varyantları (imza kırma YOK; UI hattı
    // kaydırdıkça büyüyen pencereyi bunlardan okur — uzun liste dps fix'i).
    fun playHistoryWindow(limit: Int): Flow<List<SongEntity>>
    fun playHistoryCount(): Flow<Int>
    fun likedWindow(limit: Int): Flow<List<SongEntity>>
    fun likedCount(): Flow<Int>
    fun downloadedWindow(limit: Int): Flow<List<SongEntity>>
    fun downloadedVisibleCount(): Flow<Int>
    suspend fun removeFromHistory(videoId: String)
    suspend fun clearHistory()
    fun downloadedArtists(): Flow<List<String>>
    fun downloadedSongsByArtist(artist: String): Flow<List<SongEntity>>
    fun totalDownloadedBytes(): Flow<Long>
    fun downloadedCount(): Flow<Int>
    fun playlists(): Flow<List<PlaylistEntity>>
    fun playlistSongs(playlistId: Long): Flow<List<SongEntity>>
    fun playlistSongWindow(playlistId: Long, limit: Int): Flow<List<SongEntity>>
    fun playlistSongCountFlow(playlistId: Long): Flow<Int>
    fun playlistCoverSongTuples(): Flow<List<PlaylistCoverSongTuple>>
    fun downloadedVideoIds(): Flow<List<String>>
    fun likedVideoIds(): Flow<List<String>>
    fun searchHistory(): Flow<List<SearchHistoryEntity>>

    suspend fun songById(videoId: String): SongEntity?
    suspend fun getSongsByIds(videoIds: List<String>): List<SongEntity>
    suspend fun recentlyDownloaded(limit: Int): List<SongEntity>
    /** REV9 K2 köprüsü — indirilen TÜM satırlar (hidden dahil) bir-kerelik
     *  okuma; normalize-anahtar karşılaştırması KOTLIN'de yapılır (SQL'de
     *  normalize OLMAZ). */
    suspend fun downloadedSongsOnce(): List<SongEntity>

    /** Clears downloaded=1 rows whose audio file no longer exists on disk. Returns count.
     *  REV9 A2: artık ters yönü de kapsar — musicDir'de hiçbir satırın
     *  referans etmediği VE yaşı ≥ 24 saat olan dosyalar silinir. */
    suspend fun reconcileDownloads(): Int

    /** REV9 B2 — "İndirileni Sil" TEK kaynak: ses dosyası + yerel thumb +
     *  yerel kapak dosyaları silinir, DB indirme işaretleri temizlenir
     *  (markNotDownloaded). Üç eski kopya (AppViewModel.deleteDownload / R2
     *  hattı / LibraryViewModel.commitDelete) BUNA inceltilmiştir — kapak
     *  temizliği artık TÜM silme yollarında aynıdır. */
    suspend fun deleteDownloadedFiles(videoId: String): Boolean

    suspend fun toggleLike(song: Song): Boolean
    suspend fun setLiked(song: Song, liked: Boolean): Boolean
    /** @param source "user" (manuel tıklama) veya "radio" (otomatik kuyruk) — tohum skoru ayırımı için */
    suspend fun recordPlay(song: Song, source: String? = null)
    suspend fun addDownloaded(
        song: Song,
        filePath: String,
        sizeBytes: Long,
        localThumbPath: String? = null,
        localCoverPath: String? = null,
    )
    suspend fun removeDownload(videoId: String)

    /** TÜM indirilen dosyalar (pasif/hidden dahil) — Hi-Fi dosya yönetimi. */
    fun downloadedFilesIncludingHidden(): Flow<List<SongEntity>>

    /** Hi-Fi dosyası aktif/pasif anahtarı: pasif → kitaplık listelerinden gizlenir. */
    suspend fun setFileHidden(videoId: String, hidden: Boolean)

    suspend fun createPlaylist(name: String): Long
    suspend fun deletePlaylist(id: Long)
    /** Playlist 3-nokta menüsü: yeniden adlandır (kullanıcı isteği 2026-10-03). */
    suspend fun renamePlaylist(id: Long, name: String)
    /** Görev P — playlist "Otomatik İndir" anahtarı (3-nokta menü switch'i). */
    suspend fun setPlaylistAutoDownload(id: Long, enabled: Boolean)

    /** FAZ 3 — playlist'e özel kapak yolu (FAZ 2 kolonu): null → otomatik kapak.
     *  Kapak DOSYASININ yazılması/silinmesi çağıranın (CoverStorageHelper)
     *  sorumluluğundadır; burada yalnız işaret güncellenir. */
    suspend fun updateCustomCover(playlistId: Long, path: String?)

    /** FAZ 3 — tek playlist okuma: kapak değişiminde ESKİ yolu taze okumak için
     *  (akış değeri bayat olabilir; silinecek dosya yanlış seçilmesin). */
    suspend fun playlistById(id: Long): PlaylistEntity?

    suspend fun addToPlaylist(playlistId: Long, song: Song)

    /** FAZ 4 — içe aktarma toplu yazımı: tek transaction'da dedup + tek COUNT
     *  pozisyon; [addToPlaylist]'in N kez çağrılmasıyla aynı sonucu verir. */
    suspend fun addToPlaylistBatch(playlistId: Long, songs: List<Song>)

    /** Görev R2 — playlistten şarkı çıkar (üye satırını siler; songs satırına dokunmaz). */
    suspend fun removeSongFromPlaylist(playlistId: Long, videoId: String)
    suspend fun removeSongFromPlaylistDense(playlistId: Long, videoId: String): Int? = null
    suspend fun restoreSongToPlaylist(playlistId: Long, song: Song, position: Int?) {}
    /** Görev R2 — şarkının KAÇ kullanıcı playlistinde kayıtlı olduğu (bir liste hariç).
     *  Yalnız playlist_songs sayılır: Geçmiş/Beğenilenler/Sesle Bulunanlar dışarıda. */
    suspend fun playlistCountOfSong(videoId: String, excludePlaylistId: Long): Int

    suspend fun deleteDownloadedFilesBatch(entities: List<SongEntity>): Int = 0
    suspend fun unlikeAll(ids: Collection<String>) {}
    suspend fun removeFromHistoryAll(ids: Collection<String>) {}

    suspend fun addSearchHistory(query: String)
    suspend fun deleteSearchHistory(query: String)
    suspend fun clearSearchHistory()

    suspend fun searchLocalSongs(query: String, limit: Int = 40): List<SongEntity> = emptyList()
    suspend fun playlistNamesForVideoIds(videoIds: List<String>): Map<String, List<String>> = emptyMap()
    suspend fun downloadedSongsMissingCovers(): List<SongEntity> = emptyList()
    suspend fun updateLocalCovers(
        videoId: String,
        localThumbPath: String?,
        localCoverPath: String?,
        thumbnailHigh: String?,
    ) {}
    suspend fun updateLocalCoversBatch(updates: List<LocalCoverUpdate>) {
        for (update in updates) {
            updateLocalCovers(
                videoId = update.videoId,
                localThumbPath = update.localThumbPath,
                localCoverPath = update.localCoverPath,
                thumbnailHigh = update.thumbnailHigh,
            )
        }
    }
    suspend fun smartOfflineMixCandidates(
        since: Long,
        minPlays: Int = 3,
        limit: Int = 50,
    ): List<SongEntity> = emptyList()
    suspend fun smartOfflineMixDownloadedBytes(since: Long, minPlays: Int = 3): Long = 0L
    suspend fun likedNotDownloadedSongs(): List<SongEntity> = emptyList()
    suspend fun forgottenDownloadedSongs(cutoff: Long, limit: Int = 15): List<SongEntity> = emptyList()
    suspend fun coOccurringPlaylistVideoIds(seedVideoId: String): List<String> = emptyList()
}


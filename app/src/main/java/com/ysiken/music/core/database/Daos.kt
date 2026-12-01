package com.ysiken.music.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

import androidx.room.Upsert

@Dao
interface LibraryDao {

    @Upsert
    suspend fun upsertSong(song: SongEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSongIgnore(song: SongEntity): Long

    @Update
    suspend fun updateSong(song: SongEntity)

    @Query(
        "UPDATE songs " +
            "SET liked = NOT liked, " +
            "likedAt = CASE WHEN NOT liked THEN :nowMillis ELSE NULL END, " +
            "likedStateChangedAt = :nowMillis, " +
            "autoDownloadEligible = 1 " +
            "WHERE videoId = :videoId"
    )
    suspend fun toggleLikeAtomic(videoId: String, nowMillis: Long): Int

    @Query(
        "UPDATE songs " +
            "SET liked = :liked, " +
            "likedAt = CASE WHEN :liked = 1 THEN :nowMillis ELSE NULL END, " +
            "likedStateChangedAt = :nowMillis, " +
            "autoDownloadEligible = 1 " +
            "WHERE videoId = :videoId"
    )
    suspend fun setLikedAtomic(videoId: String, liked: Boolean, nowMillis: Long): Int

    @Query(
        "UPDATE songs SET liked = 1, likedAt = :nowMillis, likedStateChangedAt = :nowMillis, autoDownloadEligible = 0 " +
            "WHERE videoId = :videoId"
    )
    suspend fun setSyncedLikedAtomic(videoId: String, nowMillis: Long): Int

    @Query("SELECT liked FROM songs WHERE videoId = :videoId")
    suspend fun isSongLiked(videoId: String): Boolean?

    @Transaction
    suspend fun ensureAndToggleLikeAtomic(
        seedEntity: SongEntity,
        nowMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        insertSongIgnore(seedEntity.copy(liked = false, likedAt = null, likedStateChangedAt = nowMillis))
        toggleLikeAtomic(seedEntity.videoId, nowMillis)
        return isSongLiked(seedEntity.videoId) ?: false
    }

    @Transaction
    suspend fun ensureAndSetLikedAtomic(
        seedEntity: SongEntity,
        liked: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val updated = setLikedAtomic(seedEntity.videoId, liked, nowMillis)
        if (updated == 0) {
            val inserted = insertSongIgnore(
                seedEntity.copy(
                    liked = liked,
                    likedAt = if (liked) nowMillis else null,
                    likedStateChangedAt = nowMillis,
                )
            )
            if (inserted == -1L) {
                setLikedAtomic(seedEntity.videoId, liked, nowMillis)
            }
        }
        return isSongLiked(seedEntity.videoId) ?: liked
    }

    @Transaction
    suspend fun ensureAndSetSyncedLikedAtomic(
        seedEntity: SongEntity,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val updated = setSyncedLikedAtomic(seedEntity.videoId, nowMillis)
        if (updated == 0) {
            val inserted = insertSongIgnore(
                seedEntity.copy(
                    liked = true,
                    likedAt = nowMillis,
                    likedStateChangedAt = nowMillis,
                    autoDownloadEligible = false,
                ),
            )
            if (inserted == -1L) setSyncedLikedAtomic(seedEntity.videoId, nowMillis)
        }
    }

    @Query(
        "UPDATE songs SET playCount = playCount + 1, lastPlayedAt = :now, " +
            "playSource = COALESCE(:source, playSource) WHERE videoId = :videoId"
    )
    suspend fun incrementPlayCount(videoId: String, now: Long, source: String?): Int

    @Query(
        "UPDATE songs SET downloaded = 1, filePath = :filePath, fileSizeBytes = :sizeBytes, " +
            "localThumbPath = COALESCE(:localThumbPath, localThumbPath), " +
            "localCoverPath = COALESCE(:localCoverPath, localCoverPath), " +
            "thumbnailHigh = COALESCE(:thumbnailHigh, thumbnailHigh), " +
            "downloadedAt = :downloadedAt WHERE videoId = :videoId"
    )
    suspend fun updateDownloaded(
        videoId: String,
        filePath: String,
        sizeBytes: Long,
        localThumbPath: String?,
        localCoverPath: String?,
        thumbnailHigh: String?,
        downloadedAt: Long,
    ): Int

    @Transaction
    suspend fun recordPlayAtomic(song: SongEntity, now: Long, source: String?) {
        val updated = incrementPlayCount(song.videoId, now, source)
        if (updated == 0) {
            val initial = song.copy(
                playCount = 1,
                lastPlayedAt = now,
                playSource = source,
            )
            val inserted = insertSongIgnore(initial)
            if (inserted == -1L) {
                incrementPlayCount(song.videoId, now, source)
            }
        }
    }

    @Transaction
    suspend fun addDownloadedAtomic(
        song: SongEntity,
        filePath: String,
        sizeBytes: Long,
        localThumbPath: String?,
        localCoverPath: String?,
        downloadedAt: Long,
    ) {
        val updated = updateDownloaded(
            videoId = song.videoId,
            filePath = filePath,
            sizeBytes = sizeBytes,
            localThumbPath = localThumbPath,
            localCoverPath = localCoverPath,
            thumbnailHigh = song.thumbnailHigh,
            downloadedAt = downloadedAt,
        )
        if (updated == 0) {
            val initial = song.copy(
                downloaded = true,
                filePath = filePath,
                fileSizeBytes = sizeBytes,
                localThumbPath = localThumbPath ?: song.localThumbPath,
                localCoverPath = localCoverPath ?: song.localCoverPath,
                downloadedAt = downloadedAt,
                hidden = false,
            )
            val inserted = insertSongIgnore(initial)
            if (inserted == -1L) {
                updateDownloaded(
                    videoId = song.videoId,
                    filePath = filePath,
                    sizeBytes = sizeBytes,
                    localThumbPath = localThumbPath,
                    localCoverPath = localCoverPath,
                    thumbnailHigh = song.thumbnailHigh,
                    downloadedAt = downloadedAt,
                )
            }
        }
    }

    @Query("SELECT * FROM songs WHERE downloaded = 1 AND hidden = 0 ORDER BY downloadedAt DESC LIMIT 500")
    fun downloadedSongs(): Flow<List<SongEntity>>

    /** Hi-Fi dosya yönetimi: pasif (hidden) dosyalar da dahil. */
    @Query("SELECT * FROM songs WHERE downloaded = 1 ORDER BY downloadedAt DESC LIMIT 500")
    fun downloadedFilesIncludingHidden(): Flow<List<SongEntity>>

    @Query("SELECT * FROM songs WHERE downloaded = 1 AND hidden = 0 ORDER BY downloadedAt DESC")
    suspend fun downloadedSongsOnce(): List<SongEntity>

    @Query("SELECT * FROM songs WHERE liked = 1 ORDER BY likedAt DESC LIMIT 500")
    fun likedSongs(): Flow<List<SongEntity>>

    @Query("SELECT videoId FROM songs WHERE liked = 1")
    fun likedVideoIds(): Flow<List<String>>

    @Query("SELECT * FROM songs WHERE lastPlayedAt IS NOT NULL ORDER BY lastPlayedAt DESC LIMIT :limit")
    fun recentlyPlayed(limit: Int = 12): Flow<List<SongEntity>>

    // Infinite history — playHistoryAll has no hard cap limit for full-play and bulk actions.
    @Query("SELECT * FROM songs WHERE lastPlayedAt IS NOT NULL ORDER BY lastPlayedAt DESC")
    fun playHistoryAll(): Flow<List<SongEntity>>

    // ═══ REV11 Görev B — uzun liste performansı: LIMIT'li PENCERE sorguları ═══
    // Kullanıcı: 440 şarkılı Geçmiş'i kaydırırken dps düşüyor; görünmeyen uzak
    // satırlar listeye anında katılmasın. Legacy list signatures are capped
    // above; window queries remain the preferred incremental read path. LIMIT
    // param'lı Room Flow migration GEREKTİRMEZ (recentlyPlayed emsali — şema
    // dokunulmaz). Pencere yalnız BÜYÜR (offset 0'dan): uzak sayfa boşaltma,
    // scroll-anchor/anahtar karmaşası + Bellek kazancı ölçülmeden yapılmaz.
    @Query("SELECT * FROM songs WHERE lastPlayedAt IS NOT NULL ORDER BY lastPlayedAt DESC LIMIT :limit")
    fun playHistoryWindow(limit: Int): Flow<List<SongEntity>>

    /** Başıktaki gerçek toplam (PlaylistsContent "Geçmiş n" sayacı pencereden
     *  bağımsız doğru kalsın diye). */
    @Query("SELECT COUNT(*) FROM songs WHERE lastPlayedAt IS NOT NULL")
    fun playHistoryCount(): Flow<Int>

    /** Ev/raf penceresi: pasif Hi-Fi dosyaları (hidden = 1) kitaplık
     *  listelerinde görünmediğinden pencere de onları akıtmaz. Sıralama
     *  (liked, likedAt) indeksini kullanır. */
    @Query("SELECT * FROM songs WHERE liked = 1 AND hidden = 0 ORDER BY likedAt DESC LIMIT :limit")
    fun likedWindow(limit: Int): Flow<List<SongEntity>>

    /** Pencereyle aynı görünürlük kümesi (hidden = 0) — "daha fazla yükle"
     *  karşılaştırması pencerenin asla ulaşamayacağı gizli satırları saymaz. */
    @Query("SELECT COUNT(*) FROM songs WHERE liked = 1 AND hidden = 0")
    fun likedCount(): Flow<Int>

    @Query("SELECT * FROM songs WHERE downloaded = 1 AND hidden = 0 ORDER BY downloadedAt DESC LIMIT :limit")
    fun downloadedWindow(limit: Int): Flow<List<SongEntity>>

    /** GÖRÜNÜR indirme sayısı (hidden=0) — mevcut downloadedCount() hidden'ı
     *  SAYAR, listeyle uyuşmaz; pencere hasMore karşılaştırması görünür sayı
     *  kullanır. */
    @Query("SELECT COUNT(*) FROM songs WHERE downloaded = 1 AND hidden = 0")
    fun downloadedVisibleCount(): Flow<Int>

    @Query("UPDATE songs SET lastPlayedAt = NULL, playSource = NULL WHERE videoId = :videoId")
    suspend fun removeFromHistory(videoId: String)

    @Query("UPDATE songs SET lastPlayedAt = NULL, playSource = NULL WHERE lastPlayedAt IS NOT NULL")
    suspend fun clearHistory()

    /** P2 (release-readiness): likedAll tam kuyruk döndürür — eski LIMIT 500
     *  tam-kuyruk doktriniyle çelişiyordu (likedSongsOnce zaten limitsizdi;
     *  kuyruk persist/radyo/playlist tüketicileri tam liste bekler).
     *  (liked, likedAt) bileşik indeksi filtre+sıralamayı karşılar. */
    @Query("SELECT * FROM songs WHERE liked = 1 ORDER BY likedAt DESC")
    fun likedAll(): Flow<List<SongEntity>>

    /** Faz 5b — eşitleme motorunun tek seferlik beğeni okuması (şema değişmez). */
    @Query("SELECT * FROM songs WHERE liked = 1 ORDER BY likedAt DESC")
    suspend fun likedSongsOnce(): List<SongEntity>

    /** Sık Dinlenenler: pencere içinde dinlenen, en çok çalınan parçalar
     *  (playCount/lastPlayedAt Room'da zaten var — şema değişikliği YOK). */
    @Query(
        "SELECT * FROM songs WHERE lastPlayedAt IS NOT NULL AND lastPlayedAt >= :since AND playCount > 0 " +
            "ORDER BY playCount DESC LIMIT :limit",
    )
    suspend fun frequentPlays(since: Long, limit: Int = 15): List<SongEntity>

    @Query("SELECT * FROM songs WHERE downloaded = 1 AND hidden = 0 ORDER BY downloadedAt DESC LIMIT :limit")
    suspend fun recentlyDownloaded(limit: Int = 8): List<SongEntity>

    @Query("SELECT * FROM songs WHERE videoId = :videoId")
    suspend fun songById(videoId: String): SongEntity?

    @Query("SELECT * FROM songs WHERE videoId IN (:videoIds)")
    suspend fun getSongsByIdsBatch(videoIds: List<String>): List<SongEntity>

    @Transaction
    suspend fun getSongsByIds(videoIds: List<String>): List<SongEntity> {
        if (videoIds.isEmpty()) return emptyList()
        return videoIds.chunked(900).flatMap { getSongsByIdsBatch(it) }
    }

    @Transaction
    suspend fun getSongsByIdsChunked(videoIds: List<String>): List<SongEntity> =
        getSongsByIds(videoIds)

    @Query("SELECT * FROM songs WHERE downloaded = 1 AND hidden = 0 AND artist = :artist ORDER BY title LIMIT 500")
    fun downloadedSongsByArtist(artist: String): Flow<List<SongEntity>>

    @Query("SELECT DISTINCT artist FROM songs WHERE downloaded = 1 AND hidden = 0 ORDER BY artist")
    fun downloadedArtists(): Flow<List<String>>

    @Query("SELECT COALESCE(SUM(fileSizeBytes), 0) FROM songs WHERE downloaded = 1 AND hidden = 0")
    fun totalDownloadedBytes(): Flow<Long>

    @Query("SELECT COUNT(*) FROM songs WHERE downloaded = 1 AND hidden = 0")
    fun downloadedCount(): Flow<Int>

    /** Hi-Fi dosyası aktif/pasif anahtarı: pasif = kitaplık listelerinde görünmez. */
    @Query("UPDATE songs SET hidden = :hidden WHERE videoId = :videoId")
    suspend fun setHidden(videoId: String, hidden: Boolean)

    @Query("UPDATE songs SET downloaded = 0, filePath = NULL, fileSizeBytes = 0, downloadedAt = NULL WHERE videoId = :videoId")
    suspend fun markNotDownloaded(videoId: String)

    @Query("SELECT videoId, filePath FROM songs WHERE downloaded = 1")
    suspend fun downloadedFileRefs(): List<DownloadedFileRef>

    @Query("UPDATE songs SET downloaded = 0, filePath = NULL, fileSizeBytes = 0, downloadedAt = NULL WHERE videoId IN (:ids)")
    suspend fun markNotDownloadedBatch(ids: List<String>)

    @Transaction
    suspend fun markNotDownloadedChunked(ids: List<String>) {
        ids.chunked(900).forEach { markNotDownloadedBatch(it) }
    }

    @Query("UPDATE songs SET liked = 0, likedAt = NULL, likedStateChangedAt = :nowMillis WHERE videoId IN (:ids)")
    suspend fun unlikeBatch(ids: List<String>, nowMillis: Long = System.currentTimeMillis())

    @Transaction
    suspend fun unlikeChunked(ids: List<String>, nowMillis: Long = System.currentTimeMillis()) {
        ids.chunked(900).forEach { unlikeBatch(it, nowMillis) }
    }

    @Query("UPDATE songs SET lastPlayedAt = NULL, playSource = NULL WHERE videoId IN (:ids)")
    suspend fun removeFromHistoryBatch(ids: List<String>)

    @Transaction
    suspend fun removeFromHistoryChunked(ids: List<String>) {
        ids.chunked(900).forEach { removeFromHistoryBatch(it) }
    }

    // REV9 Görev 7 (2026-10-06): `incrementPlayCount` SİLİNDİ (REV8 K4) —
    // çağıranı yoktu; oynatma sayımı `upsertSong` üzerinden recordPlay'de
    // (LibraryRepositoryImpl) yapılıyor.

    // Playlists
    @Insert
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Query("UPDATE playlists SET name = :name WHERE id = :id")
    suspend fun renamePlaylist(id: Long, name: String)

    /** Görev P — playlist "Otomatik İndir" anahtarı (3-nokta menü switch'i):
     *  true → listeye SONRADAN eklenen şarkılar oto-indirilir. */
    @Query("UPDATE playlists SET autoDownload = :enabled WHERE id = :id")
    suspend fun setPlaylistAutoDownload(id: Long, enabled: Boolean)

    /** REV9 B1 — playlist silme ÜYELİKLERİ DE siler (tek transaction): aksi
     *  halde playlist_songs satırları YETİM kalır, R2 disk kuralı
     *  (playlistCountOfSong) sonsuza dek "başka listede var" deyip dosyayı
     *  silmez (sessiz depolama sızıntısı). FK CASCADE migration BİLİNÇLİ
     *  YAPILMADI (MusicDatabase'e dokunma — MIGRATION_7_8 dalga 1'de eklendi);
     *  manuel temizlik aynı sonucu migration'sız verir. */
    @Transaction
    suspend fun deletePlaylist(id: Long) {
        deletePlaylistMembers(id)
        deletePlaylistRow(id)
    }

    @Query("DELETE FROM playlist_songs WHERE playlistId = :id")
    suspend fun deletePlaylistMembers(id: Long)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylistRow(id: Long)

    @Query("SELECT * FROM playlists ORDER BY createdAt DESC")
    fun playlists(): Flow<List<PlaylistEntity>>

    /** Faz 5b — eşitleme motorunun tek seferlik liste okuması (şema değişmez). */
    @Query("SELECT * FROM playlists ORDER BY createdAt ASC")
    suspend fun playlistsOnce(): List<PlaylistEntity>

    @Query("SELECT * FROM playlists WHERE id = :id")
    suspend fun playlistById(id: Long): PlaylistEntity?

    /** FAZ 2 — playlist'e özel kapak yolu (null → otomatik kapak). Kapak
     *  DOSYASININ yaşam döngüsü repo'da yönetilir (silme temizliği). */
    @Query("UPDATE playlists SET customCoverPath = :path WHERE id = :playlistId")
    suspend fun updateCustomCover(playlistId: Long, path: String?)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addSongToPlaylist(ref: PlaylistSongCrossRef)

    @Query("DELETE FROM playlist_songs WHERE playlistId = :playlistId AND videoId = :videoId")
    suspend fun removeSongFromPlaylist(playlistId: Long, videoId: String)

    @Query("SELECT COUNT(*) FROM playlist_songs WHERE playlistId = :playlistId")
    suspend fun playlistSongCount(playlistId: Long): Int

    /** Görev R2 — şarkı KAÇ kullanıcı playlistinde kayıtlı (belirtilen liste
     *  hariç)? Sorgu yalnız playlist_songs tablosuna bakar: Geçmiş /
     *  Beğenilenler / Sesle Bulunanlar songs-tablosu kolonları olduklarından
     *  (playlist DEĞİL) bu sayımın DOĞAL olarak dışındadırlar — yani
     *  "geçmiş hariç" kuralı burada yapısal olarak garanti altındadır. */
    @Query("SELECT COUNT(*) FROM playlist_songs INNER JOIN playlists ON playlist_songs.playlistId = playlists.id WHERE playlist_songs.videoId = :videoId AND playlist_songs.playlistId != :excludePlaylistId")
    suspend fun playlistCountOfSong(videoId: String, excludePlaylistId: Long): Int

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_songs WHERE playlistId = :playlistId")
    suspend fun nextPlaylistPosition(playlistId: Long): Int

    @Query("SELECT position FROM playlist_songs WHERE playlistId = :playlistId AND videoId = :videoId")
    suspend fun playlistPositionOf(playlistId: Long, videoId: String): Int?

    @Query("UPDATE playlist_songs SET position = position - 1 WHERE playlistId = :playlistId AND position > :removed")
    suspend fun shiftDownAfter(playlistId: Long, removed: Int)

    @Query("UPDATE playlist_songs SET position = position + 1 WHERE playlistId = :playlistId AND position >= :from")
    suspend fun shiftUpFrom(playlistId: Long, from: Int)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCrossRefIgnore(ref: PlaylistSongCrossRef): Long

    @Transaction
    suspend fun removeSongFromPlaylistDense(playlistId: Long, videoId: String): Int? {
        val pos = playlistPositionOf(playlistId, videoId) ?: return null
        removeSongFromPlaylist(playlistId, videoId)
        shiftDownAfter(playlistId, pos)
        return pos
    }

    @Transaction
    suspend fun restoreSongToPlaylist(playlistId: Long, song: SongEntity, position: Int?) {
        if (songById(song.videoId) == null) upsertSong(song)
        if (playlistPositionOf(playlistId, song.videoId) != null) return
        val end = nextPlaylistPosition(playlistId)
        val pos = position?.coerceIn(0, end) ?: end
        if (pos < end) shiftUpFrom(playlistId, pos)
        insertCrossRefIgnore(PlaylistSongCrossRef(playlistId, song.videoId, pos))
    }

    @Transaction
    suspend fun appendSongToPlaylist(playlistId: Long, song: SongEntity) {
        // Never REPLACE: wiping the row would drop liked/downloaded/playCount state
        // for songs already in the library. Link the existing row, insert only new ones.
        val existing = songById(song.videoId)
        if (existing == null) upsertSong(song)
        if (playlistPositionOf(playlistId, song.videoId) != null) return
        val position = nextPlaylistPosition(playlistId)
        insertCrossRefIgnore(PlaylistSongCrossRef(playlistId, song.videoId, position))
    }

    /** FAZ 4 — içe aktarma toplu yazımı: O(N²) tek-tek COUNT/songById yerine TEK
     *  transaction. Davranış [appendSongToPlaylist] ile aynı kalır:
     *  - kuyruk pozisyonu TEK COUNT ile alınır, döngüde yeniden sorgulanmaz;
     *  - listeye zaten ekli videoId'ler TEK sorguyla bellekte dedup edilir (atlanır);
     *  - kütüphanede VAR OLAN songs satırları EZİLMEZ (liked/downloaded/playCount
     *    korunur — yalnız eksik satırlar toplu insert edilir). */
    @Transaction
    suspend fun appendSongsBatch(playlistId: Long, songs: List<SongEntity>) {
        if (songs.isEmpty()) return
        val already = playlistVideoIds(playlistId).toHashSet()
        val toAppend = songs.distinctBy { it.videoId }
            .filterNot { it.videoId in already }
        if (toAppend.isEmpty()) return
        val existing = HashSet<String>(toAppend.size * 2)
        toAppend.map { it.videoId }.chunked(900).forEach { chunk ->
            existing.addAll(existingSongVideoIds(chunk))
        }
        val newRows = toAppend.filterNot { it.videoId in existing }
        if (newRows.isNotEmpty()) {
            newRows.chunked(500).forEach { upsertSongs(it) }
        }
        var position = nextPlaylistPosition(playlistId)
        val crossRefs = toAppend.map { PlaylistSongCrossRef(playlistId, it.videoId, position++) }
        crossRefs.chunked(900).forEach { addSongsToPlaylist(it) }
    }

    @Query("SELECT videoId FROM playlist_songs WHERE playlistId = :playlistId")
    suspend fun playlistVideoIds(playlistId: Long): List<String>

    @Query("SELECT videoId FROM songs WHERE videoId IN (:videoIds)")
    suspend fun existingSongVideoIds(videoIds: List<String>): List<String>

    @Transaction
    suspend fun existingSongVideoIdsChunked(videoIds: List<String>): List<String> {
        if (videoIds.isEmpty()) return emptyList()
        return videoIds.chunked(900).flatMap { existingSongVideoIds(it) }
    }

    @Upsert
    suspend fun upsertSongs(songs: List<SongEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addSongsToPlaylist(refs: List<PlaylistSongCrossRef>)

    @Query(
        "SELECT songs.* FROM songs INNER JOIN playlist_songs ON songs.videoId = playlist_songs.videoId " +
            "WHERE playlist_songs.playlistId = :playlistId ORDER BY playlist_songs.position ASC"
    )
    fun playlistSongs(playlistId: Long): Flow<List<SongEntity>>

    @Query(
        "SELECT songs.* FROM songs INNER JOIN playlist_songs ON songs.videoId = playlist_songs.videoId " +
            "WHERE playlist_songs.playlistId = :playlistId ORDER BY playlist_songs.position ASC LIMIT :limit"
    )
    fun playlistSongWindow(playlistId: Long, limit: Int): Flow<List<SongEntity>>

    @Query("SELECT COUNT(*) FROM playlist_songs WHERE playlistId = :playlistId")
    fun playlistSongCountFlow(playlistId: Long): Flow<Int>

    @Query(
        "SELECT playlist_songs.playlistId, songs.videoId, songs.thumbnail, songs.localThumbPath FROM playlist_songs " +
            "INNER JOIN songs ON playlist_songs.videoId = songs.videoId " +
            "WHERE playlist_songs.position < 4 " +
            "ORDER BY playlist_songs.playlistId, playlist_songs.position ASC"
    )
    fun playlistCoverSongTuples(): Flow<List<PlaylistCoverSongTuple>>

    @Query(
        "SELECT playlist_songs.videoId, playlists.name AS playlistName FROM playlist_songs " +
            "INNER JOIN playlists ON playlist_songs.playlistId = playlists.id " +
            "WHERE playlist_songs.videoId IN (:videoIds)"
    )
    suspend fun playlistNamesForVideoIdsBatch(videoIds: List<String>): List<PlaylistSongNameTuple>

    @Transaction
    suspend fun playlistNamesForVideoIds(videoIds: List<String>): List<PlaylistSongNameTuple> {
        if (videoIds.isEmpty()) return emptyList()
        return videoIds.chunked(900).flatMap { playlistNamesForVideoIdsBatch(it) }
    }

    @Transaction
    suspend fun playlistNamesForVideoIdsChunked(videoIds: List<String>): List<PlaylistSongNameTuple> =
        playlistNamesForVideoIds(videoIds)

    @Query("SELECT videoId FROM songs WHERE downloaded = 1 AND hidden = 0")
    fun downloadedVideoIds(): Flow<List<String>>

    // --- Ana sayfa öneri algoritması: tohum sorguları ---

    @Query("SELECT * FROM songs WHERE liked = 1 ORDER BY likedAt DESC LIMIT :poolSize")
    suspend fun getRecentLikedSeedPool(poolSize: Int = 30): List<SongEntity>

    @Query("SELECT * FROM (SELECT * FROM songs WHERE downloaded = 1 AND hidden = 0 ORDER BY playCount DESC LIMIT 10) ORDER BY RANDOM() LIMIT 1")
    suspend fun getTopDownloadedSeed(): SongEntity?

    @Query("SELECT id AS playlistId, name AS playlistName FROM playlists ORDER BY RANDOM() LIMIT 1")
    suspend fun getRandomPlaylist(): PlaylistSeedRow?

    @Query("SELECT videoId FROM playlist_songs WHERE playlistId = :playlistId ORDER BY RANDOM() LIMIT 1")
    suspend fun getRandomSongFromPlaylist(playlistId: Long): String?

    @Query("SELECT * FROM songs WHERE liked = 1 AND (lastPlayedAt IS NULL OR lastPlayedAt < :cutoff) LIMIT 12")
    suspend fun getForgottenFavorites(cutoff: Long): List<SongEntity>

    @Query(
        "SELECT artist AS artist, MAX(artistBrowseId) AS artistBrowseId, SUM(playCount) AS playCountSum, COUNT(*) AS songCount " +
            "FROM songs WHERE artist != '' AND artistBrowseId IS NOT NULL " +
            "GROUP BY artistBrowseId ORDER BY (SUM(playCount) * 3 + COUNT(*)) DESC LIMIT :limit"
    )
    suspend fun getTopArtistsWithBrowseId(limit: Int = 5): List<ArtistAffinity>

    @Query(
        "SELECT videoId FROM (SELECT videoId FROM songs WHERE artistBrowseId = :browseId AND hidden = 0 ORDER BY playCount DESC LIMIT 10) ORDER BY RANDOM() LIMIT 1"
    )
    suspend fun getTopSongOfArtist(browseId: String): String?

    @Query("SELECT videoId FROM songs")
    suspend fun getAllLibraryVideoIds(): List<String>

    @Query("SELECT * FROM songs WHERE hidden = 0 ORDER BY downloaded DESC, liked DESC, playCount DESC")
    suspend fun getAllSearchableSongs(): List<SongEntity>


    @Query(
        "SELECT * FROM songs WHERE hidden = 0 AND (" +
            "title LIKE '%' || :query || '%' OR " +
            "artist LIKE '%' || :query || '%' OR " +
            "albumName LIKE '%' || :query || '%'" +
            ") ORDER BY downloaded DESC, liked DESC, playCount DESC " +
            "LIMIT CASE WHEN :limit <= 0 THEN 40 WHEN :limit > 100 THEN 100 ELSE :limit END"
    )
    suspend fun searchLocalSongs(query: String, limit: Int = 40): List<SongEntity>

    @Query(
        "SELECT * FROM songs WHERE downloaded = 1 AND hidden = 0 " +
            "AND (localThumbPath IS NULL OR localThumbPath = '' OR localCoverPath IS NULL OR localCoverPath = '')"
    )
    suspend fun downloadedSongsMissingCovers(): List<SongEntity>

    @Query(
        "UPDATE songs SET localThumbPath = COALESCE(:localThumbPath, localThumbPath), " +
            "localCoverPath = COALESCE(:localCoverPath, localCoverPath), " +
            "thumbnailHigh = COALESCE(:thumbnailHigh, thumbnailHigh) " +
            "WHERE videoId = :videoId"
    )
    suspend fun updateLocalCovers(
        videoId: String,
        localThumbPath: String?,
        localCoverPath: String?,
        thumbnailHigh: String?,
    )

    @Transaction
    suspend fun updateLocalCoversBatch(updates: List<LocalCoverUpdate>) {
        if (updates.isEmpty()) return
        for (update in updates) {
            updateLocalCovers(
                videoId = update.videoId,
                localThumbPath = update.localThumbPath,
                localCoverPath = update.localCoverPath,
                thumbnailHigh = update.thumbnailHigh,
            )
        }
    }

    @Query(
        "UPDATE songs SET localThumbPath = NULL, localCoverPath = NULL, thumbnailHigh = NULL " +
            "WHERE videoId = :videoId"
    )
    suspend fun clearLocalCovers(videoId: String)

    @Query(
        "SELECT * FROM songs WHERE downloaded = 0 AND hidden = 0 AND lastPlayedAt IS NOT NULL " +
            "AND lastPlayedAt >= :since AND playCount >= :minPlays " +
            "ORDER BY playCount DESC, lastPlayedAt DESC LIMIT :limit"
    )
    suspend fun smartOfflineMixCandidates(since: Long, minPlays: Int = 3, limit: Int = 50): List<SongEntity>

    @Query(
        "SELECT COALESCE(SUM(fileSizeBytes), 0) FROM songs WHERE downloaded = 1 AND hidden = 0 " +
            "AND lastPlayedAt IS NOT NULL AND lastPlayedAt >= :since AND playCount >= :minPlays"
    )
    suspend fun smartOfflineMixDownloadedBytes(since: Long, minPlays: Int = 3): Long

    @Query(
        "SELECT * FROM songs WHERE liked = 1 AND downloaded = 0 AND hidden = 0 " +
            "AND autoDownloadEligible = 1 ORDER BY likedAt DESC"
    )
    suspend fun likedNotDownloadedSongs(): List<SongEntity>

    @Query(
        "SELECT * FROM songs WHERE downloaded = 1 AND hidden = 0 AND " +
            "(lastPlayedAt IS NULL OR lastPlayedAt < :cutoff) " +
            "ORDER BY COALESCE(lastPlayedAt, downloadedAt, 0) ASC LIMIT :limit"
    )
    suspend fun forgottenDownloadedSongs(cutoff: Long, limit: Int = 15): List<SongEntity>

    @Query(
        "SELECT DISTINCT ps2.videoId FROM playlist_songs ps1 " +
            "INNER JOIN playlist_songs ps2 ON ps1.playlistId = ps2.playlistId " +
            "WHERE ps1.videoId = :seedVideoId AND ps2.videoId != :seedVideoId"
    )
    suspend fun coOccurringPlaylistVideoIds(seedVideoId: String): List<String>
}

@Dao
interface SearchHistoryDao {

    @Query("SELECT * FROM search_history ORDER BY searchedAt DESC " +
        "LIMIT CASE WHEN :limit <= 0 THEN 20 WHEN :limit > 100 THEN 100 ELSE :limit END")
    fun history(limit: Int = 20): Flow<List<SearchHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: SearchHistoryEntity)

    @Query("DELETE FROM search_history WHERE query = :query")
    suspend fun delete(query: String)

    @Query("DELETE FROM search_history")
    suspend fun clearAll()
}

/**
 * "Sesle Bulunanlar" DAO (Görev K): baloncuk/QS Tile tanımaları. En yeni
 * tanıma üstte (recognizedAt DESC); aynı şarkı yeniden tanınırsa satır üstüne
 * taşınır ([touch]), listeden çıkarma satır bazlıdır.
 */
@Dao
interface RecognitionHistoryDao {

    @Insert
    suspend fun insert(entry: RecognitionHistoryEntity): Long

    @Query("SELECT * FROM recognition_history WHERE videoId = :videoId LIMIT 1")
    suspend fun byVideoId(videoId: String): RecognitionHistoryEntity?

    /** Yeniden tanıma: satırı en üste taşır + başlık/sanatçı/kapağı tazeler. */
    @Query(
        "UPDATE recognition_history SET title = :title, artist = :artist, " +
            "thumbnail = :thumbnail, recognizedAt = :recognizedAt WHERE autoId = :autoId",
    )
    suspend fun touch(autoId: Long, title: String, artist: String, thumbnail: String?, recognizedAt: Long)

    @Query(
        "UPDATE recognition_history SET videoId = :videoId, title = :title, artist = :artist, " +
            "thumbnail = :thumbnail, recognizedAt = :recognizedAt WHERE autoId = :autoId",
    )
    suspend fun rekeyAndTouch(
        autoId: Long,
        videoId: String,
        title: String,
        artist: String,
        thumbnail: String?,
        recognizedAt: Long,
    )

    @Query("SELECT * FROM recognition_history ORDER BY recognizedAt DESC LIMIT 500")
    fun all(): Flow<List<RecognitionHistoryEntity>>

    @Query("SELECT COUNT(*) FROM recognition_history")
    fun count(): Flow<Int>

    @Query("DELETE FROM recognition_history WHERE autoId = :autoId")
    suspend fun removeById(autoId: Long)

    @Query("DELETE FROM recognition_history")
    suspend fun clearAll()
}

/**
 * "Takip Edilenler" DAO (Görev F): sanatçı takibi kalıcı listesi.
 * Aynı sanatçıyı yeniden takip etmek REPLACE ile satırı tazeler (followedAt
 * güncellenir, satır tekilleşir); unfollow satır bazlıdır.
 */
@Dao
interface FollowedArtistDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun follow(artist: FollowedArtistEntity)

    @Query("DELETE FROM followed_artists WHERE artistId = :artistId")
    suspend fun unfollow(artistId: String)

    @Query("SELECT EXISTS(SELECT 1 FROM followed_artists WHERE artistId = :artistId)")
    fun isFollowed(artistId: String): Flow<Boolean>

    @Query("SELECT * FROM followed_artists ORDER BY followedAt DESC LIMIT 500")
    fun followedAll(): Flow<List<FollowedArtistEntity>>

    @Query("SELECT * FROM followed_artists ORDER BY followedAt DESC LIMIT :limit")
    suspend fun followedOnce(limit: Int = 8): List<FollowedArtistEntity>

    /** Faz 5b — eşitleme motorunun sınırsız tek seferlik okuması. */
    @Query("SELECT * FROM followed_artists ORDER BY followedAt DESC")
    suspend fun followedAllOnce(): List<FollowedArtistEntity>
}

@Dao
interface LyricsDao {

    @Query("SELECT * FROM lyrics WHERE videoId = :videoId")
    suspend fun byVideoId(videoId: String): LyricsEntity?

    @Upsert
    suspend fun upsert(entity: LyricsEntity)

    @Query("DELETE FROM lyrics WHERE videoId = :videoId")
    suspend fun delete(videoId: String)

    @Query("SELECT COUNT(*) FROM lyrics")
    suspend fun count(): Int
}

@Dao
interface DownloadQueueDao {

    @Query("SELECT * FROM download_queue WHERE videoId = :videoId LIMIT 1")
    suspend fun byVideoId(videoId: String): DownloadQueueEntity?

    @Query("SELECT * FROM download_queue ORDER BY createdAt ASC")
    fun allFlow(): Flow<List<DownloadQueueEntity>>

    @Query("SELECT * FROM download_queue ORDER BY createdAt ASC")
    suspend fun allOnce(): List<DownloadQueueEntity>

    @Query("SELECT * FROM download_queue WHERE status IN (:statuses) ORDER BY createdAt ASC")
    suspend fun byStatuses(statuses: List<String>): List<DownloadQueueEntity>

    @Transaction
    suspend fun byStatusesChunked(statuses: List<String>): List<DownloadQueueEntity> {
        if (statuses.isEmpty()) return emptyList()
        if (statuses.size <= 900) return byStatuses(statuses)
        return statuses.chunked(900).flatMap { byStatuses(it) }
    }

    @Upsert
    suspend fun upsert(entity: DownloadQueueEntity)

    @Upsert
    suspend fun upsertAll(entities: List<DownloadQueueEntity>)

    @Query(
        "UPDATE download_queue SET status = :status, lastError = :error, " +
            "retryCount = :retryCount, updatedAt = :updatedAt WHERE videoId = :videoId"
    )
    suspend fun updateStatus(
        videoId: String,
        status: String,
        error: String?,
        retryCount: Int,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("DELETE FROM download_queue WHERE videoId = :videoId")
    suspend fun delete(videoId: String)

    @Query("DELETE FROM download_queue WHERE status = :status")
    suspend fun deleteByStatus(status: String)

    @Query("DELETE FROM download_queue")
    suspend fun clearAll()
}

data class PlaylistSeedRow(
    val playlistId: Long,
    val playlistName: String,
)

data class ArtistAffinity(
    val artist: String,
    val artistBrowseId: String,
    val playCountSum: Long,
    val songCount: Int,
)

data class PlaylistCoverSongTuple(
    val playlistId: Long,
    val videoId: String,
    val thumbnail: String,
    val localThumbPath: String?,
)

data class DownloadedFileRef(
    val videoId: String,
    val filePath: String?,
)

data class PlaylistSongNameTuple(
    val videoId: String,
    val playlistName: String,
)

data class LocalCoverUpdate(
    val videoId: String,
    val localThumbPath: String?,
    val localCoverPath: String?,
    val thumbnailHigh: String?,
)

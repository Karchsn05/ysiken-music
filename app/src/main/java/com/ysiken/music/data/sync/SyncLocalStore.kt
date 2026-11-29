package com.ysiken.music.data.sync

import com.ysiken.music.core.database.FollowedArtistDao
import com.ysiken.music.core.database.FollowedArtistEntity
import com.ysiken.music.core.database.LibraryDao
import com.ysiken.music.core.database.PlaylistEntity
import com.ysiken.music.core.database.SongEntity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Eşitleme motorunun yerel veri kapısı.
 *
 * Neden dar bir arayüz? Motorun kuralları (iki yönlü birleştirme, indirmelere
 * dokunmama, hiçbir satırı silmeme) Room'dan bağımsız olarak unit test
 * edilebilsin diye. Üretim uygulaması [RoomSyncLocalStore]'tur.
 *
 * Sözleşme:
 *  - [ensureLiked]: satır yoksa EKLER; varsa liked/likedAt ve sync kaynağı
 *    işaretini günceller. downloaded/filePath/playCount gibi kullanıcı verileri
 *    ASLA değişmez.
 *  - [appendPlaylistSongs]: yalnız eksik şarkıları ekler, mevcut satırları
 *    EZMEZ; çalma listesinde zaten olan videoId'leri atlar.
 *  - Hiçbir metot silme yapmaz.
 */
interface SyncLocalStore {
    suspend fun likedSongsOnce(): List<SongEntity>

    suspend fun playlistsOnce(): List<PlaylistEntity>

    suspend fun followedArtistsOnce(): List<FollowedArtistEntity>

    /** Uzak beğeniyi ekler; sync kaynaklı beğeni otomatik indirme adayı değildir. */
    suspend fun ensureLiked(song: SongEntity)

    suspend fun followArtist(artistId: String, name: String, thumbnail: String?)

    suspend fun createPlaylist(name: String): Long

    /**
     * [songs] içinden yalnız yeni satırları ve eksik liste üyeliklerini ekler.
     * @return listeye gerçekten eklenen şarkı sayısı (özet için).
     */
    suspend fun appendPlaylistSongs(playlistId: Long, songs: List<SongEntity>): Int

    /** Yerel şarkı kaydını sorgular (çakışma ve beğeni durumu tespiti için). */
    suspend fun getSong(videoId: String): SongEntity?
}

@Singleton
class RoomSyncLocalStore @Inject constructor(
    private val libraryDao: LibraryDao,
    private val followedArtistDao: FollowedArtistDao,
) : SyncLocalStore {

    override suspend fun getSong(videoId: String): SongEntity? = libraryDao.songById(videoId)

    override suspend fun likedSongsOnce(): List<SongEntity> = libraryDao.likedSongsOnce()

    override suspend fun playlistsOnce(): List<PlaylistEntity> = libraryDao.playlistsOnce()

    override suspend fun followedArtistsOnce(): List<FollowedArtistEntity> =
        followedArtistDao.followedAllOnce()

    override suspend fun ensureLiked(song: SongEntity) {
        // Sync kaynaklı beğenileri otomatik indirme adaylarından ayır; diğer
        // yerel indirme/oynatma/geçmiş alanları aynen korunur.
        libraryDao.ensureAndSetSyncedLikedAtomic(song)
    }

    override suspend fun followArtist(artistId: String, name: String, thumbnail: String?) {
        if (artistId.isBlank()) return
        followedArtistDao.follow(
            FollowedArtistEntity(
                artistId = artistId,
                name = name,
                thumbnail = thumbnail,
                followedAt = System.currentTimeMillis(),
            ),
        )
    }

    override suspend fun createPlaylist(name: String): Long =
        libraryDao.insertPlaylist(
            PlaylistEntity(
                name = name,
                createdAt = System.currentTimeMillis(),
            ),
        )

    override suspend fun appendPlaylistSongs(playlistId: Long, songs: List<SongEntity>): Int {
        if (songs.isEmpty()) return 0
        val alreadyInPlaylist = libraryDao.playlistVideoIds(playlistId).toHashSet()
        val added = songs.count { it.videoId !in alreadyInPlaylist }
        libraryDao.appendSongsBatch(playlistId, songs)
        return added
    }
}

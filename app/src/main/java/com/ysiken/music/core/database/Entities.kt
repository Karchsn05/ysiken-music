package com.ysiken.music.core.database

import androidx.compose.runtime.Immutable
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Immutable
@Entity(
    tableName = "songs",
    indices = [
        Index(value = ["artist"]),
        Index(value = ["lastPlayedAt"]),
        Index(value = ["liked", "likedAt"]),
        Index(value = ["downloaded", "downloadedAt"]),
        Index(value = ["playCount"]),
        Index(value = ["artistBrowseId", "artist", "playCount"], name = "idx_songs_artist_browse_playcount"),
        Index(value = ["artist", "playCount"], orders = [Index.Order.ASC, Index.Order.DESC], name = "idx_songs_artist_playCount"),
        Index(value = ["lastPlayedAt"], orders = [Index.Order.DESC], name = "idx_songs_recent"),
        Index(value = ["hidden", "lastPlayedAt"], name = "index_songs_hidden_lastPlayed"),
        Index(value = ["hidden", "downloaded"], name = "index_songs_hidden_downloaded"),
    ],
)
data class SongEntity(
    @PrimaryKey val videoId: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val thumbnail: String,
    val thumbnailHigh: String? = null,
    val localThumbPath: String? = null,
    val localCoverPath: String? = null,
    val albumId: String? = null,
    val albumName: String? = null,
    val artistBrowseId: String? = null,
    val liked: Boolean = false,
    val likedAt: Long? = null,
    /** Synced likes stay out of the automatic download candidate query. */
    val autoDownloadEligible: Boolean = true,
    val downloaded: Boolean = false,
    val filePath: String? = null,
    val fileSizeBytes: Long = 0,
    val downloadedAt: Long? = null,
    val playCount: Long = 0,
    val lastPlayedAt: Long? = null,
    /** Son çalmanın kaynağı: "user" (manuel) | "radio" (otomatik) | null (bilinmiyor). */
    val playSource: String? = null,
    /** Hi-Fi dosyası pasif modda mı? true → kitaplık listelerinden gizlenir,
     *  dosya diskte kalır (Hi-Fi ekranındaki açma/kapama anahtarı).
     *  NOT: defaultValue tanımlanmaz; v8-v13 arası cihazlardaki SQLite şemasıyla
     *  (defaultValue = undefined) uyumu korur, Room migration doğrulaması patlamaz. */
    val hidden: Boolean = false,
    val likedStateChangedAt: Long = 0L,
    val syncPending: Boolean = false,
)

@Immutable
@Entity(
    tableName = "playlists",
    indices = [
        Index(value = ["createdAt"], orders = [Index.Order.DESC], name = "idx_playlists_createdAt"),
    ],
)
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
    /** Görev P — "Otomatik İndir" anahtarı (playlist 3-nokta menüsündeki switch):
     *  true → bu listeye SONRADAN eklenen şarkılar otomatik indirilir (switch ile
     *  açılabilir). REV9 K-1 (F-1a) KULLANICI KARARI: "Bir playlist varsayılan
     *  olarak oto indirme YAPMAYACAK" — Kotlin default false; MIGRATION_7_8 de
     *  mevcut satırların hepsini 0'a çeker. NOT: SQLite kolon default'u (eski
     *  MIGRATION_6_7 kurulumlarında DEFAULT 1) bilinçli olarak dokunulmamıştır —
     *  Room her INSERT'e açık değer yazar, kolon default'u devreye girmez.
     *  İçe aktarımda TÜM listeyi peşinen indirme davranışı YOKTUR — toplu
     *  indirme yalnız PlaylistDetail'deki İndir tuşuyla elle başlar. */
    val autoDownload: Boolean = false,
    /** FAZ 2 — playlist'e özel kapak: kullanıcının seçtiği görselin uygulama
     *  içine kopyalanmış dosya yolu. null → otomatik kapak (ilk şarkının
     *  kapağı). Dosya, playlist silinince LibraryRepositoryImpl tarafından
     *  temizlenir (MIGRATION_9_10 kolonu). */
    val customCoverPath: String? = null,
)

@Immutable
@Entity(
    tableName = "playlist_songs",
    primaryKeys = ["playlistId", "videoId"],
    indices = [
        Index(value = ["videoId"]),
        Index(value = ["videoId", "playlistId"], name = "idx_playlist_songs_video_playlist"),
        Index(value = ["playlistId", "position"], name = "idx_playlist_songs_playlist_position"),
    ],
)
data class PlaylistSongCrossRef(
    val playlistId: Long,
    val videoId: String,
    val position: Int,
)

@Entity(
    tableName = "search_history",
    indices = [
        Index(value = ["searchedAt"], orders = [Index.Order.DESC], name = "idx_search_history_searchedAt"),
    ],
)
data class SearchHistoryEntity(
    @PrimaryKey
    @ColumnInfo(collate = ColumnInfo.NOCASE)
    val query: String,
    val searchedAt: Long,
)

/**
 * "Sesle Bulunanlar" (Görev K): yüzen baloncuk/QS Tile ile Shazam protokolüyle
 * tanınan HER şarkı bu tabloya girer (dinleme geçmişi gibi kalıcı özel liste).
 *
 * - videoId: YTM video kimliği (baloncuk tanıma sonrası kendi Innertube
 *   aramamızla çözer). Çözülemezse "shazam:başlık|sanatçı" metin anahtarı
 *   taşır — kitaplık satırına dokunulduğunda yeniden çözülür.
 * - autoId: otomatik artan anahtar (aynı şarkı yeniden tanınırsa mevcut satır
 *   recognizedAt güncellenerek üstüne taşınır — satır tekilleşir).
 */
@Entity(
    tableName = "recognition_history",
    indices = [
        Index(value = ["videoId"], name = "idx_recognition_history_video_id"),
        Index(value = ["recognizedAt"], orders = [Index.Order.DESC], name = "idx_recognition_history_recognizedAt"),
    ],
)
data class RecognitionHistoryEntity(
    @PrimaryKey(autoGenerate = true) val autoId: Long = 0,
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnail: String? = null,
    val recognizedAt: Long,
)

/**
 * "Takip Edilenler" (Görev F): kullanıcının takip ettiği YTM sanatçılarının
 * KALICI listesi. Kitaplık 5. sistem satırından görüntülenir; Keşfet rafı
 * ("Takip Ettiklerin") bu tablodan beslenir.
 *
 * - artistId: YTM browse kimliği (sanatçı kanalı `UC…`; OptionsSheet/Browse
 *   akışlarındaki artistBrowseId ile aynı format).
 * - followedAt: takip zamanı — liste en yeni takip üstte olacak şekilde sıralanır.
 */
@Entity(
    tableName = "followed_artists",
    indices = [
        Index(value = ["followedAt"], orders = [Index.Order.DESC], name = "idx_followed_artists_followedAt"),
    ],
)
data class FollowedArtistEntity(
    @PrimaryKey val artistId: String,
    val name: String,
    val thumbnail: String? = null,
    val followedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "lyrics")
data class LyricsEntity(
    @PrimaryKey val videoId: String,
    val syncedLrc: String? = null,
    val plainLyrics: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Immutable
@Entity(
    tableName = "download_queue",
    indices = [
        Index(value = ["status", "createdAt"], orders = [Index.Order.ASC, Index.Order.ASC], name = "idx_download_queue_status_createdAt"),
    ],
)
data class DownloadQueueEntity(
    @PrimaryKey val videoId: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val thumbnail: String,
    val thumbnailHigh: String? = null,
    val albumName: String? = null,
    val artistBrowseId: String? = null,
    val status: String,
    val origin: String = "NETWORK",
    val retryCount: Int = 0,
    val lastError: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

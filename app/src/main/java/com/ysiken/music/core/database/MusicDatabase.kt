// FIX-4/3: lastPlayedAt indeksi, wal_autocheckpoint=1000 ve tek seferlik onOpen bakimi
package com.ysiken.music.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory

@Database(
    entities = [
        SongEntity::class,
        PlaylistEntity::class,
        PlaylistSongCrossRef::class,
        SearchHistoryEntity::class,
        RecognitionHistoryEntity::class,
        FollowedArtistEntity::class,
        LyricsEntity::class,
        DownloadQueueEntity::class,
    ],
    version = 16,
    exportSchema = true,
)
abstract class MusicDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
    abstract fun searchHistoryDao(): SearchHistoryDao
    abstract fun recognitionHistoryDao(): RecognitionHistoryDao
    abstract fun followedArtistDao(): FollowedArtistDao
    abstract fun lyricsDao(): LyricsDao
    abstract fun downloadQueueDao(): DownloadQueueDao

    companion object {
        const val DATABASE_NAME = "ysiken_music.db"

        // @Database(version = 16) ile birlikte artırılmalıdır; BackupRepository
        // içe aktarımda şema sürümü uyumunu bu sabitle doğrular.
        const val SCHEMA_VERSION = 16

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE songs ADD COLUMN thumbnailHigh TEXT")
                db.execSQL("ALTER TABLE songs ADD COLUMN localThumbPath TEXT")
                db.execSQL("ALTER TABLE songs ADD COLUMN localCoverPath TEXT")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Ana sayfa Ã¶neri tohumlarÄ± iÃ§in indeksler + Ã§alma kaynaÄŸÄ± kolonu.
                db.execSQL("ALTER TABLE songs ADD COLUMN playSource TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_songs_liked_likedAt ON songs (liked, likedAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_songs_downloaded_downloadedAt ON songs (downloaded, downloadedAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_songs_playCount ON songs (playCount)")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Hi-Fi dosyalarÄ± iÃ§in aktif/pasif anahtarÄ±: pasif dosyalar
                // kitaplÄ±k listelerinden gizlenir (dosya diskte kalÄ±r).
                db.execSQL("ALTER TABLE songs ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // GÃ¶rev K â€” "Sesle Bulunanlar": yÃ¼zen baloncuk/QS Tile ile
                // Shazam protokolÃ¼yle tanÄ±nan ÅŸarkÄ±larÄ±n kalÄ±cÄ± listesi.
                // Åema, RecognitionHistoryEntity'nin Room Ã¼retimiyle birebir aynÄ±dÄ±r
                // (autoId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL; thumbnail
                // nullable TEXT; videoId/title/artist NOT NULL; recognizedAt NOT NULL).
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `recognition_history` (" +
                        "`autoId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`videoId` TEXT NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`artist` TEXT NOT NULL, " +
                        "`thumbnail` TEXT, " +
                        "`recognizedAt` INTEGER NOT NULL)",
                )
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // GÃ¶rev F â€” "Takip Edilenler": sanatÃ§Ä± takibi kalÄ±cÄ± listesi.
                // Åema, FollowedArtistEntity'nin Room Ã¼retimiyle birebir aynÄ±dÄ±r
                // (artistId TEXT PRIMARY KEY NOT NULL; name NOT NULL; thumbnail
                // nullable TEXT; followedAt NOT NULL â€” default deÄŸer migration
                // SQL'ine YAZILMAZ, Room ÅŸemasÄ±yla eÅŸleÅŸmesi iÃ§in sade kolon).
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `followed_artists` (" +
                        "`artistId` TEXT NOT NULL, " +
                        "`name` TEXT NOT NULL, " +
                        "`thumbnail` TEXT, " +
                        "`followedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`artistId`))",
                )
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // GÃ¶rev P â€” playlist "Otomatik Ä°ndir" anahtarÄ±. DEFAULT 1: mevcut
                // satÄ±rlar oto-indirmeye devam eder (davranÄ±ÅŸ deÄŸiÅŸmez; switch ile
                // kapatÄ±labilir). [NOT: bu default REV9 K-1 (MIGRATION_7_8) ile
                // tersine Ã§evrildi â€” aÅŸaÄŸÄ±daki veri dÃ¼zeltmesine bakÄ±n.]
                db.execSQL("ALTER TABLE playlists ADD COLUMN autoDownload INTEGER NOT NULL DEFAULT 1")
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // GÃ¶rev K-1 (REV9 F-1a) â€” KULLANICI KARARI: "Bir playlist
                // varsayÄ±lan olarak oto indirme YAPMAYACAK." MIGRATION_6_7'nin
                // DEFAULT 1'i mevcut satÄ±rlarÄ± aÃ§Ä±kmÄ±ÅŸ gibi yazmÄ±ÅŸtÄ±; TÃœM
                // playlistler veri dÃ¼zeltmesiyle KAPALIYA Ã§ekilir (0).
                // Åema DEÄÄ°ÅMEZ: SQLite kolon default'u dokunulmaz Ã§Ã¼nkÃ¼ Room
                // her INSERT'e aÃ§Ä±k deÄŸer yazar (kolon default'u devreye
                // girmez) â€” tablo-recreate gerekmez. Entity'deki Kotlin
                // default'u da false yapÄ±ldÄ± (ikisi artÄ±k uyumlu).
                db.execSQL("UPDATE playlists SET autoDownload = 0")
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Faz 9 â€” PlaylistSongCrossRef ters indeksleme (full table scan Ã¶nleme)
                db.execSQL("CREATE INDEX IF NOT EXISTS index_playlist_songs_videoId ON playlist_songs (videoId)")
                // Eski/artÄ±k indekslerin temizlenmesi (Room validation eÅŸleÅŸmesi)
                db.execSQL("DROP INDEX IF EXISTS idx_songs_artist_browse_playcount")
                db.execSQL("DROP INDEX IF EXISTS idx_songs_downloaded_addedAt")
                db.execSQL("DROP INDEX IF EXISTS idx_songs_liked_likedAt")
                db.execSQL("DROP INDEX IF EXISTS idx_playlist_songs_video_playlist")
                db.execSQL("DROP INDEX IF EXISTS idx_recognition_history_video_id")
            }
        }

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // FAZ 2 â€” playlist'e Ã¶zel kapak yolu (PlaylistEntity.customCoverPath).
                // Nullable: mevcut satÄ±rlarda NULL â†’ otomatik kapak davranÄ±ÅŸÄ± korunur.
                db.execSQL("ALTER TABLE playlists ADD COLUMN customCoverPath TEXT DEFAULT NULL")
                // KRÄ°TÄ°K (Room validation): `onOpen` callback'i performans (covering)
                // indekslerini HER aÃ§Ä±lÄ±ÅŸta yeniden kurar; bu indeksler Room'un
                // entity ÅŸemasÄ±nda YOKTUR. Bir sonraki migration'Ä±n validation'Ä±
                // patlamasÄ±n diye MIGRATION_8_9'daki temizlik deseni burada da
                // uygulanÄ±r (validation'dan Ã¶nce dÃ¼ÅŸÃ¼rÃ¼lÃ¼r; onOpen tekrar kurar).
                db.execSQL("DROP INDEX IF EXISTS idx_songs_artist_browse_playcount")
                db.execSQL("DROP INDEX IF EXISTS idx_songs_downloaded_addedAt")
                db.execSQL("DROP INDEX IF EXISTS idx_songs_liked_likedAt")
                db.execSQL("DROP INDEX IF EXISTS idx_playlist_songs_video_playlist")
                db.execSQL("DROP INDEX IF EXISTS idx_recognition_history_video_id")
            }
        }

        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `lyrics` (" +
                        "`videoId` TEXT NOT NULL, " +
                        "`syncedLrc` TEXT, " +
                        "`plainLyrics` TEXT, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`videoId`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `download_queue` (" +
                        "`videoId` TEXT NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`artist` TEXT NOT NULL, " +
                        "`durationSec` INTEGER NOT NULL, " +
                        "`thumbnail` TEXT NOT NULL, " +
                        "`thumbnailHigh` TEXT, " +
                        "`albumName` TEXT, " +
                        "`artistBrowseId` TEXT, " +
                        "`status` TEXT NOT NULL, " +
                        "`origin` TEXT NOT NULL, " +
                        "`retryCount` INTEGER NOT NULL, " +
                        "`lastError` TEXT, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`videoId`))",
                )
                db.execSQL("DROP INDEX IF EXISTS idx_songs_artist_browse_playcount")
                db.execSQL("DROP INDEX IF EXISTS idx_songs_downloaded_addedAt")
                db.execSQL("DROP INDEX IF EXISTS idx_songs_liked_likedAt")
                db.execSQL("DROP INDEX IF EXISTS idx_playlist_songs_video_playlist")
                db.execSQL("DROP INDEX IF EXISTS idx_recognition_history_video_id")
                createRoomManagedIndexes(db)
            }
        }

        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Older installs created this as a partial index outside Room's
                // schema model. Replace it with the declared, validated index.
                db.execSQL("DROP INDEX IF EXISTS idx_songs_recent")
                createRoomManagedIndexes(db)
            }
        }

        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Eski kullanÄ±cÄ± beÄŸenileri otomatik indirme tercihini korur.
                // YalnÄ±z eÅŸitlemeden gelen beÄŸeniler bu iÅŸareti kapatÄ±r.
                db.execSQL(
                    "ALTER TABLE songs ADD COLUMN autoDownloadEligible INTEGER NOT NULL DEFAULT 1",
                )
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE songs ADD COLUMN likedStateChangedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE songs ADD COLUMN syncPending INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE songs SET likedStateChangedAt = COALESCE(likedAt, 0)")
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // v14 -> v15: Şema mutabakatı (hidden kolonu defaultValue hizalaması)
            }
        }

        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_songs_hidden_lastPlayed ON songs(hidden, lastPlayedAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_songs_hidden_downloaded ON songs(hidden, downloaded)")
            }
        }

        private fun createRoomManagedIndexes(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE INDEX IF NOT EXISTS index_playlist_songs_videoId ON playlist_songs (videoId)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_playlist_songs_video_playlist ON playlist_songs (videoId, playlistId)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_playlist_songs_playlist_position ON playlist_songs (playlistId, position)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_songs_artist_browse_playcount ON songs (artistBrowseId, artist, playCount)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_recognition_history_video_id ON recognition_history (videoId)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_download_queue_status_createdAt ON download_queue (status ASC, createdAt ASC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_search_history_searchedAt ON search_history (searchedAt DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_followed_artists_followedAt ON followed_artists (followedAt DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_recognition_history_recognizedAt ON recognition_history (recognizedAt DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_playlists_createdAt ON playlists (createdAt DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_songs_artist_playCount ON songs (artist ASC, playCount DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_songs_recent ON songs (lastPlayedAt DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_songs_hidden_lastPlayed ON songs(hidden, lastPlayedAt)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_songs_hidden_downloaded ON songs(hidden, downloaded)")
        }

        fun build(context: Context): MusicDatabase =
            Room.databaseBuilder(context, MusicDatabase::class.java, DATABASE_NAME)
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .openHelperFactory { configuration ->
                    val wrappedCallback = object : SupportSQLiteOpenHelper.Callback(configuration.callback.version) {
                        override fun onConfigure(db: SupportSQLiteDatabase) {
                            configuration.callback.onConfigure(db)
                            // ADIM 5: BaÄŸlantÄ± baÅŸÄ±na SQLite PRAGMA enjeksiyonu (her connection pool kanalÄ± iÃ§in)
                            // WP-09 (sınıf 2): foreign_keys sessizce yutulmaz — kapalıyken
                            // bütünlük sessizce bozulur; hata loglanıp DB açılışı durdurulur.
                            // Performans PRAGMA'ları aşağıda loglanarak yutulmaya devam eder.
                            try {
                                db.execSQL("PRAGMA foreign_keys = ON;")
                            } catch (t: Throwable) {
                                android.util.Log.e("MusicDatabase", "PRAGMA foreign_keys etkinleştirilemedi", t)
                                throw t
                            }
                            runCatching { db.execSQL("PRAGMA synchronous = NORMAL;") }
                                .onFailure { android.util.Log.w("MusicDatabase", "PRAGMA synchronous ayarlanamadı", it) }
                            runCatching { db.execSQL("PRAGMA temp_store = MEMORY;") }
                                .onFailure { android.util.Log.w("MusicDatabase", "PRAGMA temp_store ayarlanamadı", it) }
                            runCatching { db.execSQL("PRAGMA cache_size = -8000;") }
                                .onFailure { android.util.Log.w("MusicDatabase", "PRAGMA cache_size ayarlanamadı", it) }
                            runCatching { db.query("PRAGMA wal_autocheckpoint = 1000").close() } // FIX-4/3: 200->1000 (~4 MB, IO spike azaltma)
                                .onFailure { android.util.Log.w("MusicDatabase", "PRAGMA wal_autocheckpoint ayarlanamadı", it) }
                        }

                        override fun onCreate(db: SupportSQLiteDatabase) {
                            configuration.callback.onCreate(db)
                        }

                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                            configuration.callback.onUpgrade(db, oldVersion, newVersion)
                        }

                        override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                            configuration.callback.onDowngrade(db, oldVersion, newVersion)
                        }

                        override fun onOpen(db: SupportSQLiteDatabase) {
                            try {
                                configuration.callback.onOpen(db)
                            } catch (e: IllegalStateException) {
                                val msg = e.message.orEmpty()
                                if (msg.contains("Room cannot verify the data integrity")) {
                                    android.util.Log.e(
                                        "MusicDatabase",
                                        "Room data integrity check failed: stored identity hash does not match the expected schema hash. " +
                                            "The database file is corrupt or was tampered with; refusing to overwrite the stored hash. $msg",
                                        e,
                                    )
                                    throw DatabaseIntegrityException(msg, e)
                                }
                                throw e
                            }
                        }

                        override fun onCorruption(db: SupportSQLiteDatabase) {
                            configuration.callback.onCorruption(db)
                        }
                    }
                    val config = SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                        .name(configuration.name)
                        .callback(wrappedCallback)
                        .noBackupDirectory(configuration.useNoBackupDirectory)
                        .allowDataLossOnRecovery(configuration.allowDataLossOnRecovery)
                        .build()
                    FrameworkSQLiteOpenHelperFactory().create(config)
                }
                .fallbackToDestructiveMigrationOnDowngrade()
                .addMigrations(
                    MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6,
                    MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11,
                    MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16,
                )
                .addCallback(object : RoomDatabase.Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        super.onOpen(db)
                        db.beginTransaction()
                        var maintenanceCompleted = false
                        val prefs = context.getSharedPreferences("db_maintenance", android.content.Context.MODE_PRIVATE)
                        try {
                            if (prefs.getInt("maintained_version", 0) < 12) {
                                db.execSQL(
                                    """
                                    DELETE FROM playlist_songs
                                    WHERE playlistId NOT IN (SELECT id FROM playlists)
                                       OR videoId NOT IN (SELECT videoId FROM songs)
                                    """.trimIndent(),
                                )
                                db.execSQL("DROP INDEX IF EXISTS idx_download_queue_videoId")
                                db.execSQL("DROP INDEX IF EXISTS idx_songs_downloaded_addedAt")
                                db.execSQL("DROP INDEX IF EXISTS idx_songs_liked_likedAt")
                                createRoomManagedIndexes(db)
                                maintenanceCompleted = true
                            }

                            db.execSQL(
                                """
                                CREATE TRIGGER IF NOT EXISTS trg_cascade_delete_song
                                AFTER DELETE ON songs
                                BEGIN
                                    DELETE FROM playlist_songs WHERE videoId = OLD.videoId;
                                END
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                CREATE TRIGGER IF NOT EXISTS trg_cascade_delete_playlist
                                AFTER DELETE ON playlists
                                BEGIN
                                    DELETE FROM playlist_songs WHERE playlistId = OLD.id;
                                END
                                """.trimIndent(),
                            )
                            db.setTransactionSuccessful()
                        } finally {
                            db.endTransaction()
                        }
                        if (maintenanceCompleted) {
                            prefs.edit().putInt("maintained_version", 12).apply()
                        }
                    }
                })
                // Destructive fallback YOK: migration eksikse uygulama Ã§Ã¶kmesi,
                // sessiz veri kaybÄ±ndan iyidir. Yeni sÃ¼rÃ¼m = yeni migration.
                .build()
    }
}

/**
 * Room şema kimlik hash'i uyuşmazlığında fırlatılır: kayıtlı hash sessizce
 * üzerine yazılmaz; bütünlük hatası açık teşhisle yukarı taşınır.
 */
class DatabaseIntegrityException(message: String, cause: Throwable) : IllegalStateException(message, cause)

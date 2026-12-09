package com.ysiken.music.core.database

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import com.ysiken.music.testutil.ProjectPaths
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import java.io.File
import java.nio.file.Files

/**
 * Gerçek SQLite üzerinde 8 -> 16 migration zinciri (Robolectric, gerçek dosya DB).
 *
 * Kurulum: `app/schemas/.../8.json` içindeki her entity için `createSql` ve
 * `indices[].createSql` (`${TABLE_NAME}` yer tutucusu gerçek tablo adıyla
 * değiştirilerek) ham `SQLiteDatabase` ile sırayla çalıştırılır;
 * `PRAGMA user_version = 8` yazılır ve `room_master_table`'a 8.json'daki
 * `identityHash` eklenir. Ardından yalnızca 8.json'da mevcut tablolara
 * (kolonları 8.json'dan doğrulanmış) temsili veri girilir.
 *
 * Açılış — görünürlük kararı: `MIGRATION_8_9`..`MIGRATION_12_13` companion'da
 * `private` olduğu ve üretim görünürlüğü bu birimde değiştirilemeyeceği için
 * reflection KULLANILMAZ. Pozitif zincir, migration'ların tamamını (ve onOpen
 * maintenance'ını) zaten kaydeden üretim factory'si `MusicDatabase.build()`
 * ile açılır; zincir `openHelper.writableDatabase` erişimiyle tetiklenir.
 * `build()` dosya adı olarak `MusicDatabase.DATABASE_NAME` sabitini kullandığı
 * için kurulum da aynı ada yapılır; izolasyon dosya adından değil, her testte
 * taze geçici dizinden + silme/temizlik deseninden gelir
 * ([MusicDatabaseIntegrityTest] ile aynı IsolatedContext deseni).
 *
 * Negatif test: 15 -> 16 bacağı izole edilir. Önce gerçek zincir `build()` ile
 * 16'ya kadar koşulur (ön koşul pinlenir), sonra DB damgası
 * (`user_version` + `room_master_table.identity_hash`) 15.json değerine
 * çekilip yalnızca public `MIGRATION_13_14` / `MIGRATION_14_15` kayıtlı,
 * `MIGRATION_15_16`'sız özel builder ile açılmaya çalışılır. Room'un eksik
 * migration davranışı yalnızca başlangıç sürümüne bakarak tetiklendiği için
 * private migration'lara reflection'sız erişim gerekmez; üretim kodu da
 * değiştirilmez. Zincir gerçekte bozuksa bu test gerçek SQLite hatasıyla
 * kırmızıya döner — düzeltme bu birimin kapsamı dışındadır, hata raporlanır.
 *
 * Kapsam notu: 1-7 ve 9-12 şema artefaktları repoda bulunmadığından tam
 * v1 -> v16 zinciri ÖLÇÜLEMEZ; ölçülen gerçek zincir 8 -> 16'dır.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationChain8To16Test {
    private lateinit var tempDir: File
    private lateinit var context: Context

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("migration-chain-8-16").toFile()
        context = IsolatedContext(RuntimeEnvironment.getApplication(), tempDir)
        context.getSharedPreferences("db_maintenance", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private class IsolatedContext(base: Context, private val dbDir: File) : ContextWrapper(base) {
        override fun getDatabasePath(name: String): File = File(dbDir, name)
        override fun getNoBackupFilesDir(): File = File(dbDir, "no_backup").apply { mkdirs() }
    }

    private val dbFile: File get() = File(tempDir, MusicDatabase.DATABASE_NAME)

    // ——— Şema artefaktları ————————————————————————————————————————————————

    private fun schemaDatabase(version: Int): JSONObject {
        val file = ProjectPaths.appFile(
            "schemas/com.ysiken.music.core.database.MusicDatabase/$version.json",
        )
        assertTrue("şema artefaktı bulunamadı: ${file.absolutePath}", file.isFile)
        return JSONObject(file.readText()).getJSONObject("database")
    }

    private fun identityHash(version: Int): String =
        schemaDatabase(version).getString("identityHash")

    // ——— v8 kurulumu (ham SQLite) —————————————————————————————————————————

    private fun deleteDbFiles() {
        listOf(
            MusicDatabase.DATABASE_NAME,
            "${MusicDatabase.DATABASE_NAME}-wal",
            "${MusicDatabase.DATABASE_NAME}-shm",
            "${MusicDatabase.DATABASE_NAME}-journal",
        ).forEach { name -> File(tempDir, name).delete() }
    }

    /**
     * 8.json'daki tüm tablo/indeks `createSql` ifadelerini sırayla çalıştırır,
     * `user_version = 8` ve 8.json `identityHash`'li `room_master_table`
     * yazar, yalnızca 8.json'da mevcut tablolara temsili veri ekler.
     * Kolon listeleri 8.json `fields` tanımlarından doğrulanmıştır:
     * songs (NOT NULL kolonların tamamı açıkça verilir), playlists,
     * playlist_songs, search_history, recognition_history, followed_artists.
     */
    private fun createV8Database() {
        deleteDbFiles()
        val database = schemaDatabase(8)
        val identityHash8 = database.getString("identityHash")
        val entities = database.getJSONArray("entities")
        dbFile.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { raw ->
            raw.execSQL("PRAGMA foreign_keys = OFF")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val tableName = entity.getString("tableName")
                raw.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", tableName))
                val indices = entity.optJSONArray("indices") ?: JSONArray()
                for (j in 0 until indices.length()) {
                    val index = indices.getJSONObject(j)
                    raw.execSQL(index.getString("createSql").replace("\${TABLE_NAME}", tableName))
                }
            }
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
            )
            raw.execSQL(
                "INSERT INTO room_master_table (id, identity_hash) VALUES (?, ?)",
                arrayOf<Any>(42, identityHash8),
            )
            // İndirilmiş + beğenilmiş şarkı (likedAt dolu: MIGRATION_13_14 backfill kaynağı).
            raw.execSQL(
                "INSERT INTO songs (videoId, title, artist, durationSec, thumbnail, " +
                    "thumbnailHigh, localThumbPath, localCoverPath, albumId, albumName, " +
                    "artistBrowseId, liked, likedAt, downloaded, filePath, fileSizeBytes, " +
                    "downloadedAt, playCount, lastPlayedAt, playSource, hidden) VALUES " +
                    "('vid-chain-1', 'Chain Song', 'Chain Artist', 200, 'thumb1', NULL, NULL, " +
                    "NULL, NULL, NULL, NULL, 1, 12345, 1, '/data/chain.mp3', 4096, 1111, 7, " +
                    "9999, NULL, 0)",
            )
            // İkinci şarkı: likedAt NULL (backfill COALESCE dalı), indirilmemiş.
            raw.execSQL(
                "INSERT INTO songs (videoId, title, artist, durationSec, thumbnail, " +
                    "thumbnailHigh, localThumbPath, localCoverPath, albumId, albumName, " +
                    "artistBrowseId, liked, likedAt, downloaded, filePath, fileSizeBytes, " +
                    "downloadedAt, playCount, lastPlayedAt, playSource, hidden) VALUES " +
                    "('vid-chain-2', 'Second Song', 'Second Artist', 180, 'thumb2', NULL, NULL, " +
                    "NULL, NULL, NULL, NULL, 0, NULL, 0, NULL, 0, NULL, 0, NULL, NULL, 0)",
            )
            raw.execSQL(
                "INSERT INTO playlists (id, name, createdAt, autoDownload) " +
                    "VALUES (1, 'Chain Playlist', 555, 1)",
            )
            raw.execSQL(
                "INSERT INTO playlist_songs (playlistId, videoId, position) " +
                    "VALUES (1, 'vid-chain-1', 0)",
            )
            raw.execSQL(
                "INSERT INTO search_history (query, searchedAt) VALUES ('chain query', 777)",
            )
            raw.execSQL(
                "INSERT INTO recognition_history (videoId, title, artist, thumbnail, recognizedAt) " +
                    "VALUES ('vid-chain-1', 'Chain Song', 'Chain Artist', 'thumb1', 888)",
            )
            raw.execSQL(
                "INSERT INTO followed_artists (artistId, name, thumbnail, followedAt) " +
                    "VALUES ('artist-1', 'Chain Artist', NULL, 999)",
            )
            raw.execSQL("PRAGMA user_version = 8")
        }
    }

    // ——— Sorgu yardımcıları ————————————————————————————————————————————————

    private fun queryLong(db: SupportSQLiteDatabase, sql: String): Long =
        db.query(sql).use { cursor ->
            assertTrue("sorgu satır döndürmedi: $sql", cursor.moveToFirst())
            cursor.getLong(0)
        }

    private fun queryString(db: SupportSQLiteDatabase, sql: String): String? =
        db.query(sql).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    private fun rawUserVersion(): Int =
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            raw.rawQuery("PRAGMA user_version", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else -1
            }
        }

    private fun rawFirstString(sql: String): String? =
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            raw.rawQuery(sql, null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }

    // ——— Pozitif zincir: 8 -> 16 ——————————————————————————————————————————

    @Test
    fun `v8den v16ya gercek zincir acilisi istisnasizdir ve veriyi korur`() {
        createV8Database()

        val db = MusicDatabase.build(context)
        try {
            // Zinciri tetikle: 8 -> 9 -> ... -> 16 (üretim build() yapılandırması).
            val supportDb = db.openHelper.writableDatabase

            assertEquals(16L, queryLong(supportDb, "PRAGMA user_version"))

            // Şarkı verisi korundu; 12_13 ve 13_14 kolonları + backfill doğrulama.
            supportDb.query(
                "SELECT title, artist, downloaded, likedAt, likedStateChangedAt, " +
                    "autoDownloadEligible, syncPending, hidden " +
                    "FROM songs WHERE videoId = 'vid-chain-1'",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Chain Song", cursor.getString(0))
                assertEquals("Chain Artist", cursor.getString(1))
                assertEquals(1L, cursor.getLong(2))
                assertEquals(12345L, cursor.getLong(3))
                // MIGRATION_13_14: likedStateChangedAt = COALESCE(likedAt, 0)
                assertEquals(12345L, cursor.getLong(4))
                // MIGRATION_12_13: autoDownloadEligible DEFAULT 1
                assertEquals(1L, cursor.getLong(5))
                assertEquals(0L, cursor.getLong(6))
                assertEquals(0L, cursor.getLong(7))
            }
            // likedAt NULL satırda backfill 0'a çekmeli (COALESCE dalı).
            assertEquals(
                0L,
                queryLong(supportDb, "SELECT likedStateChangedAt FROM songs WHERE videoId = 'vid-chain-2'"),
            )

            // Playlist: MIGRATION_9_10 customCoverPath nullable kolonu NULL.
            supportDb.query("SELECT name, customCoverPath FROM playlists WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Chain Playlist", cursor.getString(0))
                assertTrue("customCoverPath NULL beklenir", cursor.isNull(1))
            }
            // Geçerli playlist_songs bağı onOpen yetim temizliğinden sağ çıkmalı.
            assertEquals(1L, queryLong(supportDb, "SELECT COUNT(*) FROM playlist_songs"))
            assertEquals(
                "chain query",
                queryString(supportDb, "SELECT query FROM search_history WHERE query = 'chain query'"),
            )
            assertEquals(1L, queryLong(supportDb, "SELECT COUNT(*) FROM followed_artists"))
            assertEquals(1L, queryLong(supportDb, "SELECT COUNT(*) FROM recognition_history"))

            assertEquals("ok", queryString(supportDb, "PRAGMA integrity_check"))
            assertEquals(
                identityHash(16),
                queryString(supportDb, "SELECT identity_hash FROM room_master_table WHERE id = 42"),
            )

            // MIGRATION_10_11 tabloları + onOpen maintenance trigger/indeksleri.
            val objectNames = mutableListOf<String>()
            supportDb.query(
                "SELECT name FROM sqlite_master WHERE type IN ('table', 'trigger', 'index')",
            ).use { cursor ->
                while (cursor.moveToNext()) objectNames += cursor.getString(0)
            }
            listOf(
                "lyrics",
                "download_queue",
                "trg_cascade_delete_song",
                "trg_cascade_delete_playlist",
                "idx_songs_recent",
                "index_songs_hidden_lastPlayed",
                "index_songs_hidden_downloaded",
                "idx_download_queue_status_createdAt",
            ).forEach { expected ->
                assertTrue("$expected bulunmalı: $objectNames", expected in objectNames)
            }

            // onOpen maintenance çalıştıysa maintained_version = 12 yazılmış olmalı.
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(
                12,
                context.getSharedPreferences("db_maintenance", Context.MODE_PRIVATE)
                    .getInt("maintained_version", 0),
            )
        } finally {
            db.close()
        }
    }

    // ——— Negatif zincir: MIGRATION_15_16 eksik —————————————————————————————

    @Test
    fun `MIGRATION_15_16 yoksa acilis IllegalStateException ile reddedilir ve veri bozulmaz`() {
        createV8Database()

        // Ön koşul: gerçek üretim zinciri DB'yi 16'ya taşır.
        val opened = MusicDatabase.build(context)
        try {
            opened.openHelper.writableDatabase
        } finally {
            opened.close()
        }
        assertEquals("ön koşul: zincir sonrası user_version 16 olmalı", 16, rawUserVersion())

        // 15 -> 16 bacağını izole et: damga 15'e çekilir (user_version + hash).
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            raw.execSQL(
                "UPDATE room_master_table SET identity_hash = '${identityHash(15)}' WHERE id = 42",
            )
            raw.execSQL("PRAGMA user_version = 15")
            runCatching {
                raw.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
                    cursor.moveToFirst()
                }
            }
        }

        // MIGRATION_15_16 bilinçli olarak kayıtlı değil; destructive fallback de yok.
        val db = Room.databaseBuilder(context, MusicDatabase::class.java, MusicDatabase.DATABASE_NAME)
            .addMigrations(MusicDatabase.MIGRATION_13_14, MusicDatabase.MIGRATION_14_15)
            .allowMainThreadQueries()
            .build()
        try {
            db.openHelper.writableDatabase
            fail("MIGRATION_15_16 olmadan açılış IllegalStateException atmalıydı")
        } catch (e: IllegalStateException) {
            val message = e.message.orEmpty()
            assertTrue(
                "beklenen eksik-migration mesajı gelmedi: $message",
                message.contains("15 to 16") || message.contains("Migration didn't properly handle"),
            )
        } finally {
            runCatching { db.close() }
        }

        // DB çökmedi / destructive yolla ezilmedi: damga ve veri ham SQLite ile okunabilir.
        assertEquals(15, rawUserVersion())
        assertEquals(identityHash(15), rawFirstString("SELECT identity_hash FROM room_master_table WHERE id = 42"))
        assertEquals("Chain Song", rawFirstString("SELECT title FROM songs WHERE videoId = 'vid-chain-1'"))
        assertEquals("ok", rawFirstString("PRAGMA integrity_check"))
    }
}

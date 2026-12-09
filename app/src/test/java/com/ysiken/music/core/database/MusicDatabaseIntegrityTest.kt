package com.ysiken.music.core.database

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.nio.file.Files

/**
 * D1 kontratı: geçerli v16 veritabanı açılır (tetik/indeksler + doğru hash);
 * hash'i `deadbeef` yapılmış veritabanı açılışta reddedilir ve kayıtlı hash
 * üzerine YAZILMAZ (self-heal yok). İkinci açılış idempotenttir.
 */
@RunWith(RobolectricTestRunner::class)
class MusicDatabaseIntegrityTest {
    private lateinit var tempDir: File
    private lateinit var context: Context

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("musicdb-integrity").toFile()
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

    private val dbFile: File get() = File(tempDir, "ysiken_music.db")

    private fun openAndForceInit(): MusicDatabase {
        val db = MusicDatabase.build(context)
        db.openHelper.writableDatabase
        return db
    }

    private fun queryNames(db: MusicDatabase, sql: String): List<String> {
        val names = mutableListOf<String>()
        db.openHelper.writableDatabase.query(sql).use { cursor ->
            while (cursor.moveToNext()) names += cursor.getString(0)
        }
        return names
    }

    private fun storedHashRaw(): String? {
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            raw.rawQuery("SELECT identity_hash FROM room_master_table WHERE id = 42", null).use { cursor ->
                return if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }
    }

    private fun tamperHash(hash: String) {
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            raw.execSQL("UPDATE room_master_table SET identity_hash = '$hash' WHERE id = 42")
        }
    }

    @Test
    fun `valid v16 database opens with triggers indexes and correct hash`() {
        val db = openAndForceInit()
        try {
            val objects = queryNames(
                db,
                "SELECT name FROM sqlite_master WHERE type IN ('trigger', 'index')",
            )
            assertTrue("trg_cascade_delete_song kurulmalı: $objects", "trg_cascade_delete_song" in objects)
            assertTrue("trg_cascade_delete_playlist kurulmalı: $objects", "trg_cascade_delete_playlist" in objects)
            assertTrue("idx_songs_recent kurulmalı: $objects", "idx_songs_recent" in objects)
            assertEquals(EXPECTED_HASH, storedHashRaw())
        } finally {
            db.close()
        }
    }

    @Test
    fun `tampered hash rejects open and is not overwritten`() {
        openAndForceInit().close()
        assertEquals(EXPECTED_HASH, storedHashRaw())

        tamperHash("deadbeef")
        assertEquals("deadbeef", storedHashRaw())

        // Birinci bozuk açılış: IllegalStateException olmalı.
        val db2 = MusicDatabase.build(context)
        try {
            db2.openHelper.writableDatabase
            fail("Bozuk hash ile açılış IllegalStateException atmalıydı")
        } catch (e: IllegalStateException) {
            assertTrue(
                "DatabaseIntegrityException beklenir, gelen: ${e.javaClass.name}",
                e is DatabaseIntegrityException,
            )
        } finally {
            runCatching { db2.close() }
        }
        // Hash üzerine YAZILMAMIŞ olmalı (self-heal yok).
        assertEquals("deadbeef", storedHashRaw())

        // İkinci bozuk açılış da aynı şekilde reddedilmeli (idempotent hata).
        val db3 = MusicDatabase.build(context)
        try {
            db3.openHelper.writableDatabase
            fail("Bozuk hash ile ikinci açılış da IllegalStateException atmalıydı")
        } catch (_: IllegalStateException) {
            // beklenen
        } finally {
            runCatching { db3.close() }
        }
        assertEquals("deadbeef", storedHashRaw())
    }

    @Test
    fun `second valid opening is idempotent`() {
        openAndForceInit().close()

        val db = openAndForceInit()
        try {
            val triggers = queryNames(db, "SELECT name FROM sqlite_master WHERE type = 'trigger'")
            assertEquals(
                setOf("trg_cascade_delete_song", "trg_cascade_delete_playlist"),
                triggers.toSet(),
            )
            assertEquals(EXPECTED_HASH, storedHashRaw())
        } finally {
            db.close()
        }
    }

    @Test
    fun `source contains no self heal`() {
        val source = findSourceFile().readText()
        assertTrue(source.contains("class DatabaseIntegrityException"))
        assertTrue(!source.contains("Self-healing"))
        assertTrue(!source.contains("INSERT OR REPLACE INTO room_master_table"))
    }

    private fun findSourceFile(): File {
        val relative = "com/ysiken/music/core/database/MusicDatabase.kt"
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidates = listOf(
                File(dir, "src/main/java/$relative"),
                File(dir, "app/src/main/java/$relative"),
            )
            candidates.firstOrNull { it.isFile }?.let { return it }
            dir = dir.parentFile
        }
        throw AssertionError("MusicDatabase.kt kaynak dosyası bulunamadı")
    }

    private companion object {
        // app/schemas/com.ysiken.music.core.database.MusicDatabase/16.json identityHash
        const val EXPECTED_HASH = "b6c92c9f6396600eb55f673b976fac9b"
    }
}

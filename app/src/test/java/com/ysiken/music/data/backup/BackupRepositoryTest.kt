package com.ysiken.music.data.backup

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.ysiken.music.core.database.MusicDatabase
import com.ysiken.music.core.database.SongEntity
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * [BackupRepository] kontratı (Robolectric, dosya-tabanlı Room DB):
 * (a) export ZIP + meta + tutarlı [BackupInfo], (b) geçerli içe aktarım ve
 * `requiresRestart`, (c) bozuk ZIP / eksik girdi reddi ve canlı DB'nin
 * bozulmaması, (d) `integrity_check` reddi, (e) şema sürümü uyumsuzluğu reddi
 * ve dosyaya yazılmaması, (f) boyut/girdi sayısı sınırları.
 *
 * Boyut testleri üretim sınırını (512 MiB) kopyalamak yerine ikinci kurucuyla
 * küçük sınırlar kullanır; üretim sabitleri ayrıca doğrulanır.
 */
@RunWith(RobolectricTestRunner::class)
class BackupRepositoryTest {

    private lateinit var tempDir: File
    private lateinit var context: Context
    private lateinit var db: MusicDatabase
    private lateinit var repository: BackupRepository

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("backup-repository-test").toFile()
        context = IsolatedContext(RuntimeEnvironment.getApplication(), tempDir)
        context.getSharedPreferences("db_maintenance", Context.MODE_PRIVATE).edit().clear().commit()
        db = MusicDatabase.build(context)
        repository = BackupRepository(context, db)
        // DB dosyasını oluştur ki yedek akışları gerçek dosyayla çalışsın.
        db.openHelper.writableDatabase
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
        tempDir.deleteRecursively()
    }

    /** DB dosyalarını Robolectric uygulama dizini yerine temp dizine yönlendirir. */
    private class IsolatedContext(base: Context, private val dbDir: File) : ContextWrapper(base) {
        override fun getDatabasePath(name: String): File = File(dbDir, name)
        override fun getNoBackupFilesDir(): File = File(dbDir, "no_backup").apply { mkdirs() }
    }

    private val dbFile: File get() = File(tempDir, MusicDatabase.DATABASE_NAME)

    // (a) Export: dosya var, ZIP iki girdi, meta doğru, BackupInfo tutarlı.
    @Test
    fun export_writesZipWithDbAndMeta_andConsistentBackupInfo() = runBlocking {
        seedSong("v1", "Exported Song")

        val outFile = File(tempDir, "exported_backup.zip")
        val before = System.currentTimeMillis()
        val result = repository.exportDatabase(Uri.fromFile(outFile))
        val after = System.currentTimeMillis()

        assertTrue("export başarısız: $result", result.isSuccess)
        val info = result.getOrThrow()
        assertEquals("exported_backup.zip", info.fileName)
        assertTrue("createdAtMs aralık dışı: ${info.createdAtMs} ($before..$after)", info.createdAtMs in before..after)
        assertEquals(16, info.schemaVersion)
        assertEquals(MusicDatabase.SCHEMA_VERSION, info.schemaVersion)
        assertTrue(outFile.isFile)
        assertEquals(outFile.length(), info.sizeBytes)

        val entries = readZipEntries(outFile)
        assertEquals(setOf(BackupRepository.ENTRY_DB, BackupRepository.ENTRY_META), entries.keys)

        val meta = JSONObject(String(entries.getValue(BackupRepository.ENTRY_META), Charsets.UTF_8))
        assertEquals(16, meta.getInt("schemaVersion"))
        assertEquals(info.createdAtMs, meta.getLong("createdAtMs"))
        assertTrue("appVersionName meta'da olmalı", meta.has("appVersionName"))

        val extractedDb = File(tempDir, "extracted.db")
        extractedDb.writeBytes(entries.getValue(BackupRepository.ENTRY_DB))
        assertEquals(listOf("Exported Song"), songTitlesInFile(extractedDb))
        assertEquals(16, userVersionOf(extractedDb))
    }

    // (b) Import: geçerli yedek kabul edilir, canlı DB yedek anına döner.
    @Test
    fun import_validBackup_replacesDatabase_andRequiresRestart() = runBlocking {
        seedSong("v1", "Original Song")
        val backupFile = File(tempDir, "valid_backup.zip")
        assertTrue(repository.exportDatabase(Uri.fromFile(backupFile)).isSuccess)

        seedSong("v2", "Added After Backup")
        assertEquals(
            listOf("Original Song", "Added After Backup"),
            songTitles(db),
        )

        val result = repository.importDatabase(Uri.fromFile(backupFile))
        assertTrue("import başarısız: $result", result.isSuccess)
        val outcome = result.getOrThrow()
        assertTrue("Success beklenir, gelen: $outcome", outcome is RestoreOutcome.Success)
        val success = outcome as RestoreOutcome.Success
        assertEquals(16, success.schemaVersion)
        assertTrue("requiresRestart true olmalı", success.requiresRestart)

        // Yerine yazılan dosya yedek anındaki durumu taşır.
        assertEquals(listOf("Original Song"), songTitlesInFile(dbFile))

        // Room geri yüklenen dosyayı açabilmeli (kimlik hash'i geçerli).
        val reopened = MusicDatabase.build(context)
        try {
            assertEquals(listOf("Original Song"), songTitles(reopened))
        } finally {
            reopened.close()
        }
    }

    // (c1) Bozuk ZIP: Rejected ve canlı DB bozulmaz.
    @Test
    fun import_corruptZip_isRejectedAndDatabaseUntouched() = runBlocking {
        seedSong("v1", "Keep Me")
        val corrupt = File(tempDir, "corrupt.zip")
        corrupt.writeText("bu bir zip dosyası değil")

        val rejected = assertRejected(repository.importDatabase(Uri.fromFile(corrupt)))
        assertTrue(rejected.reason.isNotBlank())

        assertEquals(listOf("Keep Me"), songTitles(db))
    }

    // (c2) Eksik girdi (music.db yok): Rejected ve canlı DB bozulmaz.
    @Test
    fun import_missingDbEntry_isRejectedAndDatabaseUntouched() = runBlocking {
        seedSong("v1", "Keep Me")
        val zipFile = File(tempDir, "meta_only.zip")
        buildZip(zipFile, mapOf(BackupRepository.ENTRY_META to metaJsonBytes(schemaVersion = 16)))

        val rejected = assertRejected(repository.importDatabase(Uri.fromFile(zipFile)))
        assertTrue(
            "gerekçe music.db eksikliğini belirtmeli: ${rejected.reason}",
            rejected.reason.contains(BackupRepository.ENTRY_DB),
        )

        assertEquals(listOf("Keep Me"), songTitles(db))
    }

    // (d) integrity_check hatası: Rejected.
    @Test
    fun import_integrityCheckFailure_isRejected() = runBlocking {
        seedSong("v1", "Keep Me")
        val validZip = exportTo(File(tempDir, "integrity_source.zip"))

        // Sayfa 1'in hücre gösterici alanını boz: integrity_check bunu yakalamalı.
        val corrupted = readZipEntries(validZip).getValue(BackupRepository.ENTRY_DB).copyOf()
        for (i in 108 until minOf(corrupted.size, 800)) {
            corrupted[i] = 0xFF.toByte()
        }
        val badZip = File(tempDir, "integrity_bad.zip")
        buildZip(
            badZip,
            mapOf(
                BackupRepository.ENTRY_DB to corrupted,
                BackupRepository.ENTRY_META to metaJsonBytes(schemaVersion = 16),
            ),
        )

        val rejected = assertRejected(repository.importDatabase(Uri.fromFile(badZip)))
        assertTrue(
            "gerekçe integrity_check olmalı: ${rejected.reason}",
            rejected.reason.contains("integrity_check"),
        )

        assertEquals(listOf("Keep Me"), songTitles(db))
    }

    // (e) Şema sürümü uyumsuz: Rejected ve canlı DB dosyasına yazılmaz.
    @Test
    fun import_schemaVersionMismatch_isRejectedAndFileUntouched() = runBlocking {
        seedSong("v1", "Keep Me")
        val validZip = exportTo(File(tempDir, "v16_source.zip"))

        val downgradedDb = File(tempDir, "v15.db")
        downgradedDb.writeBytes(readZipEntries(validZip).getValue(BackupRepository.ENTRY_DB))
        SQLiteDatabase.openDatabase(
            downgradedDb.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE,
        ).use { raw -> raw.version = 15 }

        val badZip = File(tempDir, "v15_backup.zip")
        buildZip(
            badZip,
            mapOf(
                BackupRepository.ENTRY_DB to downgradedDb.readBytes(),
                BackupRepository.ENTRY_META to metaJsonBytes(schemaVersion = 15),
            ),
        )

        // Export'un checkpoint'i son meşru yazımdır; import öncesi anlık görüntü alınır.
        val bytesBefore = dbFile.readBytes()
        val rejected = assertRejected(repository.importDatabase(Uri.fromFile(badZip)))
        assertTrue(
            "gerekçe şema sürümü uyumsuzluğunu belirtmeli: ${rejected.reason}",
            rejected.reason.contains("şema sürümü uyumsuz"),
        )

        assertArrayEquals("canlı DB dosyası değişmemeli", bytesBefore, dbFile.readBytes())
        assertEquals(listOf("Keep Me"), songTitles(db))
    }

    // (f) Boyut/girdi sayısı sınırları küçük test sınırlarıyla reddedilir.
    @Test
    fun import_sizeLimitsAndEntryCount_areRejected() = runBlocking {
        seedSong("v1", "Keep Me")
        val limited = BackupRepository(
            context = context,
            db = db,
            maxTotalUnzippedBytes = 1024L,
            maxSingleEntryBytes = 512L,
            maxEntryCount = 8,
            expectedSchemaVersion = MusicDatabase.SCHEMA_VERSION,
        )

        // Tek girdi sınırını aşan music.db.
        val oversizedZip = File(tempDir, "oversized.zip")
        buildZip(
            oversizedZip,
            mapOf(
                BackupRepository.ENTRY_DB to ByteArray(800) { 0x41 },
                BackupRepository.ENTRY_META to metaJsonBytes(schemaVersion = 16),
            ),
        )
        val oversizedRejected = assertRejected(limited.importDatabase(Uri.fromFile(oversizedZip)))
        assertTrue(
            "gerekçe boyut sınırı olmalı: ${oversizedRejected.reason}",
            oversizedRejected.reason.contains("boyut"),
        )

        // Girdi sayısı sınırı: 9 girdi.
        val manyZip = File(tempDir, "many_entries.zip")
        ZipOutputStream(FileOutputStream(manyZip)).use { zip ->
            repeat(9) { index ->
                zip.putNextEntry(ZipEntry("entry_$index"))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
            }
        }
        val countRejected = assertRejected(limited.importDatabase(Uri.fromFile(manyZip)))
        assertTrue(
            "gerekçe girdi sayısı sınırı olmalı: ${countRejected.reason}",
            countRejected.reason.contains("girdi sayısı"),
        )

        // İzin listesi dışı / yol içeren girdi (zip-slip denemesi).
        val evilZip = File(tempDir, "evil.zip")
        buildZip(
            evilZip,
            mapOf(
                "../evil.db" to byteArrayOf(1),
                BackupRepository.ENTRY_DB to ByteArray(16) { 0x41 },
                BackupRepository.ENTRY_META to metaJsonBytes(schemaVersion = 16),
            ),
        )
        val evilRejected = assertRejected(limited.importDatabase(Uri.fromFile(evilZip)))
        assertTrue(
            "gerekçe izin verilmeyen girdi olmalı: ${evilRejected.reason}",
            evilRejected.reason.contains("İzin verilmeyen"),
        )

        assertEquals(listOf("Keep Me"), songTitles(db))
    }

    @Test
    fun productionLimits_are512MiB() {
        assertEquals(512L * 1024L * 1024L, BackupRepository.MAX_TOTAL_UNZIPPED_BYTES)
        assertEquals(512L * 1024L * 1024L, BackupRepository.MAX_SINGLE_ENTRY_BYTES)
        assertEquals(8, BackupRepository.MAX_ENTRY_COUNT)
    }

    // --- Yardımcılar ---

    private suspend fun seedSong(videoId: String, title: String) {
        db.libraryDao().upsertSongs(
            listOf(
                SongEntity(
                    videoId = videoId,
                    title = title,
                    artist = "Artist",
                    durationSec = 60,
                    thumbnail = "",
                ),
            ),
        )
    }

    private suspend fun exportTo(file: File): File {
        val result = repository.exportDatabase(Uri.fromFile(file))
        assertTrue("export başarısız: $result", result.isSuccess)
        return file
    }

    private fun assertRejected(result: Result<RestoreOutcome>): RestoreOutcome.Rejected {
        assertTrue("sonuç failure olmamalı: $result", result.isSuccess)
        val outcome = result.getOrThrow()
        assertTrue("Rejected beklenir, gelen: $outcome", outcome is RestoreOutcome.Rejected)
        return outcome as RestoreOutcome.Rejected
    }

    private fun songTitles(database: MusicDatabase): List<String> {
        val titles = mutableListOf<String>()
        database.openHelper.writableDatabase
            .query("SELECT title FROM songs ORDER BY videoId")
            .use { cursor ->
                while (cursor.moveToNext()) titles += cursor.getString(0) ?: ""
            }
        return titles
    }

    private fun songTitlesInFile(file: File): List<String> =
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            val titles = mutableListOf<String>()
            raw.rawQuery("SELECT title FROM songs ORDER BY videoId", null).use { cursor ->
                while (cursor.moveToNext()) titles += cursor.getString(0) ?: ""
            }
            titles
        }

    private fun userVersionOf(file: File): Int =
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            var version = -1
            raw.rawQuery("PRAGMA user_version", null).use { cursor ->
                if (cursor.moveToFirst()) version = cursor.getInt(0)
            }
            version
        }

    private fun readZipEntries(file: File): Map<String, ByteArray> {
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(file.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                entries[entry.name] = zip.readBytes()
                entry = zip.nextEntry
            }
        }
        return entries
    }

    private fun buildZip(file: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    private fun metaJsonBytes(schemaVersion: Int): ByteArray =
        JSONObject().apply {
            put("schemaVersion", schemaVersion)
            put("createdAtMs", 1_700_000_000_000L)
            put("appVersionName", "test")
        }.toString().toByteArray(Charsets.UTF_8)
}

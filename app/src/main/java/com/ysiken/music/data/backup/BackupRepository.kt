package com.ysiken.music.data.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.ysiken.music.core.database.MusicDatabase
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Room veritabanının tam yedeğini (ZIP) dışa aktarır ve geri yükler.
 *
 * ZIP içeriği:
 * - `music.db` — `MusicDatabase.DATABASE_NAME` dosyasının anlık kopyası
 *   (WAL checkpoint sonrası; `-wal`/`-shm` dahil edilmez),
 * - `meta.json` — `{schemaVersion, createdAtMs, appVersionName}`.
 *
 * Geri yükleme doğrulamaları (canlı DB'ye dokunmadan, geçici dizinde):
 * girdi sayısı ≤ [MAX_ENTRY_COUNT], yalnız `music.db` + `meta.json`,
 * toplam açılmış boyut ≤ [MAX_TOTAL_UNZIPPED_BYTES], tek girdi boyutu
 * ≤ [MAX_SINGLE_ENTRY_BYTES] (zip-bomb koruması), `PRAGMA integrity_check`
 * = `ok`, `PRAGMA user_version` == [MusicDatabase.SCHEMA_VERSION].
 *
 * Doğrulama geçerse mevcut dosyalar güvenlik kopyasına alınır, Room kapatılır,
 * yeni dosya ana yola yazılır; yazma sırasında hata olursa güvenlik kopyası
 * geri yüklenir ve [Result.failure] döner. Başarıda
 * [RestoreOutcome.Success] (`requiresRestart = true`) döner — Room örneği
 * kapatıldığı için DB'nin yeniden açılması/yapılandırılması çağrana aittir.
 *
 * İptal: [CancellationException] her zaman yeniden fırlatılır; diğer tüm
 * hatalar [Result.failure] olarak döner (doğrulama retleri
 * [RestoreOutcome.Rejected] olarak).
 */
@Singleton
class BackupRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: MusicDatabase,
) {
    // Üretim sınırlarının testlerde küçük değerlerle sınanabilmesi için ikinci
    // kurucu; @Inject birincil kurucuda Hilt'in sağlayamayacağı parametre yoktur.
    private var maxTotalUnzippedBytes: Long = MAX_TOTAL_UNZIPPED_BYTES
    private var maxSingleEntryBytes: Long = MAX_SINGLE_ENTRY_BYTES
    private var maxEntryCount: Int = MAX_ENTRY_COUNT
    private var expectedSchemaVersion: Int = MusicDatabase.SCHEMA_VERSION

    constructor(
        context: Context,
        db: MusicDatabase,
        maxTotalUnzippedBytes: Long,
        maxSingleEntryBytes: Long,
        maxEntryCount: Int,
        expectedSchemaVersion: Int,
    ) : this(context, db) {
        this.maxTotalUnzippedBytes = maxTotalUnzippedBytes
        this.maxSingleEntryBytes = maxSingleEntryBytes
        this.maxEntryCount = maxEntryCount
        this.expectedSchemaVersion = expectedSchemaVersion
    }

    suspend fun exportDatabase(uri: Uri): Result<BackupInfo> = withContext(Dispatchers.IO) {
        try {
            val sourceFile = databaseFile()
            if (!sourceFile.isFile) {
                return@withContext Result.failure(
                    IllegalStateException("Veritabanı dosyası bulunamadı: ${sourceFile.absolutePath}"),
                )
            }
            // WAL içeriğini ana dosyaya taşı ki kopya güncel ve tutarlı olsun;
            // -wal/-shm ZIP'e girmez.
            checkpointWal()

            val createdAtMs = System.currentTimeMillis()
            val metaJson = JSONObject().apply {
                put("schemaVersion", expectedSchemaVersion)
                put("createdAtMs", createdAtMs)
                put("appVersionName", appVersionName())
            }.toString()

            val rawOut = context.contentResolver.openOutputStream(uri)
                ?: return@withContext Result.failure(
                    IllegalStateException("Yedek çıktısı açılamadı: $uri"),
                )
            val counting = CountingOutputStream(rawOut)
            ZipOutputStream(counting).use { zip ->
                zip.putNextEntry(ZipEntry(ENTRY_DB))
                sourceFile.inputStream().use { input -> input.copyTo(zip) }
                zip.closeEntry()
                zip.putNextEntry(ZipEntry(ENTRY_META))
                zip.write(metaJson.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            Result.success(
                BackupInfo(
                    fileName = displayNameOf(uri),
                    createdAtMs = createdAtMs,
                    schemaVersion = expectedSchemaVersion,
                    sizeBytes = counting.bytesWritten,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun importDatabase(uri: Uri): Result<RestoreOutcome> = withContext(Dispatchers.IO) {
        var workDir: File? = null
        try {
            val workDirectory = File(
                context.cacheDir,
                "backup_restore_${System.nanoTime()}",
            ).apply { mkdirs() }
            workDir = workDirectory
            val input = context.contentResolver.openInputStream(uri)
                ?: return@withContext Result.failure(
                    IllegalStateException("Yedek girdisi açılamadı: $uri"),
                )
            // 1) Geçici dizine sınırlarla çıkar + doğrula (canlı DB'ye dokunulmaz).
            val extracted = extractBackup(input, workDirectory)
            extracted.schemaVersion = validateExtracted(extracted)

            // 2) Güvenlik kopyası (DB + wal + shm) al, Room'u kapat, dosyayı değiştir.
            val targetFile = databaseFile()
            val safetyDir = File(workDirectory, "safety").apply { mkdirs() }
            checkpointWal()
            val safety = copySafetyBackup(targetFile, safetyDir)
            try {
                db.close()
                deleteSidecarFiles(targetFile)
                copyReplacing(extracted.dbFile, targetFile)
            } catch (e: CancellationException) {
                runCatching { restoreSafetyBackup(safety, targetFile) }
                throw e
            } catch (e: Exception) {
                try {
                    restoreSafetyBackup(safety, targetFile)
                } catch (restoreError: Exception) {
                    if (restoreError !== e) e.addSuppressed(restoreError)
                }
                return@withContext Result.failure(e)
            }
            Result.success(
                RestoreOutcome.Success(
                    schemaVersion = extracted.schemaVersion,
                    requiresRestart = true,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackupRejectedException) {
            Result.success(RestoreOutcome.Rejected(e.reason))
        } catch (e: ZipException) {
            Result.success(
                RestoreOutcome.Rejected(
                    "Geçersiz yedek dosyası (ZIP açılamadı): ${e.message ?: e.javaClass.simpleName}",
                ),
            )
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            workDir?.deleteRecursively()
        }
    }

    /**
     * ZIP'i [workDir] altına akış halinde çıkarır. Boyut sayaçları yazarken
     * artırılır; sınır aşımında ara dosya geçici dizinde kalır ve üst katmanda
     * tüm dizin silinir (zip-bomb disk doldurma koruması).
     */
    private fun extractBackup(input: InputStream, workDir: File): ExtractedBackup {
        var dbFile: File? = null
        var metaFile: File? = null
        var entryCount = 0
        var totalBytes = 0L
        // Girdi sayısı sınırı, girdi adı doğrulamasından önce raporlanmalı:
        // adı hatalı ilk girdide hemen reddetmek, toplam sayı aşılmış olsa
        // bile yanlış gerekçeyi döndürür. Bu yüzden adı reddini erteleriz;
        // reddedilen girdi yine de diske yazılmadan geçilir (zip-slip
        // koruması korunur) ve döngü sonunda ilk red gerekçesi döndürülür.
        var deferredRejection: String? = null
        val buffer = ByteArray(8192)
        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                entryCount++
                if (entryCount > maxEntryCount) {
                    throw BackupRejectedException(
                        "ZIP girdi sayısı sınırı aşıldı: en fazla $maxEntryCount girdi kabul edilir",
                    )
                }
                val name = entry.name
                // İzin listesi aynı zamanda zip-slip'i de kapatır: yol içeren
                // hiçbir girdi kabul edilmez.
                if (name != ENTRY_DB && name != ENTRY_META) {
                    if (deferredRejection == null) {
                        deferredRejection = "İzin verilmeyen ZIP girdisi: $name"
                    }
                    // Yazmadan geç: sonraki girdi sayısı sınırı yine de
                    // denetlenebilir (nextEntry okunmayan girdiyi atlar).
                    entry = zip.nextEntry
                    continue
                }
                val dest = File(workDir, name)
                if (name == ENTRY_DB) {
                    if (dbFile != null) {
                        if (deferredRejection == null) {
                            deferredRejection = "Yinelenen ZIP girdisi: $name"
                        }
                        entry = zip.nextEntry
                        continue
                    }
                    dbFile = dest
                } else {
                    if (metaFile != null) {
                        if (deferredRejection == null) {
                            deferredRejection = "Yinelenen ZIP girdisi: $name"
                        }
                        entry = zip.nextEntry
                        continue
                    }
                    metaFile = dest
                }
                var entryBytes = 0L
                dest.outputStream().use { out ->
                    while (true) {
                        val read = zip.read(buffer)
                        if (read == -1) break
                        entryBytes += read
                        totalBytes += read
                        if (entryBytes > maxSingleEntryBytes) {
                            throw BackupRejectedException(
                                "ZIP tek girdi boyutu sınırı aşıldı: $name",
                            )
                        }
                        if (totalBytes > maxTotalUnzippedBytes) {
                            throw BackupRejectedException(
                                "ZIP toplam açılmış boyut sınırı aşıldı",
                            )
                        }
                        out.write(buffer, 0, read)
                    }
                }
                entry = zip.nextEntry
            }
        }
        // Toplam girdi sayısı sınırı aşılmadıysa ertelenen adı reddini döndür.
        deferredRejection?.let { throw BackupRejectedException(it) }
        val db = dbFile ?: throw BackupRejectedException("Yedek içinde $ENTRY_DB bulunamadı")
        val meta = metaFile ?: throw BackupRejectedException("Yedek içinde $ENTRY_META bulunamadı")
        return ExtractedBackup(dbFile = db, metaFile = meta)
    }

    /**
     * Çıkarılan yedeği salt-okunur açarak doğrular; canlı DB'ye yazmaz.
     * Şema sürümü hem `meta.json` hem `PRAGMA user_version` üzerinden
     * [expectedSchemaVersion] ile karşılaştırılır.
     */
    private fun validateExtracted(extracted: ExtractedBackup): Int {
        val meta = try {
            JSONObject(extracted.metaFile.readText(Charsets.UTF_8))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw BackupRejectedException("meta.json okunamadı/geçersiz: ${e.message ?: e.javaClass.simpleName}")
        }
        val metaVersion = meta.optInt("schemaVersion", UNKNOWN_SCHEMA_VERSION)
        if (metaVersion != expectedSchemaVersion) {
            throw BackupRejectedException(
                "şema sürümü uyumsuz: yedek meta.json sürümü $metaVersion, beklenen $expectedSchemaVersion",
            )
        }

        val userVersion = try {
            SQLiteDatabase.openDatabase(
                extracted.dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY,
            ).use { raw ->
                val integrityResults = mutableListOf<String>()
                raw.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        integrityResults += cursor.getString(0) ?: ""
                    }
                }
                if (integrityResults.size != 1 ||
                    !integrityResults[0].equals("ok", ignoreCase = true)
                ) {
                    throw BackupRejectedException(
                        "integrity_check başarısız: " +
                            integrityResults.take(5).joinToString("; ").ifBlank { "sonuç yok" },
                    )
                }
                var version = UNKNOWN_SCHEMA_VERSION
                raw.rawQuery("PRAGMA user_version", null).use { cursor ->
                    if (cursor.moveToFirst()) version = cursor.getInt(0)
                }
                version
            }
        } catch (e: BackupRejectedException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: SQLiteException) {
            throw BackupRejectedException(
                "integrity_check yapılamadı, yedek veritabanı bozuk olabilir: ${e.message}",
            )
        }
        if (userVersion != expectedSchemaVersion) {
            throw BackupRejectedException(
                "şema sürümü uyumsuz: yedek veritabanı sürümü $userVersion, beklenen $expectedSchemaVersion",
            )
        }
        return userVersion
    }

    private fun checkpointWal() {
        db.openHelper.writableDatabase
            .query("PRAGMA wal_checkpoint(TRUNCATE)")
            .use { cursor -> cursor.moveToFirst() }
    }

    /** Açık Room dosyasının gerçek yolunu döner; bellek-içi DB'de context yoluna düşer. */
    private fun databaseFile(): File {
        val helperPath = try {
            db.openHelper.readableDatabase.path
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (!helperPath.isNullOrBlank() && helperPath != ":memory:") {
            return File(helperPath)
        }
        return context.getDatabasePath(MusicDatabase.DATABASE_NAME)
    }

    private fun deleteSidecarFiles(targetFile: File) {
        File(targetFile.absolutePath + "-wal").delete()
        File(targetFile.absolutePath + "-shm").delete()
    }

    private fun copySafetyBackup(targetFile: File, safetyDir: File): SafetyBackup {
        fun copySidecar(source: File, destName: String): File? {
            if (!source.isFile) return null
            val dest = File(safetyDir, destName)
            source.inputStream().use { input -> dest.outputStream().use { out -> input.copyTo(out) } }
            return dest
        }
        return SafetyBackup(
            mainFile = copySidecar(targetFile, targetFile.name),
            walFile = copySidecar(File(targetFile.absolutePath + "-wal"), targetFile.name + "-wal"),
            shmFile = copySidecar(File(targetFile.absolutePath + "-shm"), targetFile.name + "-shm"),
        )
    }

    private fun restoreSafetyBackup(safety: SafetyBackup, targetFile: File) {
        deleteSidecarFiles(targetFile)
        targetFile.delete()
        safety.mainFile?.let { copyReplacing(it, targetFile) }
        safety.walFile?.let { copyReplacing(it, File(targetFile.absolutePath + "-wal")) }
        safety.shmFile?.let { copyReplacing(it, File(targetFile.absolutePath + "-shm")) }
    }

    private fun copyReplacing(source: File, dest: File) {
        dest.parentFile?.mkdirs()
        source.inputStream().use { input ->
            dest.outputStream().use { out ->
                input.copyTo(out)
                out.flush()
                try {
                    out.fd.sync()
                } catch (e: Exception) {
                    Log.w(TAG, "Yedek dosyası senkronize edilemedi: ${dest.absolutePath}", e)
                }
            }
        }
    }

    private fun displayNameOf(uri: Uri): String {
        try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) {
                        cursor.getString(index)?.takeIf { it.isNotBlank() }?.let { name ->
                            return fileNameOnly(name) ?: DEFAULT_BACKUP_FILE_NAME
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Sorgu desteklenmiyorsa (örn. file:// Uri) son segmente düşülür.
            Log.w(TAG, "DISPLAY_NAME sorgulanamadı, Uri segmentine düşülüyor: $uri", e)
        }
        val segment = uri.lastPathSegment ?: return DEFAULT_BACKUP_FILE_NAME
        return fileNameOnly(segment, stripVolumePrefix = true) ?: DEFAULT_BACKUP_FILE_NAME
    }

    /**
     * Verilen ad/yoldan yalnız dosya adını döner; yol bileşeni varsa kırpar.
     * `DISPLAY_NAME` bazı sağlayıcılarda (örn. Robolectric'te `file://`
     * sorgusunda) yalnız dosya adı yerine tam yol dönebilir; oysa
     * [BackupInfo.fileName] sözleşmesi yalnız dosya adıdır. Bu yüzden hem
     * `/` hem Windows `\` ayracı elle kırpılır (`File.name` Android/Linux'ta
     * `\`yi ayraç saymaz). Uri son segmentindeki `primary:` benzeri birim
     * öneki de istenirse kırpılır.
     */
    private fun fileNameOnly(name: String, stripVolumePrefix: Boolean = false): String? {
        var fileName = name.substringAfterLast('/').substringAfterLast('\\')
        if (stripVolumePrefix) {
            fileName = fileName.substringAfterLast(':')
        }
        return fileName.takeIf { it.isNotBlank() }
    }

    private fun appVersionName(): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
            ?: UNKNOWN_VERSION
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        UNKNOWN_VERSION
    }

    private data class ExtractedBackup(
        val dbFile: File,
        val metaFile: File,
        var schemaVersion: Int = UNKNOWN_SCHEMA_VERSION,
    )

    private data class SafetyBackup(
        val mainFile: File?,
        val walFile: File?,
        val shmFile: File?,
    )

    /** Doğrulama reddi: canlı DB'ye dokunmadan [RestoreOutcome.Rejected]'e çevrilir. */
    private class BackupRejectedException(val reason: String) : Exception(reason)

    private class CountingOutputStream(outputStream: OutputStream) : FilterOutputStream(outputStream) {
        private val delegate: OutputStream = outputStream

        var bytesWritten: Long = 0
            private set

        override fun write(b: Int) {
            delegate.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            bytesWritten += len
        }
    }

    companion object {
        private const val TAG = "BackupRepository"
        const val ENTRY_DB = "music.db"
        const val ENTRY_META = "meta.json"
        const val DEFAULT_BACKUP_FILE_NAME = "ysiken_music_backup.zip"
        const val MAX_ENTRY_COUNT = 8
        const val MAX_TOTAL_UNZIPPED_BYTES: Long = 512L * 1024L * 1024L
        const val MAX_SINGLE_ENTRY_BYTES: Long = 512L * 1024L * 1024L
        private const val UNKNOWN_VERSION = "unknown"
        private const val UNKNOWN_SCHEMA_VERSION = -1
    }
}

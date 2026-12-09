package com.ysiken.music.data.downloader

import android.content.ContentValues
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.BaseColumns
import android.provider.MediaStore
import com.ysiken.music.core.common.safeFileName
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Copies a downloaded song from the private dir to the public Music/ collection. */
@Singleton
class StorageExporter @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    suspend fun export(source: File, artist: String, title: String): Result<Uri> =
        withContext(Dispatchers.IO) {
            runCatching {
                // Sabit ".m4a" HATAydı: Hi-Fi FLAC/MP3/WAV (ve sıkıştırılmış arşiv
                // paketleri) yanlış uzantıyla dışa aktarılıyordu — kaynak uzantısı korunur.
                // REV10 A4/G5: exportLegacy DALI KALDIRILDI — API<29'da
                // WRITE_EXTERNAL_STORAGE runtime izni hiç istenmediğinden yol
                // zaten DAIMA başarısızdı; çağrı tarafı (AppViewModel.export)
                // SDK<29'u dürüst uyarıyla keser. Yol artık yalnız MediaStore.
                val ext = source.extension.ifBlank { "m4a" }
                val fileName = "${safeFileName(artist)} - ${safeFileName(title)}.$ext"
                exportViaMediaStore(source, fileName, ext, artist, title)
            // WP-09 (sınıf 1): CE Result.failure'a çevrilmez; diğer hatalar Result olarak döner.
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }

    private fun exportViaMediaStore(source: File, fileName: String, ext: String, artist: String, title: String): Uri {
        val resolver = context.contentResolver
        val isArchive = ext.equals("zip", ignoreCase = true) || ext.equals("rar", ignoreCase = true)

        val collection = if (Build.VERSION.SDK_INT >= 29) {
            if (isArchive) {
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val mime = when (ext.lowercase()) {
            "flac" -> "audio/flac"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "ogg" -> "audio/ogg"
            "opus" -> "audio/opus"
            "zip" -> "application/zip"
            "rar" -> "application/vnd.rar"
            "m4a", "mp4" -> "audio/mp4"
            else -> "application/octet-stream"
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (!isArchive) {
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
                put(MediaStore.Audio.Media.TITLE, title)
                put(MediaStore.Audio.Media.ARTIST, artist)
            }
            if (Build.VERSION.SDK_INT >= 29) {
                val relativePath = if (isArchive) Environment.DIRECTORY_DOWNLOADS else Environment.DIRECTORY_MUSIC
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val existing = findExistingExport(collection, fileName, isArchive)
        var item: Uri? = null
        var isNew = true

        if (existing != null) {
            val updated = runCatching { resolver.update(existing, values, null, null) }.getOrDefault(0)
            if (updated > 0) {
                item = existing
                isNew = false
            }
        }

        if (item == null) {
            if (existing != null) {
                val ext = fileName.substringAfterLast('.', "")
                val base = fileName.substringBeforeLast('.')
                val timestampedName = if (ext.isNotEmpty()) "${base}_${System.currentTimeMillis()}.$ext" else "${base}_${System.currentTimeMillis()}"
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, timestampedName)
            }
            item = resolver.insert(collection, values) ?: error("MediaStore kaydı oluşturulamadı")
            isNew = true
        }

        try {
            resolver.openOutputStream(item)?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: error("Çıkış akışı açılamadı")
            if (Build.VERSION.SDK_INT >= 29) {
                val publishValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                checkMediaStoreUpdateSucceeded(
                    resolver.update(item, publishValues, null, null),
                    "MediaStore kaydı yayımlanamadı",
                )
            }
            return item
        } catch (t: Throwable) {
            if (isNew) {
                // Hata anında IS_PENDING = 1 hayalet dosya sızıntısını önlemek için rollback
                runCatching { resolver.delete(item, null, null) }
            } else if (Build.VERSION.SDK_INT >= 29) {
                runCatching {
                    resolver.update(
                        item,
                        ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                        null,
                        null,
                    )
                }
            }
            throw t
        }
    }

    private fun findExistingExport(collection: Uri, fileName: String, isArchive: Boolean): Uri? {
        val (selection, selectionArgs) = mediaStoreExportLookup(fileName, isArchive, Build.VERSION.SDK_INT)
        return context.contentResolver.query(
            collection,
            arrayOf(BaseColumns._ID),
            selection,
            selectionArgs,
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            ContentUris.withAppendedId(collection, cursor.getLong(0))
        }
    }
}

internal fun mediaStoreExportLookup(
    fileName: String,
    isArchive: Boolean,
    sdkInt: Int,
): Pair<String, Array<String>> =
    if (sdkInt >= 29) {
        val relativePath = if (isArchive) Environment.DIRECTORY_DOWNLOADS else Environment.DIRECTORY_MUSIC
        "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND " +
            "(${MediaStore.MediaColumns.RELATIVE_PATH}=? OR ${MediaStore.MediaColumns.RELATIVE_PATH}=?)" to
            arrayOf(fileName, relativePath, "$relativePath/")
    } else {
        "${MediaStore.MediaColumns.DISPLAY_NAME}=?" to arrayOf(fileName)
    }

internal fun checkMediaStoreUpdateSucceeded(updatedRows: Int, message: String) {
    check(updatedRows > 0) { message }
}

package com.ysiken.music.data.local

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

internal data class ResolvedLocalArtwork(
    val localThumbPath: String?,
    val localCoverPath: String?,
    val thumbnail: String,
)

internal interface LocalArtworkProbe {
    fun loadMediaStoreThumbnail(contentUri: Uri): Bitmap?
    fun openAlbumArtBytes(albumArtUri: Uri): ByteArray?
    fun extractEmbeddedPicture(contentUri: Uri, filePath: String?): ByteArray?
}

internal class AndroidLocalArtworkProbe(
    private val context: Context,
) : LocalArtworkProbe {

    override fun loadMediaStoreThumbnail(contentUri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return runCatching {
            context.contentResolver.loadThumbnail(contentUri, Size(THUMB_MAX_PX, THUMB_MAX_PX), null)
        }.getOrNull()
    }

    override fun openAlbumArtBytes(albumArtUri: Uri): ByteArray? = runCatching {
        context.contentResolver.openInputStream(albumArtUri)?.use { input ->
            readBoundedBytes(input, MAX_ARTWORK_BYTES)
        }?.takeIf { it.isNotEmpty() && LocalAudioArtworkResolver.isValidImagePayload(it) }
    }.getOrNull()

    override fun extractEmbeddedPicture(contentUri: Uri, filePath: String?): ByteArray? {
        val fromUri = runCatching {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(context, contentUri)
                mmr.embeddedPicture?.takeIf { it.isNotEmpty() }
            } finally {
                runCatching { mmr.release() }
            }
        }.getOrNull()
        if (fromUri != null) return fromUri

        val path = filePath?.takeIf { it.isNotBlank() } ?: return null
        val file = File(path)
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(file.absolutePath)
                mmr.embeddedPicture?.takeIf { it.isNotEmpty() }
            } finally {
                runCatching { mmr.release() }
            }
        }.getOrNull()
    }

    private fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read == -1) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    private companion object {
        const val THUMB_MAX_PX = 256
        const val MAX_ARTWORK_BYTES = 8 * 1024 * 1024
    }
}

internal class LocalAudioArtworkResolver internal constructor(
    private val context: Context,
    private val probe: LocalArtworkProbe,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val negativeCacheTtlMs: Long = DEFAULT_NEGATIVE_CACHE_TTL_MS,
) {
    constructor(context: Context) : this(
        context = context,
        probe = AndroidLocalArtworkProbe(context),
    )

    private val negativeCache = ConcurrentHashMap<Long, Long>()

    fun clearNegativeCache() {
        negativeCache.clear()
    }

    fun isNegativelyCached(id: Long): Boolean {
        val ts = negativeCache[id] ?: return false
        if (nowMs() - ts >= negativeCacheTtlMs) {
            negativeCache.remove(id, ts)
            return false
        }
        return true
    }

    fun cachedFileNamesSnapshot(): Set<String>? {
        val coversDir = File(context.filesDir, "covers")
        if (!coversDir.exists() || !coversDir.isDirectory) return emptySet()
        return coversDir.list()?.toHashSet()
    }

    fun resolveCachedOnly(
        id: Long,
        cachedFileNames: Set<String>? = null,
    ): ResolvedLocalArtwork? {
        val thumbName = "local_${id}_thumb.jpg"
        if (cachedFileNames != null && thumbName !in cachedFileNames) {
            return null
        }
        val coversDir = File(context.filesDir, "covers")
        val thumbFile = File(coversDir, thumbName)
        if (!thumbFile.exists() || !thumbFile.isFile || thumbFile.length() <= 0L) {
            return null
        }
        val coverFile = File(coversDir, "local_${id}_cover.jpg")
        val existingCover = coverFile.takeIf { it.exists() && it.isFile && it.length() > 0L }?.absolutePath
            ?: thumbFile.absolutePath
        return ResolvedLocalArtwork(
            localThumbPath = thumbFile.absolutePath,
            localCoverPath = existingCover,
            thumbnail = Uri.fromFile(thumbFile).toString(),
        )
    }

    fun resolve(
        id: Long,
        contentUri: Uri,
        albumId: Long?,
        filePath: String? = null,
    ): ResolvedLocalArtwork {
        val coversDir = File(context.filesDir, "covers")
        val thumbFile = File(coversDir, "local_${id}_thumb.jpg")
        val coverFile = File(coversDir, "local_${id}_cover.jpg")

        if (thumbFile.exists() && thumbFile.length() > 0L) {
            val existingCover = coverFile.takeIf { it.exists() && it.length() > 0L }?.absolutePath
                ?: thumbFile.absolutePath
            return ResolvedLocalArtwork(
                localThumbPath = thumbFile.absolutePath,
                localCoverPath = existingCover,
                thumbnail = Uri.fromFile(thumbFile).toString(),
            )
        }

        if (isNegativelyCached(id)) {
            return EMPTY_RESOLVED
        }

        val bitmap = probe.loadMediaStoreThumbnail(contentUri)
        if (bitmap != null) {
            val jpeg = bitmapToJpegBytes(bitmap, THUMB_MAX_PX)
            if (jpeg != null && jpeg.isNotEmpty()) {
                if (!coversDir.exists()) coversDir.mkdirs()
                runCatching {
                    thumbFile.writeBytes(jpeg)
                    if (!coverFile.exists() || coverFile.length() == 0L) {
                        coverFile.writeBytes(jpeg)
                    }
                }
            }
        }

        if (!thumbFile.exists() || thumbFile.length() == 0L) {
            val albumArtBytes = albumId?.takeIf { it > 0L }?.let { validId ->
                probe.openAlbumArtBytes(Uri.parse("content://media/external/audio/albumart/$validId"))
            }
            val rawBytes = albumArtBytes ?: probe.extractEmbeddedPicture(contentUri, filePath)
            if (rawBytes != null && rawBytes.isNotEmpty() && isValidImagePayload(rawBytes)) {
                if (!coversDir.exists()) coversDir.mkdirs()
                val thumbBytes = downsampleToJpegOrNull(rawBytes, THUMB_MAX_PX) ?: rawBytes
                val coverBytes = downsampleToJpegOrNull(rawBytes, COVER_MAX_PX) ?: rawBytes
                runCatching {
                    thumbFile.writeBytes(thumbBytes)
                    coverFile.writeBytes(coverBytes)
                }
            }
        }

        if (thumbFile.exists() && thumbFile.length() > 0L) {
            negativeCache.remove(id)
            val resolvedCover = coverFile.takeIf { it.exists() && it.length() > 0L }?.absolutePath
                ?: thumbFile.absolutePath
            return ResolvedLocalArtwork(
                localThumbPath = thumbFile.absolutePath,
                localCoverPath = resolvedCover,
                thumbnail = Uri.fromFile(thumbFile).toString(),
            )
        }

        negativeCache[id] = nowMs()
        return EMPTY_RESOLVED
    }

    private fun bitmapToJpegBytes(bitmap: Bitmap, maxPx: Int): ByteArray? = runCatching {
        val scaled = scaleBitmapIfNeeded(bitmap, maxPx)
        val out = ByteArrayOutputStream()
        val ok = scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
        if (scaled !== bitmap) scaled.recycle()
        if (ok) out.toByteArray().takeIf { it.isNotEmpty() } else null
    }.getOrNull()

    private fun downsampleToJpegOrNull(rawBytes: ByteArray, maxPx: Int): ByteArray? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

        var sampleSize = 1
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        while (maxDim / sampleSize > maxPx * 2) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
            ?: return@runCatching null
        val jpeg = bitmapToJpegBytes(decoded, maxPx)
        decoded.recycle()
        jpeg
    }.getOrNull()

    private fun scaleBitmapIfNeeded(bitmap: Bitmap, maxPx: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= maxPx && h <= maxPx) return bitmap
        val ratio = maxPx.toFloat() / maxOf(w, h).toFloat()
        val targetW = (w * ratio).toInt().coerceAtLeast(1)
        val targetH = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    internal companion object {
        const val THUMB_MAX_PX = 256
        const val COVER_MAX_PX = 512
        const val DEFAULT_NEGATIVE_CACHE_TTL_MS = 60 * 60_000L
        val EMPTY_RESOLVED = ResolvedLocalArtwork(
            localThumbPath = null,
            localCoverPath = null,
            thumbnail = "",
        )

        fun isValidImagePayload(bytes: ByteArray): Boolean {
            if (bytes.size < 4) return false
            val isJpeg = (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte())
            val isPng = (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte())
            val isGif = (bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() && bytes[3] == '8'.code.toByte())
            val isBmp = (bytes[0] == 'B'.code.toByte() && bytes[1] == 'M'.code.toByte())
            val isWebp = bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
            if (isJpeg || isPng || isGif || isBmp || isWebp) return true

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            return bounds.outWidth > 0 && bounds.outHeight > 0
        }
    }
}

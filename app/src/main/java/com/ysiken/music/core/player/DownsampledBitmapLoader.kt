package com.ysiken.music.core.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.annotation.OptIn
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Binder 1 MB TransactionTooLargeException ve SystemUI bildirim çöküşünü önleyen
 * 512x512 piksel sınırlı ve inSampleSize optimizasyonlu BitmapLoader.
 *
 * Media3'ün varsayılan SimpleBitmapLoader'ı yerel ve FLAC/uzak kapakları ARGB_8888 olarak
 * ham boyutta (3000x3000px = 36MB) belleğe alıp IPC üzerinden SystemUI bildirimine
 * aktarmaya çalışarak TransactionTooLargeException oluşturuyordu. Bu loader,
 * BitmapFactory.Options.inSampleSize ile çözünürlüğü tam 256x256'ya sınırlar ve
 * yazılım bitmap'i (RGB_565) kullanarak Binder yükünü 1 MB'tan 128 KB'a indirir.
 */
@OptIn(UnstableApi::class)
class DownsampledBitmapLoader(
    private val context: Context,
) : BitmapLoader {

    private val executor = MoreExecutors.listeningDecorator(
        Executors.newSingleThreadExecutor()
    )

    fun shutdown() {
        executor.shutdownNow()
    }

    override fun supportsMimeType(mimeType: String): Boolean {
        return Util.isBitmapFactorySupportedMimeType(mimeType)
    }

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
        return executor.submit(Callable {
            decodeSampledBitmap(data, 256, 256)
        })
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        return executor.submit(Callable {
            loadSampledBitmap(uri, 256, 256)
        })
    }

    private fun calculateInSampleSize(options: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
        val height = options.outHeight
        val width = options.outWidth
        var inSampleSize = 1

        if (height > reqHeight || width > reqWidth) {
            val halfHeight = height / 2
            val halfWidth = width / 2
            while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    private fun decodeSampledBitmap(data: ByteArray, reqWidth: Int, reqHeight: Int): Bitmap {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(data, 0, data.size, options)
        options.inSampleSize = calculateInSampleSize(options, reqWidth, reqHeight)
        options.inJustDecodeBounds = false
        options.inPreferredConfig = Bitmap.Config.RGB_565
        val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size, options)
            ?: throw IllegalArgumentException("Could not decode image data")
        return scaleDownIfNeeded(bitmap, reqWidth, reqHeight)
    }

    private fun loadSampledBitmap(uri: Uri, reqWidth: Int, reqHeight: Int): Bitmap {
        return when (uri.scheme) {
            "file" -> {
                val path = uri.path ?: throw IOException("Invalid file URI: $uri")
                val options = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                BitmapFactory.decodeFile(path, options)
                options.inSampleSize = calculateInSampleSize(options, reqWidth, reqHeight)
                options.inJustDecodeBounds = false
                options.inPreferredConfig = Bitmap.Config.RGB_565
                val bitmap = BitmapFactory.decodeFile(path, options)
                    ?: throw IOException("Could not decode file: $path")
                scaleDownIfNeeded(bitmap, reqWidth, reqHeight)
            }
            "content" -> {
                val streamBitmap = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { decodeSampledBitmap(it, reqWidth, reqHeight) }
                }.getOrNull()
                if (streamBitmap != null) return streamBitmap

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val thumbBitmap = runCatching {
                        context.contentResolver.loadThumbnail(uri, Size(reqWidth, reqHeight), null)
                    }.getOrNull()
                    if (thumbBitmap != null) {
                        return scaleDownIfNeeded(thumbBitmap, reqWidth, reqHeight)
                    }
                }

                val embeddedBytes = runCatching {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context, uri)
                        retriever.embeddedPicture?.takeIf { it.isNotEmpty() }
                    } finally {
                        runCatching { retriever.release() }
                    }
                }.getOrNull()
                if (embeddedBytes != null) {
                    return decodeSampledBitmap(embeddedBytes, reqWidth, reqHeight)
                }

                throw IOException("Could not open content URI: $uri")
            }
            "http", "https" -> {
                val connection = (java.net.URL(uri.toString()).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                    instanceFollowRedirects = true
                }
                try {
                    val stream = if (connection.responseCode in 200..299) {
                        connection.inputStream
                    } else {
                        connection.errorStream?.close()
                        throw IOException("HTTP ${connection.responseCode} for $uri")
                    }
                    val bytes = stream.use { it.readBytes() }
                    decodeSampledBitmap(bytes, reqWidth, reqHeight)
                } finally {
                    connection.disconnect()
                }
            }
            else -> throw IllegalArgumentException("Unsupported URI scheme: ${uri.scheme}")
        }
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxW: Int, maxH: Int): Bitmap {
        val maxDim = maxOf(bitmap.width, bitmap.height)
        val targetMax = maxOf(maxW, maxH)
        if (maxDim > targetMax) {
            val scale = targetMax.toFloat() / maxDim
            val targetW = (bitmap.width * scale).toInt().coerceAtLeast(1)
            val targetH = (bitmap.height * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
            if (scaled !== bitmap) {
                bitmap.recycle()
            }
            return scaled
        }
        return bitmap
    }
}

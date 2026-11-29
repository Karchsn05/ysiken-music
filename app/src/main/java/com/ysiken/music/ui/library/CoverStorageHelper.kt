package com.ysiken.music.ui.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * FAZ 3 — playlist özel kapak depolama yardımcısı.
 *
 * Photo Picker'ın döndürdüğü `content://` URI'si GEÇİCİDİR (izin süreçle
 * sınırlıdır); bu yardımcı görseli uygulamanın kalıcı alanına WebP olarak
 * kopyalar ve DB'ye yalnız DOSYA YOLU yazılır (URI asla Room'a girmez).
 *
 * Sözleşme:
 *  - [transform] null ise: eski davranış — görsel EXIF-düzeltmeli olarak
 *    çözülür, merkezden KAREYE kırpılır ve en fazla 512x512'ye küçültülür
 *    (küçük görseller büyütülmez).
 *  - [transform] doluysa: C-AJAN / B3 kırpma editöründen gelen dönüşüm
 *    (90° artımlı rotasyon + pan/pinch kare bölge) uygulanır ve nihai
 *    512x512 WebP (%85) üretilir.
 *  - çıktı: `filesDir/playlist_covers/cover_<playlistId>_<zaman>.webp`;
 *  - EXIF yönü: tüm API'lerde BitmapFactory + ExifInterface (integer EXIF
 *    kodları, exifinterface dependency sabitine bağımlı değil; minSdk 26).
 *  - yeni dosya BAŞARIYLA yazıldıktan SONRA eski dosya (oldPath) temizlenir —
 *    kayıt başarısızsa eski kapak yerinde kalır (silme hatası fırlatmaz);
 *  - tüm IO [Dispatchers.IO] üzerinde; iki-geçişli [inSampleSize] ile OOM'a
 *    karşı; başarısızlıkta `null` döner.
 */
object CoverStorageHelper {

    private const val DIR_NAME = "playlist_covers"
    private const val MAX_SIZE = 512
    private const val QUALITY = 85
    private const val PREVIEW_EDGE = 768

    /**
     * [contentUri] görselini kalıcı kapak dosyasına kopyalar.
     *
     * @param oldPath aynı playlistin ÖNCEKİ özel kapak yolu (varsa) — yeni dosya
     *                yazıldıktan sonra silinir.
     * @param transform C-AJAN / B3 editöründen gelen kırpma dönüşümü (null =
     *                  eski merkez-kırpma davranışı).
     * @return kaydedilen dosyanın mutlak yolu; başarısızlıkta `null`.
     */
    suspend fun saveCover(
        context: Context,
        playlistId: Long,
        contentUri: Uri,
        oldPath: String? = null,
        transform: CoverTransform? = null,
    ): String? = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = decodeBounds(context, contentUri) ?: return@runCatching null
            val sample = when {
                transform == null -> sampleSizeFor(bounds.first, bounds.second, MAX_SIZE)
                else -> sampleSizeFor(bounds.first, bounds.second, finalTargetEdge(transform!!))
            }
            val bitmap = decodeExifBitmap(context, contentUri, sample) ?: return@runCatching null
            val output = when {
                transform == null -> centerCropToSquare(bitmap, MAX_SIZE)
                else -> finalizeCrop(bitmap, transform!!)
            }

            val dir = File(context.filesDir, DIR_NAME).apply {
                if (!exists() && !mkdirs()) return@runCatching null
            }
            val target = File.createTempFile(
                "cover_${playlistId}_${System.currentTimeMillis()}_",
                ".webp",
                dir,
            )
            val saved = try {
                target.outputStream().use { out -> output.compress(webpFormat(), QUALITY, out) }
            } catch (error: Throwable) {
                target.delete()
                throw error
            }
            if (!saved || target.length() == 0L) {
                target.delete()
                return@runCatching null
            }

            // Eski dosya YALNIZ yeni kayıt başarılıysa ve farklı bir yolu işaret
            // ediyorsa silinir; hata yutulur (kapak zaten değişti).
            if (!oldPath.isNullOrBlank() && oldPath != target.absolutePath) {
                runCatching { File(oldPath).delete() }
            }
            target.absolutePath
        }.getOrNull()
    }

    /** Kapak dosyasını diskten siler (boş yol / silinemezse sessiz döner). */
    suspend fun deleteCover(path: String?): Unit = withContext(Dispatchers.IO) {
        if (!path.isNullOrBlank()) runCatching { File(path).delete() }
        Unit
    }

    // ─── Yardımcılar ────────────────────────────────────────────────────────

    /** [contentUri] görselinin yalnız boyut sınırlarını döker (piksel ayırması YOK). */
    internal fun decodeBounds(context: Context, contentUri: Uri): Pair<Int, Int>? =
        runCatching {
            context.contentResolver.openInputStream(contentUri)?.use { stream ->
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(stream, null, options)
                options.outWidth to options.outHeight
            }
        }.getOrNull()?.takeIf { it.first > 0 && it.second > 0 }

    /** EXIF-bilgili iki-geçişli çözme: tüm API'lerde BitmapFactory + ExifInterface. */
    internal fun decodeExifBitmap(context: Context, contentUri: Uri, sampleSize: Int): Bitmap? {
        var bitmap: Bitmap? = null
        context.contentResolver.openInputStream(contentUri)?.use { stream ->
            bitmap = BitmapFactory.decodeStream(
                stream, null, BitmapFactory.Options().apply { inSampleSize = sampleSize },
            )
        } ?: return null
        val decoded = bitmap!!
        val matrix = Matrix()
        context.contentResolver.openInputStream(contentUri)?.use { stream ->
            ExifInterface(stream).let { exif ->
                // EXIF orientation sayısal kodları (dependency sabitine bağımlı değil):
                // 1=NORMAL 2=FLIP_H 3=ROTATE_180 4=FLIP_V 5=TRANSPOSE
                // 6=ROTATE_90 7=TRANSVERSE 8=ROTATE_270
                when (exif.getAttributeInt("Orientation", 1)) {
                    2 -> matrix.postScale(-1f, 1f)       // FLIP_H
                    3 -> matrix.postRotate(180f)         // ROTATE_180
                    4 -> matrix.postScale(1f, -1f)       // FLIP_V
                    5 -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }   // TRANSPOSE
                    6 -> matrix.postRotate(90f)          // ROTATE_90
                    7 -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }  // TRANSVERSE
                    8 -> matrix.postRotate(270f)         // ROTATE_270
                    else -> Unit
                }
            }
        }
        return if (matrix.isIdentity) decoded else {
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also { rotated ->
                if (rotated != decoded) decoded.recycle()
            }
        }
    }

    /**
     * Nihai decode hedefi: seçilen kare bölgenin 512x512'ye sarmalanması için
     * gereken en kısa kenar (2'nin kuvveti adımlı çözmeyle [PREVIEW_EDGE] ile
     * sınırlı => OOM'a karşı).
     */
    private fun finalTargetEdge(transform: CoverTransform): Int {
        // bölge piksel kenarı = 2 * hs * min(Wf, Hf) >= 512  =>  min(Wf,Hf) >= 512 / (2 * hs)
        return (512.0 / (2.0 * transform.hs)).coerceIn(512.0, 2048.0).toInt()
    }

    /**
     * Kullanıcı dönüşümünü nihai dosyaya bakar: EXIF-düzeltmeli [source]'u döndür,
     * kare bölgeyi kes, 512x512'ye ölçekle (büyütme yok).
     */
    internal fun finalizeCrop(source: Bitmap, transform: CoverTransform): Bitmap {
        val degrees = normalizeRotation(transform.rotation)
        val rotated = if (degrees == 0) source else {
            Matrix().apply { postRotate(degrees.toFloat(), source.width / 2f, source.height / 2f) }.let { matrix ->
                Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
            }
        }
        // toPixelRect döndürülmüş-uzay boyutları üzerinden hesaplar; source hâlâ
        // döndürülmemiş olduğu için source boyutları doğrudan geçilir ve clamped
        // rect zaten rotated sınırları içinde tutulur.
        val rect = transform.toPixelRect(source.width, source.height)
            .clampSquareInside(rotated.width, rotated.height)
        val cropped = Bitmap.createBitmap(
            rotated,
            rect.left.toInt(),
            rect.top.toInt(),
            rect.width.toInt(),
            rect.height.toInt(),
        )
        return Bitmap.createScaledBitmap(cropped, MAX_SIZE, MAX_SIZE, true)
    }

    /**
     * Editör ön-izlemesi için çözme: [PREVIEW_EDGE]'a indirgenmiş, EXIF-düzeltmeli
     * bitmap. Editörde gösterilir; nihai kesim saveCover(transform) içinde
     * yeniden decode edilir.
     */
    internal fun decodePreviewBitmap(context: Context, contentUri: Uri): Bitmap? {
        val bounds = decodeBounds(context, contentUri) ?: return null
        val sample = sampleSizeFor(bounds.first, bounds.second, PREVIEW_EDGE)
        return decodeExifBitmap(context, contentUri, sample)
    }

    /** Merkez-kare kırpma + gerekiyorsa [maxSize]'a küçültme (büyütme YOK). */
    internal fun centerCropToSquare(source: Bitmap, maxSize: Int): Bitmap {
        val edge = minOf(source.width, source.height)
        val left = (source.width - edge) / 2
        val top = (source.height - edge) / 2
        val cropped = if (left == 0 && top == 0 && edge == source.width && edge == source.height) {
            source
        } else {
            Bitmap.createBitmap(source, left, top, edge, edge)
        }
        val targetEdge = minOf(edge, maxSize)
        return if (targetEdge == edge) {
            cropped
        } else {
            Bitmap.createScaledBitmap(cropped, targetEdge, targetEdge, true)
        }
    }

    /** 2'nin kuvveti örnekleme: çözülen en kısa kenar hedefin ALTINA düşmeden küçültür. */
    internal fun sampleSizeFor(width: Int, height: Int, target: Int): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        var shortest = minOf(width, height)
        while (shortest / 2 >= target) {
            sample *= 2
            shortest /= 2
        }
        return sample
    }

    /** API 30+ kayıplı WebP sabiti; altında (minSdk 26) eski WEBP (kayıplı). */
    @Suppress("DEPRECATION")
    private fun webpFormat(): Bitmap.CompressFormat =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.WEBP
        }
}

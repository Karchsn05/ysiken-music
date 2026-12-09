package com.ysiken.music.data.updater

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * GitHub Release APK dosyasını OkHttp üzerinden `filesDir/updates/`
 * dizinine atomik `.part` dosyasıyla indirir.
 */
@Singleton
class UpdateApkDownloader internal constructor(
    private val client: OkHttpClient,
    private val backoffMillis: (Int) -> Long = DEFAULT_BACKOFF_MILLIS,
    private val maxBytes: Long = MAX_APK_BYTES,
    private val maxRetries: Int = DEFAULT_MAX_RETRIES,
    private val allowCleartextHttp: Boolean = false,
) {

    @Inject
    constructor() : this(
        client = defaultClient(),
        backoffMillis = DEFAULT_BACKOFF_MILLIS,
        maxBytes = MAX_APK_BYTES,
        maxRetries = DEFAULT_MAX_RETRIES,
        allowCleartextHttp = false,
    )

    suspend fun download(
        context: Context,
        downloadUrl: String,
        fileName: String,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()

        val parsedUrl = downloadUrl.trim().toHttpUrlOrNull()
            ?: throw NonRetryableDownloadException("Geçersiz indirme URL'si")
        if (!allowCleartextHttp && !parsedUrl.isHttps) {
            throw NonRetryableDownloadException("Güvenli olmayan (HTTP) indirme URL'si reddedildi")
        }

        val dir = updatesDir(context)
        val canonicalDir = dir.canonicalFile
        val safeName = sanitizeApkFileName(fileName)
        val targetFile = File(canonicalDir, safeName)
        val partFile = File(canonicalDir, "$safeName.part")

        if (targetFile.canonicalFile.parentFile != canonicalDir ||
            partFile.canonicalFile.parentFile != canonicalDir
        ) {
            throw SecurityException("Güncelleme dosya yolu izin verilen dizinin dışında")
        }

        purgeUpdateArtifacts(canonicalDir)

        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            runCatching { if (partFile.exists()) partFile.delete() }

            try {
                return@withContext downloadSingleAttempt(
                    url = parsedUrl,
                    partFile = partFile,
                    targetFile = targetFile,
                    onProgress = onProgress,
                )
            } catch (e: CancellationException) {
                runCatching { if (partFile.exists()) partFile.delete() }
                throw e
            } catch (e: NonRetryableDownloadException) {
                runCatching { if (partFile.exists()) partFile.delete() }
                throw e
            } catch (e: SecurityException) {
                runCatching { if (partFile.exists()) partFile.delete() }
                throw e
            } catch (e: IOException) {
                runCatching { if (partFile.exists()) partFile.delete() }
                currentCoroutineContext().ensureActive()
                if (attempt >= maxRetries) {
                    throw e
                }
                attempt += 1
                val waitMs = backoffMillis(attempt).coerceAtLeast(0L)
                if (waitMs > 0L) {
                    delay(waitMs)
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("Ulaşılamaz durum")
    }

    private suspend fun downloadSingleAttempt(
        url: HttpUrl,
        partFile: File,
        targetFile: File,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit,
    ): File {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "YsikenMusic-Android")
            .build()

        val call = client.newCall(request)
        val cancelRegistration = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                call.cancel()
            }
        }

        var promoted = false
        try {
            call.execute().use { response ->
                currentCoroutineContext().ensureActive()

                when {
                    response.code in 500..599 -> {
                        throw IOException("Sunucu hatası: HTTP ${response.code}")
                    }
                    response.code in 300..399 -> {
                        throw NonRetryableDownloadException(
                            "Güvenli olmayan veya engellenmiş yönlendirme: HTTP ${response.code}",
                        )
                    }
                    !response.isSuccessful -> {
                        throw NonRetryableDownloadException("İndirme başarısız: HTTP ${response.code}")
                    }
                }

                val body = response.body ?: throw IOException("Boş yanıt gövdesi")
                val contentLength = body.contentLength()
                if (contentLength == 0L) {
                    throw NonRetryableDownloadException("İndirilen APK dosyası boş (0 bayt)")
                }
                if (contentLength > maxBytes) {
                    throw NonRetryableDownloadException(
                        "APK boyutu izin verilen sınırı aşıyor ($contentLength > $maxBytes)",
                    )
                }

                var bytesRead = 0L
                val buffer = ByteArray(BUFFER_SIZE_BYTES)
                onProgress(0L, contentLength)

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue

                            bytesRead += read
                            if (bytesRead > maxBytes) {
                                throw NonRetryableDownloadException(
                                    "APK boyutu akış sırasında sınırı aşıyor ($bytesRead > $maxBytes)",
                                )
                            }
                            output.write(buffer, 0, read)
                            onProgress(bytesRead, contentLength)
                        }
                        output.flush()
                    }
                }

                currentCoroutineContext().ensureActive()
                if (bytesRead == 0L) {
                    throw NonRetryableDownloadException("İndirilen APK dosyası boş (0 bayt)")
                }
                if (contentLength > 0L && bytesRead != contentLength) {
                    throw IOException("İndirme yarıda kesildi ($bytesRead / $contentLength bayt)")
                }

                if (targetFile.exists() && !targetFile.delete()) {
                    throw NonRetryableDownloadException("Mevcut güncelleme dosyası silinemedi")
                }
                if (!partFile.renameTo(targetFile)) {
                    throw NonRetryableDownloadException("İndirilen APK dosyası hedef konuma taşınamadı")
                }
                promoted = true
                return targetFile
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            cancelRegistration?.dispose()
            if (!promoted) {
                runCatching { if (partFile.exists()) partFile.delete() }
            }
        }
    }

    private fun purgeUpdateArtifacts(dir: File) {
        val entries = dir.listFiles() ?: return
        for (entry in entries) {
            if (entry.isFile && (entry.name.endsWith(".part", ignoreCase = true) ||
                    entry.name.endsWith(".apk", ignoreCase = true))
            ) {
                runCatching { entry.delete() }
            }
        }
    }

    internal class NonRetryableDownloadException(message: String) : IOException(message)

    companion object {
        const val MAX_APK_BYTES: Long = 200L * 1024 * 1024
        const val DEFAULT_MAX_RETRIES: Int = 2
        const val DEFAULT_APK_FILE_NAME: String = "ysiken-update.apk"
        internal const val UPDATES_DIR_NAME: String = "updates"
        private const val BUFFER_SIZE_BYTES: Int = 64 * 1024

        internal val DEFAULT_BACKOFF_MILLIS: (Int) -> Long = { retryAttempt ->
            1_000L * (1L shl (retryAttempt - 1).coerceAtLeast(0))
        }

        fun updatesDir(context: Context): File =
            File(context.filesDir, UPDATES_DIR_NAME).apply { mkdirs() }

        internal fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()
    }
}

internal fun sanitizeApkFileName(rawName: String): String {
    val base = rawName
        .trim()
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .trim()
    val replaced = base.replace(Regex("[^A-Za-z0-9._-]"), "_")
    val noLeadingDots = replaced.dropWhile { it == '.' }
    if (noLeadingDots.isBlank() || noLeadingDots == "." || noLeadingDots == "..") {
        return UpdateApkDownloader.DEFAULT_APK_FILE_NAME
    }
    if (replaced.startsWith(".") && noLeadingDots.equals("apk", ignoreCase = true)) {
        return UpdateApkDownloader.DEFAULT_APK_FILE_NAME
    }
    val ensured = if (noLeadingDots.endsWith(".apk", ignoreCase = true)) {
        noLeadingDots
    } else {
        "$noLeadingDots.apk"
    }
    val stem = ensured.dropLast(4).dropWhile { it == '.' }
    if (stem.isBlank()) {
        return UpdateApkDownloader.DEFAULT_APK_FILE_NAME
    }
    return ensured
}

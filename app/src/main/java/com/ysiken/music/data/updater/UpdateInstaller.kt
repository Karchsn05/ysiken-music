package com.ysiken.music.data.updater

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.security.MessageDigest

/**
 * İndirilen güncelleme APK'sını kurulum ekranına taşır.
 *
 * O1 sertleştirmesi: APK uygulamaya özel dizine iner; kurulumdan önce
 * SHA-256 özeti ve imza sertifikası yüklü uygulamayla karşılaştırılır.
 * Doğrulama başarısızsa dosya silinir ve kurulum açılmaz.
 */
internal object UpdateInstaller {

    private const val PREFS = "update_download"
    private const val KEY_PENDING_ID = "pending_download_id"
    private const val KEY_EXPECTED_SHA256 = "pending_expected_sha256"
    private const val TAG = "UpdateInstaller"

    /**
     * v1.0.3 geçiş anahtarı. Eski debug anahtarıyla imzalı v1.0.2'den
     * veri kaybetmeden güncellenebilmek için v1.0.3 APK'sı v3 lineage ile
     * bu yeni sertifikayı taşır. Release build bu parmak izini pinler.
     */
    private const val EXPECTED_RELEASE_CERT_SHA256 =
        "f32e0110eba2ad98025764f4a17906896941aac25cc324d6ae84f3384b0d3b65"

    fun rememberPendingDownload(
        context: Context,
        downloadId: Long,
        expectedSha256: String? = null,
    ) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_PENDING_ID, downloadId)
            .putString(KEY_EXPECTED_SHA256, expectedSha256.orEmpty())
            .apply()
    }

    fun clearPendingDownload(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_PENDING_ID)
            .remove(KEY_EXPECTED_SHA256)
            .apply()
    }

    fun pendingDownloadId(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_PENDING_ID, -1L)

    private fun expectedSha256(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_EXPECTED_SHA256, "").orEmpty()

    /**
     * "Bilinmeyen kaynaklardan yükleme" izni yoksa sistem ayarını açar.
     * @return true = izin zaten var, kurulum akışına devam edilebilir.
     */
    fun ensureInstallPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        if (context.packageManager.canRequestPackageInstalls()) return true

        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
        return false
    }

    /**
     * İndirme tamamlandıysa APK'yı doğrular, content:// URI'sini üretip
     * kurulum ekranını açar. @return true = kurulum ekranı açıldı.
     */
    fun launchInstallIfReady(context: Context, downloadId: Long): Boolean {
        if (downloadId <= 0L) return false

        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return false
        val downloaded = runCatching {
            dm.query(DownloadManager.Query().setFilterById(downloadId)).use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val localUri = cursor.getString(
                    cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI),
                )
                status to localUri
            }
        }.getOrNull()
        if (downloaded?.first != DownloadManager.STATUS_SUCCESSFUL) return false

        val file = downloaded.second
            ?.let { runCatching { File(Uri.parse(it).path.orEmpty()) }.getOrNull() }
            ?.takeIf { it.isFile && it.length() > 0L }
            ?: return fail(context, "APK dosyası bulunamadı")

        val expected = expectedSha256(context)
        if (expected.isBlank()) return fail(context, "SHA-256 özeti yok", file)
        if (!sha256Matches(file, expected)) return fail(context, "SHA-256 uyuşmuyor", file)
        if (!signatureMatches(context, file)) return fail(context, "İmza sertifikası uyuşmuyor", file)

        val contentUri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        }.getOrNull() ?: return fail(context, "FileProvider URI üretilemedi", file)

        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return runCatching {
            context.startActivity(installIntent)
            clearPendingDownload(context)
            true
        }.getOrDefault(false)
    }

    private fun fail(context: Context, reason: String, file: File? = null): Boolean {
        Log.e(TAG, "Güncelleme reddedildi: $reason")
        file?.let { runCatching { it.delete() } }
        clearPendingDownload(context)
        return false
    }

    internal fun sha256Matches(file: File, expected: String): Boolean {
        val normalized = expected
            .removePrefix("sha256:")
            .removePrefix("SHA256:")
            .trim()
            .lowercase()
        if (!normalized.matches(Regex("[0-9a-f]{64}"))) return false
        val actual = runCatching {
            MessageDigest.getInstance("SHA-256").apply {
                file.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        update(buffer, 0, read)
                    }
                }
            }.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull() ?: return false
        return MessageDigest.isEqual(actual.toByteArray(), normalized.toByteArray())
    }

    @Suppress("DEPRECATION")
    private fun signatureMatches(context: Context, apkFile: File): Boolean {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = pm.getPackageArchiveInfo(apkFile.absolutePath, flags) ?: return false
        val installed = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull()
            ?: return false

        fun signatures(info: android.content.pm.PackageInfo): Set<String> {
            val certs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.signingInfo?.apkContentsSigners
            } else {
                info.signatures
            } ?: return emptySet()
            return certs.map { signature ->
                MessageDigest.getInstance("SHA-256")
                    .digest(signature.toByteArray())
                    .joinToString("") { "%02x".format(it) }
            }.toSet()
        }

        val apkSigs = signatures(archive)
        val installedSigs = signatures(installed)
        if (apkSigs.isEmpty() || installedSigs.isEmpty()) return false
        if (com.ysiken.music.BuildConfig.DEBUG) return apkSigs == installedSigs

        // Release: yeni anahtar pinli. Kurulu eski debug imzası, APK'nın
        // v3 signingCertificateHistory'sinde varsa bu geçerli bir key
        // rotation'dır (v1.0.2 → v1.0.3 veri kaybı olmadan güncelleme).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = archive.signingInfo ?: return false
            val current = signingInfo.apkContentsSigners.map { signatureHash(it) }.toSet()
            if (current != setOf(EXPECTED_RELEASE_CERT_SHA256)) return false
            if (installedSigs == current) return true
            val history = signingInfo.signingCertificateHistory
                ?.map { signatureHash(it) }
                ?.toSet()
                .orEmpty()
            return installedSigs.all { it in history }
        }

        // API 26-27: v2 imzası eski anahtarla atılır; birebir eşleşme.
        return apkSigs == installedSigs
    }

    private fun signatureHash(signature: android.content.pm.Signature): String =
        MessageDigest.getInstance("SHA-256")
            .digest(signature.toByteArray())
            .joinToString("") { "%02x".format(it) }
}

/**
 * DownloadManager tamamlanma yayınını alır; bizim başlattığımız indirme ise
 * kurulum ekranını otomatik açar. Sistem yayını olduğu için manifest'e
 * `exported="false"` ile kaydedilir (sistem yine teslim eder).
 */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val downloadId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (downloadId != UpdateInstaller.pendingDownloadId(context)) return
        UpdateInstaller.launchInstallIfReady(context, downloadId)
    }
}

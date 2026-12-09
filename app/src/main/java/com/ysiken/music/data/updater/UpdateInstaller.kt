package com.ysiken.music.data.updater

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.ysiken.music.BuildConfig
import java.io.File
import java.security.MessageDigest

/**
 * [UpdateInstaller.installApk] sonucu.
 */
sealed interface InstallResult {
    data object Launched : InstallResult
    data class PermissionRequired(val apkFile: File) : InstallResult
    data class VerificationFailed(val reason: String) : InstallResult
    data class LaunchFailed(val reason: String) : InstallResult
}

internal data class ArchiveSignatures(
    val apkCurrentCerts: Set<String>,
    val apkHistoryCerts: Set<String>,
    val installedCerts: Set<String>,
)

/**
 * İndirilen güncelleme APK'sını kurulum ekranına taşır.
 *
 * O1 / WP-02 sertleştirmesi: APK yalnız uygulamaya özel `filesDir/updates/`
 * dizininden doğrulanır; kurulumdan önce SHA-256 özeti ve imza sertifikası
 * yüklü uygulamayla karşılaştırılır. Doğrulama başarısızsa dosya silinir;
 * kurulum izni eksikse doğrulanmış APK korunur.
 */
internal object UpdateInstaller {

    private const val TAG = "UpdateInstaller"

    /**
     * v1.0.3 geçiş anahtarı. Eski debug anahtarıyla imzalı v1.0.2'den
     * veri kaybetmeden güncellenebilmek için v1.0.3 APK'sı v3 lineage ile
     * bu yeni sertifikayı taşır. Release build bu parmak izini pinler.
     */
    internal const val EXPECTED_RELEASE_CERT_SHA256 =
        "f32e0110eba2ad98025764f4a17906896941aac25cc324d6ae84f3384b0d3b65"

    fun canInstallPackages(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()

    fun installPermissionSettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * "Bilinmeyen kaynaklardan yükleme" izni yoksa sistem ayarını açar.
     * @return true = izin zaten var, kurulum akışına devam edilebilir.
     */
    fun ensureInstallPermission(context: Context): Boolean {
        if (canInstallPackages(context)) return true
        val primary = installPermissionSettingsIntent(context)
        val launched = runCatching {
            context.startActivity(primary)
            true
        }.getOrDefault(false)
        if (!launched) {
            val fallback = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(fallback) }
        }
        return false
    }

    fun installApk(
        context: Context,
        apkFile: File,
        expectedSha256: String?,
    ): InstallResult = installApk(
        context = context,
        apkFile = apkFile,
        expectedSha256 = expectedSha256,
        canInstall = ::canInstallPackages,
        inspectArchive = ::extractArchiveSignatures,
        uriForFile = { ctx, file ->
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.updates", file)
        },
        launchIntent = { ctx, intent -> ctx.startActivity(intent) },
    )

    internal fun installApk(
        context: Context,
        apkFile: File,
        expectedSha256: String?,
        canInstall: (Context) -> Boolean,
        inspectArchive: (Context, File) -> ArchiveSignatures? = ::extractArchiveSignatures,
        uriForFile: (Context, File) -> Uri = { ctx, file ->
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.updates", file)
        },
        launchIntent: (Context, Intent) -> Unit = { ctx, intent -> ctx.startActivity(intent) },
    ): InstallResult {
        val updatesDir = UpdateApkDownloader.updatesDir(context).canonicalFile
        val canonicalApk = runCatching { apkFile.canonicalFile }.getOrNull()
        if (canonicalApk == null || canonicalApk.parentFile != updatesDir) {
            Log.e(TAG, "Güncelleme reddedildi: APK dosyası izin verilen dizinin dışında")
            return InstallResult.LaunchFailed("APK dosyası izin verilen dizinin dışında")
        }
        if (!canonicalApk.isFile || canonicalApk.length() <= 0L) {
            Log.e(TAG, "Güncelleme reddedildi: APK dosyası bulunamadı veya boş")
            return InstallResult.LaunchFailed("APK dosyası bulunamadı")
        }

        if (expectedSha256.isNullOrBlank()) {
            return failVerification(canonicalApk, "SHA-256 özeti yok")
        }
        if (!sha256Matches(canonicalApk, expectedSha256)) {
            return failVerification(canonicalApk, "SHA-256 uyuşmuyor")
        }

        val archiveSignatures = inspectArchive(context, canonicalApk)
            ?: return failVerification(canonicalApk, "APK imza bilgisi okunamadı")
        val sigOk = verifySigningCertificates(
            apkCurrentCerts = archiveSignatures.apkCurrentCerts,
            apkHistoryCerts = archiveSignatures.apkHistoryCerts,
            installedCerts = archiveSignatures.installedCerts,
            isDebugBuild = BuildConfig.DEBUG,
            sdkInt = Build.VERSION.SDK_INT,
        )
        if (!sigOk) {
            return failVerification(canonicalApk, "İmza sertifikası uyuşmuyor")
        }

        // Kritik: Kurulum izni yoksa doğrulanmış APK'yı SİLME!
        if (!canInstall(context)) {
            val primary = installPermissionSettingsIntent(context)
            val primaryLaunched = runCatching {
                launchIntent(context, primary)
                true
            }.getOrDefault(false)
            if (!primaryLaunched) {
                val fallback = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { launchIntent(context, fallback) }
            }
            return InstallResult.PermissionRequired(canonicalApk)
        }

        val contentUri = runCatching {
            uriForFile(context, canonicalApk)
        }.getOrElse { error ->
            Log.e(TAG, "FileProvider URI üretilemedi", error)
            return InstallResult.LaunchFailed(error.localizedMessage ?: "FileProvider URI üretilemedi")
        }

        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return runCatching {
            launchIntent(context, installIntent)
            InstallResult.Launched
        }.getOrElse { error ->
            Log.e(TAG, "Kurulum ekranı açılamadı", error)
            InstallResult.LaunchFailed(error.localizedMessage ?: "Kurulum ekranı açılamadı")
        }
    }

    private fun failVerification(file: File, reason: String): InstallResult.VerificationFailed {
        Log.e(TAG, "Güncelleme doğrulaması reddedildi: $reason")
        runCatching { file.delete() }
        return InstallResult.VerificationFailed(reason)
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

    internal fun verifySigningCertificates(
        apkCurrentCerts: Set<String>,
        apkHistoryCerts: Set<String>,
        installedCerts: Set<String>,
        isDebugBuild: Boolean,
        sdkInt: Int,
        expectedReleaseCertSha256: String = EXPECTED_RELEASE_CERT_SHA256,
    ): Boolean {
        val normalizedApkCurrent = apkCurrentCerts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val normalizedInstalled = installedCerts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val normalizedHistory = apkHistoryCerts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

        if (normalizedApkCurrent.isEmpty() || normalizedInstalled.isEmpty()) return false
        if (isDebugBuild) return normalizedApkCurrent == normalizedInstalled

        // Release: yeni anahtar pinli. Kurulu eski debug imzası, APK'nın
        // v3 signingCertificateHistory'sinde varsa bu geçerli bir key
        // rotation'dır (v1.0.2 → v1.0.4 veri kaybı olmadan güncelleme).
        if (sdkInt >= Build.VERSION_CODES.P) {
            val expectedPin = expectedReleaseCertSha256.trim().lowercase()
            if (expectedPin.isEmpty() || normalizedApkCurrent != setOf(expectedPin)) return false
            if (normalizedInstalled == normalizedApkCurrent) return true
            if (normalizedHistory.isEmpty()) return false
            return normalizedInstalled.all { it in normalizedHistory }
        }

        // API 26-27: v2 imzası eski anahtarla atılır; birebir eşleşme.
        return normalizedApkCurrent == normalizedInstalled
    }

    @Suppress("DEPRECATION")
    internal fun extractArchiveSignatures(context: Context, apkFile: File): ArchiveSignatures? {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = pm.getPackageArchiveInfo(apkFile.absolutePath, flags) ?: return null
        val installed = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull()
            ?: return null

        fun currentSigners(info: PackageInfo): Set<String> {
            val certs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.signingInfo?.apkContentsSigners
            } else {
                info.signatures
            } ?: return emptySet()
            return certs.map { signatureHash(it) }.toSet()
        }

        val apkCurrent = currentSigners(archive)
        val installedCurrent = currentSigners(installed)
        val apkHistory = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archive.signingInfo?.signingCertificateHistory
                ?.map { signatureHash(it) }
                ?.toSet()
                .orEmpty()
        } else {
            emptySet()
        }

        return ArchiveSignatures(
            apkCurrentCerts = apkCurrent,
            apkHistoryCerts = apkHistory,
            installedCerts = installedCurrent,
        )
    }

    private fun signatureHash(signature: Signature): String =
        MessageDigest.getInstance("SHA-256")
            .digest(signature.toByteArray())
            .joinToString("") { "%02x".format(it) }
}

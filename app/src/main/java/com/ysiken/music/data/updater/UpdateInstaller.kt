package com.ysiken.music.data.updater

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

/**
 * İndirilen güncelleme APK'sını kurulum ekranına taşır.
 *
 * Android, normal (play dışı) uygulamalarda **sessiz kuruluma izin vermez**;
 * kurulum onayı sistemin kendi ekranında verilir. Bu yardımcı, indirme
 * bittiğinde kurulum ekranını otomatik açar — kullanıcı yalnız "Kur"a basar.
 */
internal object UpdateInstaller {

    private const val PREFS = "update_download"
    private const val KEY_PENDING_ID = "pending_download_id"

    fun rememberPendingDownload(context: Context, downloadId: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_PENDING_ID, downloadId)
            .apply()
    }

    fun clearPendingDownload(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_PENDING_ID)
            .apply()
    }

    fun pendingDownloadId(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_PENDING_ID, -1L)

    /**
     * Aynı adlı eski APK'yı public Downloads'tan siler; aksi halde
     * DownloadManager `ERROR_FILE_ALREADY_EXISTS` ile indirmeyi reddeder.
     */
    fun removeExistingPublicDownload(context: Context, fileName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
            context.contentResolver.delete(
                collection,
                "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME}=?",
                arrayOf(fileName),
            )
        } else {
            @Suppress("DEPRECATION")
            val dir = android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOWNLOADS,
            )
            File(dir, fileName).delete()
        }
    }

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
     * İndirme tamamlandıysa APK'nın content:// URI'sini üretip kurulum
     * ekranını açar. @return true = kurulum ekranı açıldı.
     */
    fun launchInstallIfReady(context: Context, downloadId: Long): Boolean {
        if (downloadId <= 0L) return false

        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return false
        val status = runCatching {
            dm.query(DownloadManager.Query().setFilterById(downloadId)).use { cursor ->
                if (!cursor.moveToFirst()) return@use -1
                cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            }
        }.getOrDefault(-1)
        if (status != DownloadManager.STATUS_SUCCESSFUL) return false

        // Public Downloads indirmeleri için DownloadManager kendi content://
        // URI'sini verir; app-private eski indirmeler için FileProvider'a düşülür.
        val contentUri: Uri = runCatching { dm.getUriForDownloadedFile(downloadId) }.getOrNull()
            ?: run {
                val localUri = runCatching {
                    dm.query(DownloadManager.Query().setFilterById(downloadId)).use { cursor ->
                        if (!cursor.moveToFirst()) return@use null
                        cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
                    }
                }.getOrNull() ?: return false
                val file = runCatching { File(Uri.parse(localUri).path.orEmpty()) }.getOrNull()
                    ?: return false
                if (!file.isFile) return false
                runCatching {
                    FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
                }.getOrNull() ?: return false
            }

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

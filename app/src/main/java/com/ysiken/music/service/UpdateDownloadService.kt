package com.ysiken.music.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.ysiken.music.MainActivity
import com.ysiken.music.R
import com.ysiken.music.data.updater.InstallResult
import com.ysiken.music.data.updater.UpdateApkDownloader
import com.ysiken.music.data.updater.UpdateDownloadState
import com.ysiken.music.data.updater.UpdateInstaller
import com.ysiken.music.data.updater.UpdateRepository
import com.ysiken.music.data.updater.createReleaseIntent
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import kotlin.math.abs

/**
 * Uygulama içi APK güncellemesini foreground `dataSync` servisi olarak indirir,
 * SHA-256 + imza doğrulamasından sonra kurulumu başlatır ve iptal / zaman aşımı
 * (`onTimeout`) durumlarında `.part` artıklarını temizler.
 */
@AndroidEntryPoint
class UpdateDownloadService : Service() {

    @Inject lateinit var downloader: UpdateApkDownloader
    @Inject lateinit var updateRepository: UpdateRepository

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var activeJob: Job? = null
    private var activeGeneration: Long = 0L
    private var activeReleaseUrl: String? = null

    private var lastProgressPercent: Int = -1
    private var lastProgressUpdateMs: Long = 0L
    private var lastIndeterminate: Boolean? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android 12–17 FGS sözleşmesi: POST_NOTIFICATIONS durumundan bağımsız olarak
        // IO/early-return öncesi hemen startForeground çağrılmalıdır.
        val releaseUrl = intent?.getStringExtra(EXTRA_RELEASE_URL)?.takeIf { it.isNotBlank() }
        if (!startForegroundCompat(buildProgressNotification(percent = 0, indeterminate = true))) {
            if (::updateRepository.isInitialized) {
                updateRepository.updateDownloadState(
                    UpdateDownloadState.Failed(
                        message = getString(R.string.update_download_failed_start),
                        releaseUrl = releaseUrl,
                    ),
                )
            }
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val action = intent?.action
        if (action == ACTION_CANCEL) {
            handleCancel(startId)
            return START_NOT_STICKY
        }

        val downloadUrl = intent?.getStringExtra(EXTRA_DOWNLOAD_URL).orEmpty()
        val fileName = intent?.getStringExtra(EXTRA_FILE_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: UpdateApkDownloader.DEFAULT_APK_FILE_NAME
        val expectedSha256 = intent?.getStringExtra(EXTRA_EXPECTED_SHA256)

        if (downloadUrl.isBlank()) {
            activeGeneration += 1L
            val previousJob = activeJob
            activeJob = null
            activeReleaseUrl = null
            previousJob?.cancel()
            purgePartFiles()
            if (::updateRepository.isInitialized) {
                updateRepository.updateDownloadState(
                    UpdateDownloadState.Failed(
                        message = getString(R.string.update_download_failed_invalid_url),
                        releaseUrl = releaseUrl,
                    ),
                )
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val generation = ++activeGeneration
        val previousJob = activeJob
        activeJob = null
        activeReleaseUrl = releaseUrl
        previousJob?.cancel()

        lastProgressPercent = -1
        lastProgressUpdateMs = 0L
        lastIndeterminate = null

        val job = serviceScope.launch {
            runDownloadAndInstall(
                generation = generation,
                startId = startId,
                downloadUrl = downloadUrl,
                fileName = fileName,
                expectedSha256 = expectedSha256,
                releaseUrl = releaseUrl,
            )
        }
        activeJob = job
        return START_NOT_STICKY
    }

    private suspend fun runDownloadAndInstall(
        generation: Long,
        startId: Int,
        downloadUrl: String,
        fileName: String,
        expectedSha256: String?,
        releaseUrl: String?,
    ) {
        try {
            updateRepository.updateDownloadState(
                UpdateDownloadState.Downloading(progressPercent = 0, bytesRead = 0L, totalBytes = -1L),
            )

            val apkFile = downloader.download(
                context = applicationContext,
                downloadUrl = downloadUrl,
                fileName = fileName,
            ) { bytesRead, totalBytes ->
                if (generation != activeGeneration) return@download
                val indeterminate = totalBytes <= 0L
                val percent = if (totalBytes > 0L) {
                    ((bytesRead * 100L) / totalBytes).toInt().coerceIn(0, 100)
                } else {
                    0
                }
                val now = SystemClock.elapsedRealtime()
                val firstUpdate = lastProgressPercent < 0
                val deltaMet = abs(percent - lastProgressPercent) >= PROGRESS_PERCENT_DELTA
                val intervalMet = now - lastProgressUpdateMs >= PROGRESS_NOTIFY_INTERVAL_MS
                val modeChanged = lastIndeterminate != indeterminate
                val finished = !indeterminate && percent == 100 && lastProgressPercent != 100

                if (firstUpdate || deltaMet || intervalMet || modeChanged || finished) {
                    lastProgressPercent = percent
                    lastProgressUpdateMs = now
                    lastIndeterminate = indeterminate
                    updateRepository.updateDownloadState(
                        UpdateDownloadState.Downloading(
                            progressPercent = percent,
                            bytesRead = bytesRead,
                            totalBytes = totalBytes,
                        ),
                    )
                    notifyProgress(percent = percent, indeterminate = indeterminate)
                }
            }

            if (generation != activeGeneration) return

            updateRepository.updateDownloadState(UpdateDownloadState.Verifying)
            notifyVerifying()

            val installResult = withContext(Dispatchers.IO) {
                updateRepository.installApk(apkFile, expectedSha256)
            }

            if (generation != activeGeneration) return

            handleInstallResult(installResult, apkFile, releaseUrl)
        } catch (ce: CancellationException) {
            if (generation == activeGeneration) {
                purgePartFiles()
                if (::updateRepository.isInitialized) {
                    updateRepository.updateDownloadState(UpdateDownloadState.Cancelled)
                }
            }
            throw ce
        } catch (t: Throwable) {
            if (generation == activeGeneration) {
                purgePartFiles()
                val message = t.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.update_download_failed_generic)
                if (::updateRepository.isInitialized) {
                    updateRepository.updateDownloadState(
                        UpdateDownloadState.Failed(message = message, releaseUrl = releaseUrl),
                    )
                }
                postFailureNotificationIfPermitted(message = message, releaseUrl = releaseUrl)
            }
        } finally {
            if (generation == activeGeneration) {
                activeJob = null
                activeReleaseUrl = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }
    }

    private fun handleInstallResult(result: InstallResult, apkFile: File, releaseUrl: String?) {
        when (result) {
            is InstallResult.Launched -> {
                updateRepository.updateDownloadState(UpdateDownloadState.ReadyToInstall(apkFile))
            }
            is InstallResult.PermissionRequired -> {
                val safeReleaseUrl = releaseUrl.orEmpty()
                updateRepository.updateDownloadState(
                    UpdateDownloadState.PermissionRequired(
                        apkFile = result.apkFile,
                        releaseUrl = safeReleaseUrl,
                    ),
                )
                postPermissionNotificationIfPermitted(safeReleaseUrl)
            }
            is InstallResult.VerificationFailed -> {
                updateRepository.updateDownloadState(
                    UpdateDownloadState.Failed(
                        message = result.reason,
                        releaseUrl = releaseUrl,
                    ),
                )
                postFailureNotificationIfPermitted(message = result.reason, releaseUrl = releaseUrl)
            }
            is InstallResult.LaunchFailed -> {
                updateRepository.updateDownloadState(
                    UpdateDownloadState.Failed(
                        message = result.reason,
                        releaseUrl = releaseUrl,
                    ),
                )
                postFailureNotificationIfPermitted(message = result.reason, releaseUrl = releaseUrl)
            }
        }
    }

    private fun handleCancel(startId: Int) {
        activeGeneration += 1L
        val jobToCancel = activeJob
        activeJob = null
        activeReleaseUrl = null
        jobToCancel?.cancel()
        purgePartFiles()
        if (::updateRepository.isInitialized) {
            updateRepository.updateDownloadState(UpdateDownloadState.Cancelled)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            super.onTimeout(startId, fgsType)
        }
        val releaseUrl = activeReleaseUrl
        activeGeneration += 1L
        val jobToCancel = activeJob
        activeJob = null
        activeReleaseUrl = null
        jobToCancel?.cancel()
        purgePartFiles()
        val timeoutMessage = getString(R.string.update_download_timeout)
        if (::updateRepository.isInitialized) {
            updateRepository.updateDownloadState(
                UpdateDownloadState.Failed(
                    message = timeoutMessage,
                    releaseUrl = releaseUrl,
                ),
            )
        }
        postFailureNotificationIfPermitted(message = timeoutMessage, releaseUrl = releaseUrl)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        activeGeneration += 1L
        activeJob?.cancel()
        activeJob = null
        activeReleaseUrl = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun purgePartFiles() {
        if (!::updateRepository.isInitialized) return
        val dir = runCatching { updateRepository.updatesDir() }.getOrNull() ?: return
        val entries = dir.listFiles() ?: return
        for (entry in entries) {
            if (entry.isFile && entry.name.endsWith(".part", ignoreCase = true)) {
                runCatching { entry.delete() }
            }
        }
    }

    private fun startForegroundCompat(notification: Notification): Boolean {
        return try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "startForeground failed", t)
            false
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.update_download_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.update_download_channel_desc)
                setSound(null, null)
                enableVibration(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun notifyProgress(percent: Int, indeterminate: Boolean) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        manager.notify(NOTIFICATION_ID, buildProgressNotification(percent, indeterminate))
    }

    private fun notifyVerifying() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notification = baseProgressBuilder()
            .setContentText(getString(R.string.update_download_notif_verifying))
            .setProgress(100, 100, true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    private fun buildProgressNotification(percent: Int, indeterminate: Boolean): Notification {
        val text = if (indeterminate) {
            getString(R.string.update_download_notif_preparing)
        } else {
            getString(R.string.update_download_notif_progress, percent)
        }
        return baseProgressBuilder()
            .setContentText(text)
            .setProgress(100, percent, indeterminate)
            .build()
    }

    private fun baseProgressBuilder(): NotificationCompat.Builder {
        val contentIntent = PendingIntent.getActivity(
            this,
            CONTENT_REQUEST_CODE,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = PendingIntent.getService(
            this,
            CANCEL_REQUEST_CODE,
            Intent(this, UpdateDownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.update_download_notif_title))
            .setContentIntent(contentIntent)
            .addAction(0, getString(R.string.update_download_action_cancel), cancelIntent)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
    }

    private fun postPermissionNotificationIfPermitted(releaseUrl: String) {
        if (!hasPostNotificationsPermission()) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val permissionIntent = PendingIntent.getActivity(
            this,
            PERMISSION_REQUEST_CODE,
            UpdateInstaller.installPermissionSettingsIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.update_download_permission_title))
            .setContentText(getString(R.string.update_download_permission_text))
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(getString(R.string.update_download_permission_text)),
            )
            .setContentIntent(permissionIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)

        if (releaseUrl.isNotBlank()) {
            val releasePendingIntent = PendingIntent.getActivity(
                this,
                GITHUB_FALLBACK_REQUEST_CODE,
                createReleaseIntent(releaseUrl),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, getString(R.string.update_download_action_github), releasePendingIntent)
        }

        manager.notify(OUTCOME_NOTIFICATION_ID, builder.build())
    }

    private fun postFailureNotificationIfPermitted(message: String, releaseUrl: String?) {
        if (!hasPostNotificationsPermission()) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.update_download_failed_title))
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)

        if (!releaseUrl.isNullOrBlank()) {
            val releasePendingIntent = PendingIntent.getActivity(
                this,
                GITHUB_FALLBACK_REQUEST_CODE,
                createReleaseIntent(releaseUrl),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.setContentIntent(releasePendingIntent)
            builder.addAction(0, getString(R.string.update_download_action_github), releasePendingIntent)
        } else {
            val appPendingIntent = PendingIntent.getActivity(
                this,
                CONTENT_REQUEST_CODE,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.setContentIntent(appPendingIntent)
        }

        manager.notify(OUTCOME_NOTIFICATION_ID, builder.build())
    }

    private fun hasPostNotificationsPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "UpdateDownloadService"

        const val CHANNEL_ID = "update_download"
        const val NOTIFICATION_ID = 9022
        const val OUTCOME_NOTIFICATION_ID = 9023
        const val CANCEL_REQUEST_CODE = 9024
        private const val CONTENT_REQUEST_CODE = 9025
        private const val PERMISSION_REQUEST_CODE = 9026
        private const val GITHUB_FALLBACK_REQUEST_CODE = 9027

        const val ACTION_START = "com.ysiken.music.action.UPDATE_DOWNLOAD_START"
        const val ACTION_CANCEL = "com.ysiken.music.action.UPDATE_DOWNLOAD_CANCEL"

        const val EXTRA_DOWNLOAD_URL = "extra_download_url"
        const val EXTRA_FILE_NAME = "extra_file_name"
        const val EXTRA_EXPECTED_SHA256 = "extra_expected_sha256"
        const val EXTRA_RELEASE_URL = "extra_release_url"

        private const val PROGRESS_PERCENT_DELTA = 2
        private const val PROGRESS_NOTIFY_INTERVAL_MS = 500L

        fun start(
            context: Context,
            downloadUrl: String,
            fileName: String,
            expectedSha256: String?,
            releaseUrl: String?,
        ) {
            val intent = Intent(context, UpdateDownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_DOWNLOAD_URL, downloadUrl)
                putExtra(EXTRA_FILE_NAME, fileName)
                putExtra(EXTRA_EXPECTED_SHA256, expectedSha256)
                putExtra(EXTRA_RELEASE_URL, releaseUrl)
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { e ->
                Log.w(TAG, "Foreground service start failed: ${e.message}")
            }
        }

        fun cancel(context: Context) {
            val intent = Intent(context, UpdateDownloadService::class.java).apply {
                action = ACTION_CANCEL
            }
            runCatching {
                context.startService(intent)
            }.onFailure { e ->
                Log.w(TAG, "Service cancel dispatch failed: ${e.message}")
            }
        }
    }
}

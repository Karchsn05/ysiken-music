package com.ysiken.music.data.updater

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ysiken.music.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UpdateNotificationHelper @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    companion object {
        const val CHANNEL_ID = "channel_app_updates"
        const val NOTIFICATION_ID = 9021
    }

    init {
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = "Uygulama Güncellemeleri"
            val descriptionText = "Ysiken Music yeni sürüm bildirimleri"
            val importance = NotificationManager.IMPORTANCE_DEFAULT
            val channel = NotificationChannel(CHANNEL_ID, name, importance).apply {
                description = descriptionText
                setShowBadge(true)
            }
            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            notificationManager?.createNotificationChannel(channel)
        }
    }

    fun showUpdateNotification(info: AppUpdateInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val permissionGranted = ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!permissionGranted) return
        }

        val releasePendingIntent = PendingIntent.getActivity(
            context,
            1001,
            createReleaseIntent(info.releaseUrl),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val sizeMb = if (info.assetSize > 0) " (${info.assetSize / (1024 * 1024)} MB)" else ""
        val contentText = "Yeni sürüm yayında: v${info.latestVersion}$sizeMb. Yenilikleri keşfetmek için dokunun."

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Ysiken Music Güncellemesi")
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "v${info.latestVersion} hazır!\n" +
                if (info.changelog.isNotBlank()) info.changelog.take(250) + "..." else "Hata düzeltmeleri ve performans iyileştirmeleri."
            ))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(releasePendingIntent)
            .setAutoCancel(true)
            .apply {
                if (info.downloadUrl.isNotBlank() && info.assetName.isNotBlank()) {
                    val downloadIntent = Intent(Intent.ACTION_VIEW, Uri.parse(info.downloadUrl)).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    addAction(
                        android.R.drawable.stat_sys_download_done,
                        "İndir & Güncelle",
                        PendingIntent.getActivity(
                            context,
                            1002,
                            downloadIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                }
            }
            .build()

        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        notificationManager?.notify(NOTIFICATION_ID, notification)
    }

    fun cancelUpdateNotification() {
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        notificationManager?.cancel(NOTIFICATION_ID)
    }
}

internal fun createReleaseIntent(releaseUrl: String): Intent =
    Intent(Intent.ACTION_VIEW, Uri.parse(releaseUrl)).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK
    }

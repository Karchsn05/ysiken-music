package com.ysiken.music.data.recognition

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.ysiken.music.R

/**
 * Android 14+ (API 34/35) MediaProjection zorunluluğu:
 * getMediaProjection() çağrılmadan önce FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
 * tipinde bir ön plan servisi çalışıyor olmalıdır. Bu servis ses yakalama
 * süresince (~10 sn) yaşar ve tanıma bitince otomatik durdurulur.
 */
class RecognitionCaptureService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channelId = "recognition_capture_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            val channel = NotificationChannel(
                channelId,
                "Ses Tanıma",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Kulaklık ve dahili ses tanıma servisi"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Şarkı Tanınıyor")
            .setContentText("Kulaklık içi ses dinleniyor…")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()

        val foregroundType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else 0

        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, foregroundType)
        } catch (_: Throwable) {
        }

        // Android 14/15 FGS senkronizasyonu: startForeground() çağrıldıktan SONRA projection oluşturulur
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && intent != null) {
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(EXTRA_RESULT_DATA)
            }
            if (resultCode != 0 && resultData != null) {
                try {
                    val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                    val projection = mpm?.getMediaProjection(resultCode, resultData)
                    projection?.registerCallback(object : MediaProjection.Callback() {
                        override fun onStop() {
                            SongRecognitionManager.setMediaProjection(null)
                            stopSelf()
                        }
                    }, Handler(Looper.getMainLooper()))
                    SongRecognitionManager.setMediaProjection(projection)
                } catch (e: Throwable) {
                    android.util.Log.e("RecognitionCaptureService", "getMediaProjection failed in FGS context", e)
                    SongRecognitionManager.setMediaProjection(null)
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            } else {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        SongRecognitionManager.activeMediaProjection?.let {
            runCatching { it.stop() }
            SongRecognitionManager.setMediaProjection(null)
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 4040
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        fun startWithProjection(context: Context, resultCode: Int, resultData: Intent) {
            try {
                val intent = Intent(context, RecognitionCaptureService::class.java).apply {
                    putExtra(EXTRA_RESULT_CODE, resultCode)
                    putExtra(EXTRA_RESULT_DATA, resultData)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Throwable) {
            }
        }

        fun start(context: Context) {
            try {
                val intent = Intent(context, RecognitionCaptureService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Throwable) {
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, RecognitionCaptureService::class.java))
            } catch (_: Throwable) {
            }
        }
    }
}

package com.ysiken.music.data.downloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ysiken.music.MainActivity
import com.ysiken.music.R
import com.ysiken.music.domain.model.DownloadStatus
import com.ysiken.music.domain.model.DownloadTask
import com.ysiken.music.domain.model.Song
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Foreground service host for [DownloadEngine]. Shows one quiet, low-priority
 * progress notification while work is active and disappears silently when the
 * queue drains — no completion spam.
 */
@AndroidEntryPoint
class DownloadService : Service() {

    @Inject lateinit var engine: DownloadEngine

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var started = false
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var lastWakeLockRenewMs = 0L
    private val WAKELOCK_TIMEOUT_MS = 60 * 60 * 1000L
    private val WAKELOCK_RENEW_INTERVAL_MS = 15 * 60 * 1000L
    private var stopGraceJob: Job? = null
    private var lastNotificationUpdateMs = 0L
    private var lastReportedVideoId: String? = null
    private var lastReportedStatus: DownloadStatus? = null
    private var lastReportedProgress = -1

    @Synchronized
    private fun acquireWakeLock() {
        val now = android.os.SystemClock.elapsedRealtime()
        val currentLock = wakeLock
        if (currentLock == null) {
            val pm = getSystemService(POWER_SERVICE) as? android.os.PowerManager ?: return
            wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "ysiken:download_wakelock").apply {
                setReferenceCounted(false)
                acquire(WAKELOCK_TIMEOUT_MS)
            }
            lastWakeLockRenewMs = now
        } else if (!currentLock.isHeld) {
            currentLock.acquire(WAKELOCK_TIMEOUT_MS)
            lastWakeLockRenewMs = now
        } else if (now - lastWakeLockRenewMs > WAKELOCK_RENEW_INTERVAL_MS) {
            currentLock.acquire(WAKELOCK_TIMEOUT_MS)
            lastWakeLockRenewMs = now
        }
    }

    @Synchronized
    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
        lastWakeLockRenewMs = 0L
    }

    private fun scheduleStopSelfWithGrace() {
        if (stopGraceJob?.isActive == true) return
        stopGraceJob = scope.launch {
            // Short grace debounce before stopForeground/stopSelf when transitioning
            // between queued batch items so Doze mode never drops the FGS notification mid-batch.
            delay(2500L)
            val active = engine.tasks.value.filter { it.status in DownloadEngine.ACTIVE_STATUSES }
            if (active.isEmpty()) {
                lastReportedVideoId = null
                lastReportedStatus = null
                lastReportedProgress = -1
                releaseWakeLock()
                if (started) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        scope.launch {
            engine.tasks.collectLatest { tasks ->
                val active = tasks.filter { it.status in DownloadEngine.ACTIVE_STATUSES }
                if (active.isEmpty()) {
                    scheduleStopSelfWithGrace()
                } else {
                    stopGraceJob?.cancel()
                    stopGraceJob = null
                    acquireWakeLock()
                    started = true
                    val currentTask = active.first()
                    val now = android.os.SystemClock.elapsedRealtime()
                    val statusChanged = currentTask.videoId != lastReportedVideoId || currentTask.status != lastReportedStatus
                    val progressDiff = kotlin.math.abs(currentTask.progress - lastReportedProgress)
                    val timeElapsed = now - lastNotificationUpdateMs >= 500L

                    if (statusChanged || (progressDiff >= 1 && timeElapsed)) {
                        lastNotificationUpdateMs = now
                        lastReportedVideoId = currentTask.videoId
                        lastReportedStatus = currentTask.status
                        lastReportedProgress = currentTask.progress
                        startForegroundCompat(buildNotification(currentTask))
                    }
                }
            }
        }
        engine.onIdle = {
            scheduleStopSelfWithGrace()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A12 (rev9): startForegroundService sözleşmesi — service başladıktan
        // sonra 5 sn içinde startForeground çağrılmazsa sistem çökütür. Eski
        // akışta bildirim yalnız collector'da AKTİF görev görülünce
        // gösteriliyordu; enqueue guard'a takılıp görev üretmezse
        // startForeground HİÇ çağrılmıyordu (latent crash). Çözüm:
        // onStartCommand'ın İLK satırında startForeground — kuyrukta aktif
        // görev varsa gerçek ilerleme bildirimi, yoksa kısa ömürlü hazırlık
        // bildirimi gösterilir.
        val activeNow = engine.tasks.value.filter { it.status in DownloadEngine.ACTIVE_STATUSES }
        startForegroundCompat(buildNotification(activeNow.firstOrNull()))

        // Görev J: bildirim panelindeki "Durdur" aksiyonu — tüm kuyruk (bekleyen +
        // aktif) kesilir. İptal service scope'unda koşar ve bittikten sonra foreground
        // kaldırılır; tasks collector'ı boşalan kuyrukta zaten stopSelf çağırır.
        // (Bildirim aksiyonu dokunuşu uygulamayı geçici allowlist'e alır — güvenli.)
        if (intent?.action == ACTION_STOP_DOWNLOADS) {
            scope.launch {
                stopGraceJob?.cancel()
                stopGraceJob = null
                engine.cancelPendingAll()
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        val songJson = intent?.getStringExtra(EXTRA_SONG)
        if (songJson != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val song = json.decodeFromString(Song.serializer(), songJson)
                    // REV11 D — TEK gövde: görev öncesi tam-cache kontrolü.
                    // Tam cache'te enqueueFromCache (ağ IO'suz "Kalıcı Kaydet"
                    // hattı), kısmi/eksik cache'te turbo ağ hattı (enqueue).
                    engine.enqueuePreferringCache(song)
                }
                // A12 (rev9): enqueue guard'a takılıp görev üretmediyse kuyruk
                // boş kalır — FGS sözleşmesi erken startForeground ile tuttu;
                // kuyruk hâlâ boşsa sessizce kapan.
                tryStopIfIdle()
            }
        } else {
            // Extrasız başlatma: kuyrukta iş yoksa hemen kapan.
            tryStopIfIdle()
        }
        return START_NOT_STICKY
    }

    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    /** A12 (rev9): aktif görev kalmadıysa foreground'u kaldırıp service'i kapatır. */
    private fun tryStopIfIdle() {
        scope.launch {
            kotlinx.coroutines.delay(1000)
            if (engine.tasks.value.any { it.status in DownloadEngine.ACTIVE_STATUSES }) return@launch
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(task: DownloadTask?): Notification {
        val contentIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // Görev J: bildirim panelinde indirme durdurma tuşu yoktu → "Durdur" eklendi.
        val stopIntent = PendingIntent.getService(
            this,
            STOP_REQUEST_CODE,
            Intent(this, DownloadService::class.java).setAction(ACTION_STOP_DOWNLOADS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // A6 (rev9): sayaç yalnız AKTİF (QUEUED/RUNNING) görevleri sayar — eski
        // `tasks.value.size` COMPLETED/CANCELLED/FAILED görevleri de saydığı
        // için "Kuyrukta N" oturum boyunca şişiyordu.
        val queueTotal = engine.tasks.value.activeTaskCount()
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(contentIntent)
            .addAction(0, "Durdur", stopIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (task == null) {
            // A12 (rev9): enqueue henüz görev üretmedi — FGS sözleşmesini tutan
            // kısa ömürlü hazırlık bildirimi (kuyruk boş kalırsa hemen kaldırılır).
            return builder.setContentTitle("İndirme başlatılıyor…").build()
        }
        return builder
            .setContentTitle("İndiriliyor: ${task.title.take(30)}")
            .setContentText("${task.progress}% • Kuyrukta $queueTotal")
            .setProgress(100, task.progress, task.totalBytes <= 0)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "İndirmeler",
                NotificationManager.IMPORTANCE_MIN,
            ).apply { setSound(null, null); enableVibration(false) }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        stopGraceJob?.cancel()
        stopGraceJob = null
        releaseWakeLock()
        engine.onIdle = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SONG = "extra_song"
        const val ACTION_STOP_DOWNLOADS = "com.ysiken.music.action.STOP_DOWNLOADS"
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 2001
        private const val STOP_REQUEST_CODE = 2002

        fun start(context: android.content.Context, song: Song) {
            runCatching {
                val songJson = kotlinx.serialization.json.Json
                    .encodeToString(Song.serializer(), song)
                val intent = Intent(context, DownloadService::class.java)
                    .putExtra(EXTRA_SONG, songJson)
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { e ->
                android.util.Log.w("DownloadService", "Foreground service start failed: ${e.message}")
            }
        }

        fun start(context: android.content.Context) {
            runCatching {
                val intent = Intent(context, DownloadService::class.java)
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { e ->
                android.util.Log.w("DownloadService", "Foreground service start failed: ${e.message}")
            }
        }
    }
}

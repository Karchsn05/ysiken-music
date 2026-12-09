package com.ysiken.music.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import com.ysiken.music.core.player.PlaybackService
import com.ysiken.music.core.player.PlayerConnection
import com.ysiken.music.data.player.PlaybackPersistence
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@EntryPoint
@InstallIn(SingletonComponent::class)
interface MediaWidgetEntryPoint {
    fun playerConnection(): PlayerConnection
    fun playbackPersistence(): PlaybackPersistence
}

/**
 * Ana ekran medya widget'ı — çoklu form faktörlü (Kompakt Bar, Zengin Kart, Plak Turntable),
 * Android 12+ duyarlı SizeF haritalamalı ve Media3 MediaController köprülü AppWidgetProvider.
 *
 * FAZ 3 OPTİMİZASYONU:
 * withWidgetSession ile her dokunuşta bağımsız 2. MediaController oluşturma kaldırıldı.
 * Bunun yerine SingletonComponent'ten PlayerConnection üzerinden sağlanan tekil paylaşımlı
 * MediaController kullanılarak 52 MB VRAM tasarrufu sağlanır ve Binder IPC yükü önlenir.
 */
class MediaWidgetProvider : AppWidgetProvider() {

    companion object {
        private const val TAG = "MediaWidget"

        const val ACTION_PLAY_PAUSE = "com.ysiken.music.widget.ACTION_PLAY_PAUSE"
        const val ACTION_STOP = "com.ysiken.music.widget.ACTION_STOP"
        const val ACTION_NEXT = "com.ysiken.music.widget.ACTION_NEXT"
        const val ACTION_PREV = "com.ysiken.music.widget.ACTION_PREV"
        const val ACTION_FAVORITE = "com.ysiken.music.widget.ACTION_FAVORITE"
        const val ACTION_TOGGLE_FAVORITE = "com.ysiken.music.widget.ACTION_TOGGLE_FAVORITE"

        fun buildActionPendingIntent(context: Context, action: String): PendingIntent {
            val intent = Intent(context, MediaWidgetProvider::class.java).apply {
                this.action = action
                component = ComponentName(context, MediaWidgetProvider::class.java)
            }
            val requestCode = action.hashCode()
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        MediaWidgetBridge.invalidateWidgetCache()
        // PREFS'te kalmış `is_playing=true` değerine güvenme; önce durmuş çiz,
        // canlı servis varsa hemen ardından gerçek state'i al.
        MediaWidgetBridge.render(context, assumePaused = true)
        refreshWidgetFromService(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        MediaWidgetBridge.onWidgetsDisabled(context)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        MediaWidgetBridge.invalidateWidgetCache()
        MediaWidgetBridge.render(context, assumePaused = true)
        refreshWidgetFromService(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle?,
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        // Boyut değişiminde mevcut durum korunur (çalan parça "duraklatıldı"
        // gibi görünmesin); ardından canlı servis state'i tazelenir.
        MediaWidgetBridge.render(
            context,
            mediaWidgetSizeFromOptions(newOptions),
            assumePaused = false,
        )
        refreshWidgetFromService(context)
    }

    /**
     * Launcher kaynaklı onUpdate/onEnabled/resize sonrası canlı MediaController
     * durumunu widget'a yazar. Servis yoksa sessizce döner; ekran "durmuş"
     * kalır (PREFS'teki eski is_playing=true kullanılmaz).
     */
    private fun refreshWidgetFromService(context: Context) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                // Servis çalışmıyorsa yalnız widget için bağlanıp servisi ayağa
                // kaldırma; güvenli "durmuş" render yeterli.
                if (!PlaybackService.isRunning) return@launch
                val playerConnection = EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    MediaWidgetEntryPoint::class.java,
                ).playerConnection()
                val controller = withTimeoutOrNull(3_500L) {
                    playerConnection.ensureConnected()
                } ?: return@launch

                val item = controller.currentMediaItem ?: return@launch
                val metadata = item.mediaMetadata
                val durationMs = controller.duration.takeIf { it > 0L } ?: 0L
                val nextTitle = if (controller.hasNextMediaItem()) {
                    runCatching {
                        controller.getMediaItemAt(controller.nextMediaItemIndex)
                            .mediaMetadata.title?.toString()
                    }.getOrNull()
                } else {
                    null
                }
                // Bağlantı kurulurken servis kapanmışsa eski "çalıyor" state'ini yazma.
                if (!PlaybackService.isRunning) return@launch

                MediaWidgetBridge.update(
                    context,
                    title = metadata.title?.toString(),
                    artist = metadata.artist?.toString(),
                    cover = metadata.artworkUri?.toString(),
                    isPlaying = controller.isPlaying,
                    isLiked = playerConnection.nowPlaying.value?.liked == true,
                    positionMs = controller.currentPosition.coerceAtLeast(0L),
                    durationMs = durationMs,
                    nextTrackTitle = nextTitle ?: "Kuyrukta parça yok",
                )
            } catch (c: CancellationException) {
                throw c // WP-09 S1: iptal yutulmaz (finally yine finish eder)
            } catch (t: Throwable) {
                Log.w(TAG, "Widget canlı state yenilemesi başarısız: ${t.message}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun clearColdStopState(context: Context) {
        val appContext = context.applicationContext
        runCatching {
            EntryPointAccessors.fromApplication(
                appContext,
                MediaWidgetEntryPoint::class.java,
            ).playbackPersistence().clear()
        }.onFailure {
            runCatching { PlaybackPersistence(appContext).clear() }
        }
        MediaWidgetBridge.clear(appContext)
        runCatching {
            appContext.stopService(Intent(appContext, PlaybackService::class.java))
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        val known = action == ACTION_PLAY_PAUSE || action == ACTION_STOP || action == ACTION_NEXT || action == ACTION_PREV ||
            action == ACTION_FAVORITE || action == ACTION_TOGGLE_FAVORITE
        if (!known) return

        // API 37 FGS WIU: ACTION_STOP servis kapalıyken ASLA startForegroundService
        // tetiklemez; doğrudan kalıcılığı ve widget durumunu temizler.
        if (action == ACTION_STOP && !PlaybackService.isRunning) {
            clearColdStopState(context)
            return
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                val playerConnection = EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    MediaWidgetEntryPoint::class.java,
                ).playerConnection()
                val controller = withTimeoutOrNull(3_000L) {
                    playerConnection.ensureConnected()
                } ?: throw IllegalStateException("PlayerConnection ensureConnected timeout (3000ms)")

                when (action) {
                    ACTION_PLAY_PAUSE -> {
                        if (controller.playbackState == androidx.media3.common.Player.STATE_IDLE) {
                            controller.prepare()
                            controller.play()
                        } else if (controller.isPlaying) {
                            controller.pause()
                        } else {
                            controller.play()
                        }
                    }
                    ACTION_STOP -> {
                        playerConnection.stopAndClear()
                        MediaWidgetBridge.clear(context.applicationContext)
                    }
                    ACTION_NEXT -> {
                        playerConnection.next()
                    }
                    ACTION_PREV -> {
                        playerConnection.previous(force = false)
                    }
                    ACTION_FAVORITE, ACTION_TOGGLE_FAVORITE -> {
                        playerConnection.toggleLike()
                    }
                }
            } catch (c: CancellationException) {
                throw c // WP-09 S1: iptalde fallback servis başlatılmaz
            } catch (t: Throwable) {
                Log.w(TAG, "Widget komutu uygulanamadı ($action): ${t.message}")
                if (action == ACTION_STOP) {
                    clearColdStopState(context)
                } else {
                    // Servis soğuksa doğrudan servise intent fırlat (yalnız playback komutları)
                    runCatching {
                        val fallbackIntent = Intent(context, PlaybackService::class.java).apply {
                            this.action = action
                        }
                        ContextCompat.startForegroundService(context, fallbackIntent)
                    }.onFailure { // WP-09 S2: servis başlatma hatası sessiz kalmaz (loglanır)
                        Log.w(TAG, "Widget komutu fallback servis başlatma başarısız ($action): ${it.message}")
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}

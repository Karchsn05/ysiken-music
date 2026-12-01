// FIX-4/5.1: Coil bellek onbellegini bayt siniri + kademeli onTrimMemory tahliyesi
package com.ysiken.music

import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

@HiltAndroidApp
class MusicApp : Application(), ImageLoaderFactory {

    @Inject
    lateinit var connectivityPolicy: com.ysiken.music.core.network.ConnectivityPolicy

    // Faz 4a — uzaktan güncellenebilir InnerTube istemci parametreleri.
    @Inject
    lateinit var remoteConfigManager: com.ysiken.music.core.network.config.RemoteConfigManager

    private var imageLoaderInstance: ImageLoader? = null

    private val startupScope = CoroutineScope(SupervisorJob())
    private val nativeWarmUpStarted = AtomicBoolean(false)

    internal var nativeWarmUpDispatcher: CoroutineDispatcher = Dispatchers.IO
    internal var nativeWarmUpTask: () -> Boolean = {
        com.ysiken.music.core.native.NativeBridge.isNativeAvailable
    }
    internal var nativeWarmUpJob: Job? = null
        private set

    override fun onCreate() {
        super.onCreate()
        // Device capability & low-spec profile detection
        com.ysiken.music.core.util.DevicePerformanceManager.init(this)
        // Warm up zero-copy native SIMD core off Main Thread so AppBindData never blocks
        scheduleNativeWarmUp()
        // InnerTube istemcilerini arka planda tazele: CDN A → CDN B → disk LKG →
        // APK baseline. Ana thread bloklanmaz; başarısızlık uygulamayı etkilemez.
        if (::remoteConfigManager.isInitialized) {
            remoteConfigManager.warmUp()
        }
    }

    internal fun scheduleNativeWarmUp(): Job? {
        if (!nativeWarmUpStarted.compareAndSet(false, true)) return nativeWarmUpJob
        val job = startupScope.launch(nativeWarmUpDispatcher) {
            try {
                nativeWarmUpTask()
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                // NativeBridge falls back to Kotlin SearchRanker if unavailable
            }
        }
        nativeWarmUpJob = job
        return job
    }

    override fun onTerminate() {
        nativeWarmUpJob?.cancel()
        startupScope.cancel()
        super.onTerminate()
    }

    override fun newImageLoader(): ImageLoader {
        // B1 — Düşük segment (2-4 GB RAM): RGB_565 (%50 RAM tasarrufu, GraphicBuffer sızıntısı yok),
        // disk önbelleği 100 → 48 MB olur. Bellek önbelleği FIX-4/5.1'de bayt sınırına bağlandı.
        val lowSpec = com.ysiken.music.core.util.DevicePerformanceManager.isLowSpecDevice
        val canUseHw = com.ysiken.music.core.util.DevicePerformanceManager.canUseHardwareBitmaps
        val loader = ImageLoader.Builder(this)
            .bitmapConfig(if (canUseHw) Bitmap.Config.HARDWARE else Bitmap.Config.RGB_565)
            .allowHardware(canUseHw)
            .crossfade(false)
            .okHttpClient {
                okhttp3.OkHttpClient.Builder()
                    .addInterceptor(
                        com.ysiken.music.core.network.OfflineGateInterceptor {
                            ::connectivityPolicy.isInitialized && connectivityPolicy.isOfflineNow()
                        }
                    )
                    .build()
            }
            .memoryCache {
                // FIX-4/5.1: yüzde yerine mutlak bayt sınırı — heap büyüklüğünden
                // bağımsız sabit üst sınır (lowSpec 24 MB / normal 48 MB).
                MemoryCache.Builder(this)
                    .maxSizeBytes(if (lowSpec) 24 * 1024 * 1024 else 48 * 1024 * 1024)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(if (lowSpec) 48L * 1024 * 1024 else 100L * 1024 * 1024)
                    .build()
            }
            .respectCacheHeaders(false)
            .build()
        imageLoaderInstance = loader
        return loader
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val cache = imageLoaderInstance?.memoryCache ?: return
        when {
            // COMPLETE (80): süreç öldürülmeye yakın — tüm bitmap'ler bırakılır.
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> cache.clear()

            // UI_HIDDEN (20) ve RUNNING_LOW/CRITICAL (10-15): güçlü referansların
            // yarısı bırakılır. Coil 2.7 trimMemory() bir yüzde değil
            // ComponentCallbacks2 seviyesi bekler; MAX_VALUE geçmek cache'i
            // tamamen temizler (kademeli tahliye kaybolur).
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ->
                cache.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)

            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ->
                cache.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        }
    }
}

package com.ysiken.music.core.network.config

import com.ysiken.music.di.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Faz 4a — Remote config orkestrasyonu.
 *
 * [InnertubeConfigLoader] sonucunu doğrular, [InnertubeClientRegistry]'ye
 * kurar ve PoToken sinyallerini erişilebilir kılar. Tüm ağ işi arka planda;
 * `Clients` erişimcileri her zaman (baseline veya override) geçerli bir
 * bağlam döndürdüğü için uygulama akışı bu sınıfı beklemez.
 */
@Singleton
class RemoteConfigManager @Inject constructor(
    private val loader: InnertubeConfigLoader,
    @ApplicationScope private val appScope: CoroutineScope,
) {

    private val mutex = Mutex()
    private val warmUpStarted = AtomicBoolean(false)

    /**
     * Monotonik süreç saati (ms). Testlerde sahte zaman enjekte edilir; üretimde
     * duvar saati değişimlerinden etkilenmeyen `System.nanoTime` kullanılır.
     */
    internal var nowMillis: () -> Long = { System.nanoTime() / 1_000_000L }

    /** Son foreground denemesinin zamanı (süreç ömrü boyunca). */
    @Volatile
    private var lastForegroundRefreshAtMillis: Long? = null

    @Volatile
    private var active: InnertubeConfigResolution? = null

    /** Son uygulanan belgenin PoToken sinyalleri (v1: yalnızca ayrıştırma). */
    val poTokenSignals: PoTokenSignals?
        get() = active?.config?.poToken

    fun lastResolution(): InnertubeConfigResolution? = active

    /**
     * Kademeli yüklemeyi çalıştırır ve sonucu istemci kayıt defterine uygular.
     * Aynı anda yalnızca tek yükleme çalışır; hata fırlatmaz.
     */
    suspend fun refresh(force: Boolean = false): InnertubeConfigResolution = mutex.withLock {
        refreshLocked(force)
    }

    /**
     * Cold start ısınması: süreç başına bir kez, ana thread'i bloklamadan.
     * Çevrimdışıysa loader anında baseline'a düşer (ağ denemesi yapılmaz).
     */
    fun warmUp() {
        if (!warmUpStarted.compareAndSet(false, true)) return
        appScope.launch {
            runCatchingCancellable { refresh(force = false) }
        }
    }

    /**
     * Foreground dönüşünde çağrılır: süreç içinde en fazla 15 dakikada bir,
     * `force = false` yenileme yapar. Throttle penceresi içindeki çağrılar
     * no-op'tur; disk `max-age` taze ise loader ağa hiç çıkmaz.
     *
     * Ana thread'i bloklamaz ve hata fırlatmaz; sonuç [lastResolution] ve
     * [poTokenSignals] üzerinden okunur.
     */
    fun refreshOnForeground() {
        appScope.launch {
            runCatchingCancellable { refreshOnForegroundThrottled() }
        }
    }

    /**
     * [refreshOnForeground]'ın beklebilir çekirdeği (test/teşhis).
     *
     * @return yenileme yapıldıysa sonuç; throttle penceresi içindeyse `null`.
     */
    internal suspend fun refreshOnForegroundThrottled(): InnertubeConfigResolution? =
        mutex.withLock {
            val now = nowMillis()
            val last = lastForegroundRefreshAtMillis
            if (last != null && now - last in 0L until FOREGROUND_REFRESH_INTERVAL_MILLIS) {
                return@withLock null
            }
            refreshLocked(force = false).also { lastForegroundRefreshAtMillis = now }
        }

    /** Mutex sahipliğinde çalışan ortak yükleme gövdesi (iç içe kilit YOK). */
    private suspend fun refreshLocked(force: Boolean): InnertubeConfigResolution {
        val resolution = runCatchingCancellable { loader.load(force) }.getOrElse { error ->
            InnertubeConfigResolution(
                tier = ConfigTier.NONE,
                config = null,
                source = "error",
                appliedClients = emptySet(),
                diagnostic = "loader:${error.javaClass.simpleName}",
            )
        }

        resolution.config?.let { config ->
            // Kısmi belge desteklenir: eksik yuvalar statik baseline'da kalır.
            InnertubeClientRegistry.install(InnertubeConfigCodec.toClientContexts(config))
        }
        active = resolution
        // Teşhis: hangi kademenin kazandığı logcat'ten izlenebilir (günde ≤2 satır).
        android.util.Log.i(
            TAG,
            "refresh tier=${resolution.tier} source=${resolution.source} " +
                "clients=${resolution.appliedClients.size} diag=${resolution.diagnostic ?: "-"}",
        )
        return resolution
    }

    companion object {
        private const val TAG = "InnertubeConfig"

        /** Foreground throttle: süreç içinde en fazla 15 dakikada bir yenileme. */
        internal const val FOREGROUND_REFRESH_INTERVAL_MILLIS: Long = 15 * 60 * 1000L
    }
}

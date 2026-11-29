// FIX-4/5.2: Termal durum ve guc tasarrufu degisimlerini gozlemleyen dinamik tier
package com.ysiken.music.core.util

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.view.Display
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Cihaz performans seviyesini ve donanım kısıtlarını (RAM, CPU çekirdeği)
 * dinamik olarak algılayan merkezi performans yöneticisi.
 *
 * Hedef: 2-4 GB RAM'li, zayıf CPU/GPU'lu (Adreno 6xx / Mali G5x / Exynos) alt/orta segment
 * cihazlarda 60 FPS / 16.66 ms bütçesinde %0 jank akıcılığını sağlamak.
 */
enum class PerformanceTier {
    /** Amiral gemisi: 120 FPS, GPU RenderEffect Skia blur, dinamik speküler cam kenarlıklar, 600px hardware bitmap'ler. */
    HIGH,
    /** Orta segment: 60-90 FPS, 1dp katı kenarlıklar, statik gradyan zeminler, 400px bitmap'ler. */
    MEDIUM,
    /** Düşük donanım / Güç Tasarrufu / Termal kısıtlama: Taş gibi 60 FPS garantisi, RGB_565 bitmap'ler, sıfır blur, sıfır FBO. */
    LOW,
}

object DevicePerformanceManager {

    @Volatile
    private var initialized = false

    @Volatile
    private var cachedIsLowSpec: Boolean? = null

    private val _tier = kotlinx.coroutines.flow.MutableStateFlow(PerformanceTier.MEDIUM)

    /**
     * FIX-4/5.2 — UI katmanı için gözlemlenebilir kademe. Güç tasarrufu veya
     * termal durum değiştiğinde güncellenir; `remember { isLowSpecDevice }`
     * yerine [rememberIsLowSpecDevice] ile toplanmalıdır.
     */
    val tierState: StateFlow<PerformanceTier> = _tier.asStateFlow()

    /** Güç tasarrufu/termal durumdan bağımsız ham donanım kademesi. */
    @Volatile
    private var baseHardwareTier: PerformanceTier = PerformanceTier.MEDIUM

    /** PowerManager.THERMAL_STATUS_* (0 = NONE). API < 29'da daima NONE. */
    @Volatile
    private var thermalStatus: Int = 0

    @Volatile
    private var _totalRamBytes: Long = -1L
    @Volatile
    private var _cpuCores: Int = -1
    @Volatile
    private var _isLowRamDevice: Boolean = false
    @Volatile
    private var _memoryClass: Int = -1
    @Volatile
    private var _isPowerSaveMode: Boolean = false

    /**
     * Panelin gerçek en yüksek yenileme hızı. RAM/çekirdek sayısı tek başına
     * yanıltıcıdır: 8 GB RAM'li bir Helio P95 (60 Hz, Mali-G72 MP3) amiral
     * gemisi sayılmamalıdır. HIGH yolu yalnızca >= 90 Hz panellerde açılır.
     */
    @Volatile
    private var _maxRefreshRateHz: Float = 60f

    /** Build.SOC_MODEL / ro.hardware tabanlı SoC kimliği (küçük harf). */
    @Volatile
    private var _socModel: String = ""

    val cpuCores: Int
        get() {
            if (_cpuCores <= 0) {
                _cpuCores = try {
                    Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
                } catch (_: Throwable) {
                    4
                }
            }
            return _cpuCores
        }

    val totalRamBytes: Long
        get() {
            if (_totalRamBytes <= 0L) {
                _totalRamBytes = readTotalMemFromProc()
            }
            return _totalRamBytes
        }

    val totalRamGb: Float
        get() {
            val bytes = totalRamBytes
            return if (bytes > 0L) bytes / (1024f * 1024f * 1024f) else 3.0f
        }

    /**
     * Cihazın alt/orta segment veya güç tasarrufunda olup olmadığını belirler.
     * LOW kademesinde true döner.
     */
    val isLowSpecDevice: Boolean
        get() {
            cachedIsLowSpec?.let { return it }
            return _tier.value == PerformanceTier.LOW
        }

    /** Panelin en yüksek yenileme hızı (Hz). */
    val maxRefreshRateHz: Float
        get() = _maxRefreshRateHz

    /** Yalnızca HIGH segment (amiral gemisi), >= 90 Hz panel ve Android 12+ cihazlarda Skia GPU blur'a izin verilir. Orta/alt segmentte (Mali-G52/G72 vb.) FPS çökmesini önler. */
    val canUseBlur: Boolean
        get() = _tier.value == PerformanceTier.HIGH &&
            _maxRefreshRateHz >= 90f &&
            Build.VERSION.SDK_INT >= 31 &&
            !_isPowerSaveMode

    /**
     * API 26+ (Android 8.0+) ve >= 4GB RAM olan cihazlarda HARDWARE bitmap (GraphicBuffer)
     * kullanımına izin verilir. Bu, Oppo Reno 5 Lite (8GB RAM, MT6779, PowerVR GM9446)
     * gibi zayıf GPU'lu ama bol RAM'li cihazlarda CPU'nun render thread'de
     * glTexImage2D yazılımsal doku yüklemesiyle kilitlenmesini önler.
     */
    val canUseHardwareBitmaps: Boolean
        get() = _tier.value == PerformanceTier.HIGH &&
            !isWeakMediaTekOrPowerVr() &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val appContext = context.applicationContext ?: context
        try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            _isPowerSaveMode = pm?.isPowerSaveMode == true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                thermalStatus = runCatching { pm?.currentThermalStatus ?: 0 }.getOrDefault(0)
            }

            val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                _isLowRamDevice = am.isLowRamDevice
                _memoryClass = am.memoryClass
                val memInfo = ActivityManager.MemoryInfo()
                am.getMemoryInfo(memInfo)
                if (memInfo.totalMem > 0L) {
                    _totalRamBytes = memInfo.totalMem
                }
            }
            _cpuCores = Runtime.getRuntime().availableProcessors()
            detectDisplayAndSoc(appContext)
            baseHardwareTier = evaluateHardwareTier()
            _tier.value = resolveEffectiveTier()
            cachedIsLowSpec = null
            initialized = true
            android.util.Log.i(
                "PerfTier",
                "tier=${_tier.value} base=$baseHardwareTier ram=${totalRamGb}GB " +
                    "cores=$cpuCores refresh=${_maxRefreshRateHz}Hz heap=$_memoryClass " +
                    "soc=${_socModel.ifBlank { "?" }} lowRam=$_isLowRamDevice",
            )
        } catch (_: Throwable) {
            // Güvenli fallback
        }
        if (initialized) registerPlatformObservers(appContext)
    }

    /**
     * FIX-4/5.2 — Çalışırken kademe değişimi:
     * - PowerManager termal durumu (API 29+): MODERATE -> en fazla MEDIUM, SEVERE -> LOW
     * - ACTION_POWER_SAVE_MODE_CHANGED: açıkken LOW, kapanınca donanım kademesine dön
     */
    private fun registerPlatformObservers(context: Context) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                pm.addThermalStatusListener(context.mainExecutor) { status ->
                    thermalStatus = status
                    refreshTier()
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                powerSaveReceiver,
                IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
    }

    private val powerSaveReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) return
            val pm = context?.getSystemService(Context.POWER_SERVICE) as? PowerManager
            _isPowerSaveMode = pm?.isPowerSaveMode ?: _isPowerSaveMode
            refreshTier()
        }
    }

    private fun refreshTier() {
        // Test override'ı aktifken platform sinyalleri kademeyi ezmez.
        if (cachedIsLowSpec != null) return
        _tier.value = resolveEffectiveTier()
    }

    private fun resolveEffectiveTier(): PerformanceTier {
        if (_isPowerSaveMode) return PerformanceTier.LOW
        return when {
            thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> PerformanceTier.LOW
            thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE -> {
                // MODERATE: amiral gemisini orta segmente düşür, alt segmenti daha da kısma.
                if (baseHardwareTier == PerformanceTier.HIGH) PerformanceTier.MEDIUM else baseHardwareTier
            }
            else -> baseHardwareTier
        }
    }

    private fun evaluateHardwareTier(): PerformanceTier {
        val ram = totalRamGb
        val cores = cpuCores
        val refresh = _maxRefreshRateHz

        // 1. Düşük Donanım (LOW): <= 4.0 GiB RAM (~4 GB pazarlama RAM'li cihazlarda MemTotal ~3.6 GiB'dir), <= 4 çekirdek, isLowRamDevice veya <= 192MB heap
        if ((ram in 0.1f..4.0f) || cores <= 4 || _isLowRamDevice || (_memoryClass in 1..192)) {
            return PerformanceTier.LOW
        }

        // 2. PowerVR veya zayıf MediaTek yongaları (Helio, MT67xx, GM9xxx): panel 90 Hz bildirse bile
        //    zayıf GPU bant genişliği ve kısıtlı fillrate nedeniyle daima LOW olarak sınıflandırılır.
        if (isWeakMediaTekOrPowerVr()) {
            return PerformanceTier.LOW
        }

        // 3. 60 Hz panel + giriş/orta segment SoC: en ucuz çizim yolu.
        //    Örnek: Oppo Reno5 Lite (MT6779, Mali-G72 MP3, 60 Hz, 8 GB RAM) —
        //    RAM/çekirdek sayısı yüksek olsa da GPU ve panel amiral gemisi değildir.
        if (refresh < 90f && isWeakSoc()) {
            return PerformanceTier.LOW
        }

        // 4. Amiral Gemisi (HIGH): >= 6.5 GiB RAM (8 GB pazarlama RAM'li amiral
        //    gemilerinde kernel payı sonrası MemTotal ~6.8-7.2 GiB), >= 8 çekirdek,
        //    >= 90 Hz panel ve zayıf olmayan SoC (Galaxy S23/S24 Ultra vb.).
        //    Heap alt sınırı YOK: Samsung 8 GB S23 Ultra'da memoryClass 256 MB
        //    olabiliyor; 384 MB şartı amiral gemisini yanlışlıkla MEDIUM'a düşürüyordu.
        if (ram >= 6.5f && cores >= 8 &&
            refresh >= 90f && !isWeakSoc()
        ) {
            return PerformanceTier.HIGH
        }

        // 5. Orta Donanım (MEDIUM): 4.1 - 6.4 GiB RAM, Helio G85/G99, Mali-G52 vb.
        return PerformanceTier.MEDIUM
    }

    private fun detectDisplayAndSoc(context: Context) {
        _maxRefreshRateHz = runCatching {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            val modes = display?.supportedModes
            val max = modes?.maxOfOrNull { it.refreshRate }
                ?: display?.refreshRate
                ?: 60f
            max.coerceIn(30f, 240f)
        }.getOrDefault(60f)

        _socModel = runCatching {
            val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else ""
            listOf(soc, Build.HARDWARE, Build.BOARD, Build.DEVICE, Build.PRODUCT, Build.MODEL)
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .lowercase()
        }.getOrDefault("")
    }

    private fun isWeakMediaTekOrPowerVr(): Boolean {
        val soc = _socModel
        if (soc.isBlank()) return false
        val weakMtkOrPvr = listOf("powervr", "gm9", "helio", "mt6779", "mt676", "mt6", "mt8", "cph2205", "k79v1")
        return weakMtkOrPvr.any { soc.startsWith(it) || soc.contains(it) }
    }

    private fun isWeakSoc(): Boolean {
        val soc = _socModel
        if (soc.isBlank()) return false
        return WEAK_SOC_PREFIXES.any { soc.startsWith(it) || soc.contains(it) }
    }

    /**
     * Giriş/orta segment SoC aileleri. Bu ailelerde GPU (Mali-G52/G57/G72,
     * Adreno 5xx/6xx) 120 Hz panelde bile ağır blur/FBO efektlerini kaldıramaz.
     * HIGH yalnızca listede olmayan (Snapdragon 8xx, Dimensity 9xxx, Tensor,
     * Exynos 2xxx) SoC'lerde açılır.
     */
    private val WEAK_SOC_PREFIXES = listOf(
        "powervr", "gm9", "helio", "mt6779", "mt676",
        "mt6", "mt8",
        "sm4", "sm6",
        "msm", "sdm6", "sdm7",
        "exynos 7", "exynos 8", "exynos 9",
        "unisoc", "ums", "sc98", "rk3", "px3",
    )

    private fun readTotalMemFromProc(): Long {
        return try {
            val file = File("/proc/meminfo")
            if (file.exists() && file.canRead()) {
                file.useLines { lines ->
                    for (line in lines) {
                        if (line.startsWith("MemTotal:")) {
                            val parts = line.split("\\s+".toRegex())
                            if (parts.size >= 2) {
                                val kb = parts[1].toLongOrNull() ?: 0L
                                return@useLines kb * 1024L
                            }
                        }
                    }
                    0L
                }
            } else {
                0L
            }
        } catch (_: Throwable) {
            0L
        }
    }

    /**
     * FIX-4/5.2 — Compose tarafında gözlemlenebilir "düşük segment" durumu.
     * Termal/güç tasarrufu değişimleri yeniden kompozisyonu tetikler.
     */
    @Composable
    fun rememberIsLowSpecDevice(): Boolean = com.ysiken.music.ui.components.LocalIsLowSpec.current

    /** Testler için override desteği */
    fun setLowSpecForTesting(lowSpec: Boolean?) {
        cachedIsLowSpec = lowSpec
        _tier.value = when (lowSpec) {
            true -> PerformanceTier.LOW
            false -> PerformanceTier.HIGH
            null -> if (initialized) resolveEffectiveTier() else PerformanceTier.MEDIUM
        }
    }
}

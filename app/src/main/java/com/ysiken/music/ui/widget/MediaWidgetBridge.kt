// FIX-4/5.3: Widget ilerleme guncellemesini etkinlik/TTL durumuna baglama
package com.ysiken.music.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import com.ysiken.music.MainActivity
import com.ysiken.music.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.min

/**
 * Widget boyutu (dp) — onAppWidgetOptionsChanged bundle'ından okunur.
 * Saf veri sınıfı: unit test edilebilir, Android bağımlılığı yok.
 */
data class MediaWidgetSize(val widthDp: Float, val heightDp: Float)

/** Sabit widget yüksekliği: 1 hücre karşılığı (media_widget_info minHeight). */
internal const val ONE_CELL_HEIGHT_DP = 40f

/**
 * Options bundle'ından (onAppWidgetOptionsChanged / AppWidgetManager.getAppWidgetOptions) GENİŞLİK okuması (dp).
 */
internal fun mediaWidgetSizeFromOptions(options: Bundle?): MediaWidgetSize? {
    if (options == null) return null
    val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
    val maxWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
    if (minWidth <= 0 && maxWidth <= 0) return null
    return MediaWidgetSize(
        widthDp = (if (minWidth > 0) minWidth else maxWidth).toFloat(),
        heightDp = ONE_CELL_HEIGHT_DP,
    )
}

data class WidgetPlaybackState(
    /** false → boş durum: widget yalnızca ortadaki uygulama logosunu gösterir. */
    val hasTrack: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val nextTrackTitle: String = "",
    val isPlaying: Boolean = false,
    val isFavorite: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val coverUri: String? = null,
    val albumArt: Bitmap? = null
)

/**
 * Widget pozisyonu her zaman [0, durationMs] aralığında tutulur.
 * Süre bilinmiyorsa (<= 0) pozisyon 0 kabul edilir; ilerleme çubuğu gizlenir.
 */
internal fun clampWidgetPosition(positionMs: Long, durationMs: Long): Long {
    val safeDuration = durationMs.coerceAtLeast(0L)
    return positionMs.coerceIn(0L, safeDuration)
}

/**
 * Standart 4x1 (>= 220dp) ve üzeri widget genişliklerinde `X` kapatma tuşu
 * (`btn_stop`) görünür tutulur; yalnız 2-3 hücrelik dar modda gizlenir.
 */
internal fun shouldShowWidgetCloseButton(widthDp: Float): Boolean = widthDp >= 220f

data class LiquidPalette(
    @ColorInt val primaryDark: Int = Color.parseColor("#10131A"),
    @ColorInt val secondaryDark: Int = Color.parseColor("#181D2C"),
    @ColorInt val accentGlow: Int = Color.parseColor("#6C5CE7"),
    @ColorInt val controlAccent: Int = Color.parseColor("#A29BFE")
)

/**
 * Ysiken Music medya widget köprüsü (2026-10-27 tek satır tasarımı):
 * - Yalnız N x 1 satır; dikey/Nx2/turntable formu YOK.
 * - Şarkı tint'inden düz zemin (doku/gradyan yok), büyük kapak, başlık + sanatçı.
 * - Kontroller: kalp, önceki, oynat/duraklat (halkasız), sonraki, durdur.
 * - Boş durumda yalnız ortadaki uygulama logosu.
 * - Launcher'da süre sayacı yok; ilerleme 1 Hz kısmi güncelleme + 30 sn tam reconcile.
 * - Güvenli 600 KB altı Binder bellek yönetimi.
 */
object MediaWidgetBridge {

    private const val TAG = "MediaWidget"
    private const val PREFS = "media_widget_state"
    private const val MAX_COVER_BYTES = 2L * 1024 * 1024
    private const val MAX_CACHE_FILES = 48
    private const val FETCH_TIMEOUT_MS = 8_000
    private const val STOP_RENDER_TIMEOUT_MS = 750L

    private const val CARD_ART_SIZE_PX = 256

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val inFlightCoverUrl = AtomicReference<String?>(null)
    private val logoCache = AtomicReference<java.lang.ref.WeakReference<Bitmap>?>(null)
    private val brandArtCache = AtomicReference<java.lang.ref.WeakReference<Bitmap>?>(null)

    /** Tüm tam render'ları sıraya sokan kilit; ağ/kapak işi kilit DIŞINDA yapılır. */
    private val renderMutex = Mutex()

    /**
     * Her render isteğinde artar. Async bir render, `updateAppWidget` çağrısından
     * hemen önce generation'ı kontrol eder; eski render yeni durumun üzerine yazamaz.
     * sadece render sırası değil, track/state değişimini de geçersiz kılar.
     */
    private val renderGeneration = AtomicLong(0L)

    @Volatile
    private var renderJob: Job? = null

    @Volatile
    private var lastState: WidgetPlaybackState = WidgetPlaybackState()
    @Volatile
    private var stateLoaded: Boolean = false

    @Volatile
    private var cachedArtifacts: RenderArtifacts? = null
    @Volatile
    private var cachedArtifactsCoverKey: String? = null

    data class RenderArtifacts(
        val palette: LiquidPalette,
        val roundedArt: Bitmap
    )

    fun update(
        context: Context,
        title: String?,
        artist: String?,
        cover: String?,
        isPlaying: Boolean,
        isLiked: Boolean = lastState.isFavorite,
        positionMs: Long = lastState.positionMs,
        durationMs: Long = lastState.durationMs,
        nextTrackTitle: String? = null
    ) {
        val appContext = context.applicationContext
        ensureStateLoaded(appContext)

        val hasTrack = !title.isNullOrBlank()
        val newTitle = if (hasTrack) title!! else ""
        val newArtist = if (hasTrack) artist?.takeIf { it.isNotBlank() } ?: "" else ""
        val newNextTrack = if (hasTrack) nextTrackTitle ?: lastState.nextTrackTitle else ""
        val safeDuration = if (hasTrack) durationMs.coerceAtLeast(0L) else 0L
        val safePosition = if (hasTrack) clampWidgetPosition(positionMs, safeDuration) else 0L

        val coverChanged = hasTrack && cover != lastState.coverUri

        val newState = lastState.copy(
            hasTrack = hasTrack,
            title = newTitle,
            artist = newArtist,
            nextTrackTitle = newNextTrack,
            isPlaying = hasTrack && isPlaying,
            isFavorite = hasTrack && isLiked,
            positionMs = safePosition,
            durationMs = safeDuration,
            coverUri = if (hasTrack) cover else null,
            albumArt = if (hasTrack) lastState.albumArt else null
        )
        lastState = newState
        persistState(appContext)

        val generation = renderGeneration.incrementAndGet()
        renderJob?.cancel()
        renderJob = scope.launch {
            var renderState = newState
            if (coverChanged || newState.albumArt == null) {
                val resolvedArt = withContext(Dispatchers.IO) {
                    loadBitmapFromCover(appContext, cover)
                }
                // Kapak yüklenirken yeni bir state geldiyse eski render'ı bırak.
                if (renderGeneration.get() != generation) return@launch
                renderState = lastState.copy(albumArt = resolvedArt)
                lastState = renderState
            }
            if (renderGeneration.get() != generation) return@launch
            applyFullRender(appContext, renderState, generation)
            if (coverChanged) {
                maybeFetchRemoteCover(appContext, cover)
            }
        }
    }

    /**
     * Soğuk açılış / launcher onUpdate yolu. [assumePaused] true iken PREFS'teki
     * `is_playing=true` değerine güvenilmez; chronometer durdurulmuş olarak çizilir.
     * Canlı servis durumu varsa Provider kısa süre sonra gerçek state'i gönderir.
     */
    fun render(
        context: Context,
        widgetSize: MediaWidgetSize? = null,
        assumePaused: Boolean = true
    ) {
        val appContext = context.applicationContext
        ensureStateLoaded(appContext)
        val state = if (assumePaused) {
            val safeDuration = lastState.durationMs.coerceAtLeast(0L)
            lastState.copy(
                isPlaying = false,
                positionMs = clampWidgetPosition(lastState.positionMs, safeDuration)
            )
        } else {
            lastState
        }
        startFullRender(appContext, state)
    }

    fun pushState(context: Context, state: WidgetPlaybackState) {
        val appContext = context.applicationContext
        ensureStateLoaded(appContext)
        val safeDuration = state.durationMs.coerceAtLeast(0L)
        lastState = state.copy(
            positionMs = clampWidgetPosition(state.positionMs, safeDuration),
            durationMs = safeDuration
        )
        persistState(appContext)
        startFullRender(appContext, lastState)
    }

    private fun startFullRender(context: Context, state: WidgetPlaybackState) {
        val generation = renderGeneration.incrementAndGet()
        renderJob?.cancel()
        val appContext = context.applicationContext
        renderJob = scope.launch {
            applyFullRender(appContext, state, generation)
        }
    }

    private suspend fun applyFullRender(
        context: Context,
        state: WidgetPlaybackState,
        generation: Long
    ) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val component = ComponentName(context, MediaWidgetProvider::class.java)
        val widgetIds = manager.getAppWidgetIds(component)
        if (widgetIds == null || widgetIds.isEmpty()) return

        val artifacts = withContext(Dispatchers.Default) {
            artifactsFor(context, state)
        }
        // Kapak/palet hazırlanırken yeni bir state geldiyse hiçbir widget'a yazma.
        if (renderGeneration.get() != generation) return

        renderMutex.withLock {
            for (appWidgetId in widgetIds) {
                if (renderGeneration.get() != generation) break
                try {
                    val options = manager.getAppWidgetOptions(appWidgetId) ?: Bundle.EMPTY
                    val remoteViews = buildResponsiveRemoteViews(context, options, state, artifacts)
                    // updateAppWidget'tan hemen önce son kontrol: eski render kazanmasın.
                    if (renderGeneration.get() != generation) break
                    manager.updateAppWidget(appWidgetId, remoteViews)
                } catch (t: Throwable) {
                    Log.w(TAG, "Widget çizim hatası ($appWidgetId): ${t.message}")
                }
            }
        }
    }

    /**
     * Servis kapanışı / controller disconnect gibi "artık çalmıyor" garantisi
     * gereken yollar için tam render. Önce generation artırılır; bekleyen
     * async render'lar geçersiz olur. Main thread'i bloklamadan [scope] üzerinde
     * timeout korumalı asenkron çalıştırılır.
     */
    fun stopNow(
        context: Context,
        positionMs: Long? = null,
        durationMs: Long? = null
    ) {
        val appContext = context.applicationContext
        ensureStateLoaded(appContext)

        val effectiveDuration = (durationMs ?: lastState.durationMs).coerceAtLeast(0L)
        val effectivePosition = clampWidgetPosition(
            positionMs ?: lastState.positionMs,
            effectiveDuration
        )
        val stoppedState = lastState.copy(
            isPlaying = false,
            positionMs = effectivePosition,
            durationMs = effectiveDuration
        )
        lastState = stoppedState
        val generation = renderGeneration.incrementAndGet()
        renderJob?.cancel()
        renderJob = null
        persistState(appContext)

        renderJob = scope.launch {
            try {
                withTimeoutOrNull(STOP_RENDER_TIMEOUT_MS) {
                    renderMutex.withLock {
                        withContext(Dispatchers.Default) {
                            applyFullRenderNow(appContext, stoppedState, generation)
                        }
                    }
                }
            } catch (c: CancellationException) {
                throw c // WP-09 S1: yeni render eski işi iptal edince hata loglanmaz
            } catch (t: Throwable) {
                Log.w(TAG, "Servis kapanış widget render hatası: ${t.message}")
            }
        }
    }

    /**
     * Kullanıcı widget, bildirim veya mini oynatıcı üzerinden oturumu
     * kapattığında widget'ı boş logo (`hasTrack = false`) durumuna sıfırlar.
     */
    fun clear(context: Context) {
        val appContext = context.applicationContext
        val emptyState = WidgetPlaybackState(hasTrack = false)
        val generation = renderGeneration.incrementAndGet()
        renderJob?.cancel()
        renderJob = null
        inFlightCoverUrl.set(null)
        synchronized(this) {
            lastState = emptyState
            stateLoaded = true
        }
        cachedArtifacts = null
        cachedArtifactsCoverKey = null
        persistState(appContext)

        renderJob = scope.launch {
            try {
                withTimeoutOrNull(STOP_RENDER_TIMEOUT_MS) {
                    renderMutex.withLock {
                        withContext(Dispatchers.Default) {
                            applyFullRenderNow(appContext, emptyState, generation)
                        }
                    }
                }
            } catch (c: CancellationException) {
                throw c // WP-09 S1: iptal yutulmaz
            } catch (t: Throwable) {
                Log.w(TAG, "Widget temizleme render hatası: ${t.message}")
            }
        }
    }

    internal fun currentStateForTest(): WidgetPlaybackState = lastState

    internal fun buildCompactViewsForTest(
        context: Context,
        widthDp: Float,
        heightDp: Float,
        state: WidgetPlaybackState,
    ): RemoteViews {
        val artifacts = artifactsFor(context, state)
        return createCompactViews(context, widthDp, heightDp, state, artifacts)
    }

    @Volatile
    internal var onFullRenderThreadCheckForTest: ((isMainThread: Boolean) -> Unit)? = null

    private fun applyFullRenderNow(
        context: Context,
        state: WidgetPlaybackState,
        generation: Long
    ) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val component = ComponentName(context, MediaWidgetProvider::class.java)
        val widgetIds = manager.getAppWidgetIds(component)
        if (widgetIds == null || widgetIds.isEmpty()) return
        onFullRenderThreadCheckForTest?.invoke(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())

        val artifacts = artifactsFor(context, state)
        for (appWidgetId in widgetIds) {
            if (renderGeneration.get() != generation) break
            try {
                val options = manager.getAppWidgetOptions(appWidgetId) ?: Bundle.EMPTY
                val remoteViews = buildResponsiveRemoteViews(context, options, state, artifacts)
                if (renderGeneration.get() != generation) break
                manager.updateAppWidget(appWidgetId, remoteViews)
            } catch (t: Throwable) {
                Log.w(TAG, "Servis kapanış widget çizim hatası ($appWidgetId): ${t.message}")
            }
        }
    }

    private fun artifactsFor(context: Context, state: WidgetPlaybackState): RenderArtifacts {
        if (!state.hasTrack) {
            return RenderArtifacts(
                palette = LiquidPalette(),
                roundedArt = logoBitmap(context),
            )
        }
        val coverKey = "${state.coverUri}|${state.albumArt?.hashCode()}"
        val cached = cachedArtifacts
        if (cached != null && cachedArtifactsCoverKey == coverKey) return cached
        return buildRenderArtifacts(context, state).also {
            cachedArtifacts = it
            cachedArtifactsCoverKey = coverKey
        }
    }

    /** Widget'ların tamamı kaldırıldığında PREFS/cache kalıntılarını temizler. */
    fun onWidgetsDisabled(context: Context) {
        renderGeneration.incrementAndGet()
        renderJob?.cancel()
        renderJob = null
        cachedArtifacts = null
        cachedArtifactsCoverKey = null
        cachedHasWidgets = false
        lastWidgetCheckTime = 0L
        synchronized(this) {
            lastState = WidgetPlaybackState()
            stateLoaded = false
        }
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
        }
    }

    @Volatile
    private var cachedHasWidgets: Boolean? = null
    @Volatile
    private var lastWidgetCheckTime = 0L

    /** FIX-4/5.3 — Ekran kapalıyken son konumun yalnızca bir kez gönderildiğini işaretler. */
    @Volatile
    private var screenOffProgressFlushed = false

    fun invalidateWidgetCache() {
        cachedHasWidgets = null
        lastWidgetCheckTime = 0L
    }

    fun hasActiveWidgets(context: Context): Boolean {
        val now = SystemClock.uptimeMillis()
        val cached = cachedHasWidgets
        if (cached != null && (now - lastWidgetCheckTime) < 5000L) {
            return cached
        }
        val appContext = context.applicationContext
        val manager = AppWidgetManager.getInstance(appContext) ?: return false
        val component = ComponentName(appContext, MediaWidgetProvider::class.java)
        val widgetIds = manager.getAppWidgetIds(component)
        val has = widgetIds != null && widgetIds.isNotEmpty()
        cachedHasWidgets = has
        lastWidgetCheckTime = now
        return has
    }

    fun updateProgress(context: Context, positionMs: Long, durationMs: Long) {
        if (durationMs <= 0L) return
        val appContext = context.applicationContext

        // FIX-4/5.3 — Widget yoksa binder/RemoteViews işi hiç başlatılmaz.
        if (!hasActiveWidgets(appContext)) return

        val generation = renderGeneration.get()
        val snapshot = lastState
        // Duraklatma/durdurma tam render'ı yoldayken geciken 1 Hz ticker çağrısı
        // eski "çalıyor" ilerlemesini geri yazmasın.
        if (!snapshot.isPlaying || !snapshot.hasTrack) return

        // Süre aniden değiştiyse (track değişimi / yeniden hazırlama) kısmi
        // güncelleme yapma; tam render doğru state'i çizecek.
        if (snapshot.durationMs > 0L && abs(snapshot.durationMs - durationMs) > 1_500L) return

        val powerManager =
            appContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val interactive = powerManager?.isInteractive != false
        if (!interactive) {
            // Ekran kapalı: düzenli (1 sn) güncellemeler atlanır; ekran kapanırken
            // son konum yalnızca bir kez gönderilir.
            if (screenOffProgressFlushed) return
            screenOffProgressFlushed = true
        } else {
            screenOffProgressFlushed = false
        }

        val safePosition = clampWidgetPosition(positionMs, durationMs)
        val permille = ((safePosition.toDouble() / durationMs.toDouble()) * 1000.0)
            .toInt()
            .coerceIn(0, 1000)

        // Kısmi güncelleme uygulanmadan hemen önce generation ve parça kimliği
        // yeniden doğrulanır; geç gelen ticker state'i geriye yazamaz.
        if (renderGeneration.get() != generation) return
        val current = lastState
        if (!current.isPlaying ||
            !current.hasTrack ||
            current.title != snapshot.title ||
            current.artist != snapshot.artist ||
            current.coverUri != snapshot.coverUri
        ) {
            return
        }
        lastState = current.copy(positionMs = safePosition, durationMs = durationMs)

        val manager = AppWidgetManager.getInstance(appContext) ?: return
        val component = ComponentName(appContext, MediaWidgetProvider::class.java)
        val widgetIds = manager.getAppWidgetIds(component)
        if (widgetIds == null || widgetIds.isEmpty()) return

        for (appWidgetId in widgetIds) {
            // Render generation değiştiyse kısmi güncellemeyi atla.
            if (renderGeneration.get() != generation) break
            try {
                val rv = RemoteViews(appContext.packageName, R.layout.widget_media_compact)
                rv.setProgressBar(R.id.widget_progress, 1000, permille, false)
                manager.partiallyUpdateAppWidget(appWidgetId, rv)
            } catch (t: Throwable) {
                Log.w(TAG, "updateProgress kısmi güncelleme hatası ($appWidgetId): ${t.message}")
            }
        }
    }

    private fun buildRenderArtifacts(
        context: Context,
        state: WidgetPlaybackState
    ): RenderArtifacts {
        // Kapak yoksa uygulama logolu marka döşemesi kullanılır (müzik notası yok).
        val artBitmap = state.albumArt ?: brandArtBitmap(context)
        val palette = extractLiquidPalette(artBitmap)
        val density = context.resources.displayMetrics.density
        val cornerRadiusPx = 14f * density

        val roundedArt = createRoundedCornerArtBitmap(
            source = artBitmap,
            sizePx = CARD_ART_SIZE_PX,
            radii = floatArrayOf(
                cornerRadiusPx, cornerRadiusPx,
                cornerRadiusPx, cornerRadiusPx,
                cornerRadiusPx, cornerRadiusPx,
                cornerRadiusPx, cornerRadiusPx
            ),
            fallbackPalette = palette
        )

        return RenderArtifacts(
            palette = palette,
            roundedArt = roundedArt
        )
    }

    fun extractLiquidPalette(bitmap: Bitmap?): LiquidPalette {
        if (bitmap == null || bitmap.isRecycled) return LiquidPalette()

        val palette = Palette.from(bitmap)
            .maximumColorCount(16)
            .clearFilters()
            .generate()

        val darkMuted = palette.getDarkMutedColor(Color.parseColor("#10131A"))
        val darkVibrant = palette.getDarkVibrantColor(darkMuted)
        val vibrant = palette.getVibrantColor(
            palette.getLightVibrantColor(Color.parseColor("#7C4DFF"))
        )

        val safePrimaryDark = ColorUtils.blendARGB(darkMuted, Color.BLACK, 0.45f)
        val safeSecondaryDark = ColorUtils.blendARGB(darkVibrant, Color.BLACK, 0.35f)
        val safeControlAccent = ColorUtils.blendARGB(vibrant, Color.WHITE, 0.25f)

        return LiquidPalette(
            primaryDark = safePrimaryDark,
            secondaryDark = safeSecondaryDark,
            accentGlow = vibrant,
            controlAccent = safeControlAccent
        )
    }

    private fun createRoundedCornerArtBitmap(
        source: Bitmap?,
        sizePx: Int,
        radii: FloatArray,
        fallbackPalette: LiquidPalette
    ): Bitmap {
        val output = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val rect = RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat())
        val path = Path().apply {
            addRoundRect(rect, radii, Path.Direction.CW)
        }

        canvas.save()
        canvas.clipPath(path)

        if (source != null && !source.isRecycled) {
            val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val matrix = Matrix()
            val scale = sizePx.toFloat() / min(source.width, source.height).toFloat()
            val dx = (sizePx - source.width * scale) * 0.5f
            val dy = (sizePx - source.height * scale) * 0.5f
            matrix.setScale(scale, scale)
            matrix.postTranslate(dx, dy)
            shader.setLocalMatrix(matrix)
            paint.shader = shader
            canvas.drawRect(rect, paint)
        } else {
            paint.shader = LinearGradient(
                0f, 0f, sizePx.toFloat(), sizePx.toFloat(),
                fallbackPalette.secondaryDark, fallbackPalette.accentGlow,
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(rect, paint)
        }
        canvas.restore()

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.argb(65, 255, 255, 255)
        }
        val insetRect = RectF(1f, 1f, sizePx - 1f, sizePx - 1f)
        val strokePath = Path().apply {
            addRoundRect(insetRect, radii, Path.Direction.CW)
        }
        canvas.drawPath(strokePath, strokePaint)

        return output
    }

    private fun buildResponsiveRemoteViews(
        context: Context,
        options: Bundle,
        state: WidgetPlaybackState,
        artifacts: RenderArtifacts
    ): RemoteViews {
        val widthDp = options
            .getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
            .toFloat()
            .takeIf { it > 0f } ?: 250f
        val heightDp = options
            .getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 90)
            .toFloat()
            .takeIf { it > 0f } ?: 90f
        // Nx1 kuralı: hangi boyut bildirilirse bildirilsin yalnız tek satır çizilir.
        return createCompactViews(context, widthDp, heightDp, state, artifacts)
    }

    /**
     * Tek satır (Nx1) yerleşim. Genişlik/yükseklik ölçüsüne göre yalnız görünürlük
     * ve kapak boyutu değişir; hiçbir zaman Nx2/turntable düzeni kurulmaz.
     */
    private fun createCompactViews(
        context: Context,
        widthDp: Float,
        heightDp: Float,
        state: WidgetPlaybackState,
        artifacts: RenderArtifacts
    ): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_media_compact)
        rv.setOnClickPendingIntent(R.id.widget_root, buildLaunchAppPendingIntent(context))
        rv.setInt(
            R.id.widget_root,
            "setBackgroundColor",
            widgetBackgroundColor(artifacts.palette, state.hasTrack)
        )

        if (!state.hasTrack) {
            // Boş durum: metin/kontrol/progress yok; yalnız ortada logo.
            rv.setViewVisibility(R.id.widget_content_row, View.GONE)
            rv.setViewVisibility(R.id.widget_empty_logo, View.VISIBLE)
            rv.setViewVisibility(R.id.widget_progress, View.GONE)
            rv.setImageViewBitmap(R.id.widget_empty_logo, logoBitmap(context))
            return rv
        }

        rv.setViewVisibility(R.id.widget_content_row, View.VISIBLE)
        rv.setViewVisibility(R.id.widget_empty_logo, View.GONE)
        rv.setImageViewBitmap(R.id.widget_album_art, artifacts.roundedArt)
        rv.setTextViewText(R.id.txt_title, state.title)
        rv.setTextViewText(R.id.txt_artist, state.artist)

        val playPauseIcon = if (state.isPlaying) {
            R.drawable.ic_pause_filled
        } else {
            R.drawable.ic_play_filled
        }
        rv.setImageViewResource(R.id.btn_play_pause, playPauseIcon)

        val favIcon = if (state.isFavorite) {
            R.drawable.ic_heart_filled
        } else {
            R.drawable.ic_heart_outline
        }
        rv.setImageViewResource(R.id.btn_favorite, favIcon)
        val favTint = if (state.isFavorite) {
            artifacts.palette.controlAccent
        } else {
            Color.parseColor("#E6FFFFFF")
        }
        rv.setInt(R.id.btn_favorite, "setColorFilter", favTint)

        // Tüm taşıma kontrolleri (önceki dahil) her genişlikte bağlanır; dar
        // boyutlarda yalnız görünürlük kısılır.
        rv.setOnClickPendingIntent(
            R.id.btn_prev,
            MediaWidgetProvider.buildActionPendingIntent(context, MediaWidgetProvider.ACTION_PREV)
        )
        rv.setOnClickPendingIntent(
            R.id.btn_play_pause,
            MediaWidgetProvider.buildActionPendingIntent(context, MediaWidgetProvider.ACTION_PLAY_PAUSE)
        )
        rv.setOnClickPendingIntent(
            R.id.btn_next,
            MediaWidgetProvider.buildActionPendingIntent(context, MediaWidgetProvider.ACTION_NEXT)
        )
        rv.setOnClickPendingIntent(
            R.id.btn_stop,
            MediaWidgetProvider.buildActionPendingIntent(context, MediaWidgetProvider.ACTION_STOP)
        )
        rv.setOnClickPendingIntent(
            R.id.btn_favorite,
            MediaWidgetProvider.buildActionPendingIntent(context, MediaWidgetProvider.ACTION_FAVORITE)
        )

        val safeDuration = state.durationMs.coerceAtLeast(0L)
        val safePosition = clampWidgetPosition(state.positionMs, safeDuration)
        if (safeDuration > 0L) {
            val progressPermille = ((safePosition.toDouble() / safeDuration.toDouble()) * 1000.0)
                .toInt()
                .coerceIn(0, 1000)
            rv.setProgressBar(R.id.widget_progress, 1000, progressPermille, false)
            rv.setViewVisibility(R.id.widget_progress, View.VISIBLE)
        } else {
            rv.setProgressBar(R.id.widget_progress, 1000, 0, false)
            rv.setViewVisibility(R.id.widget_progress, View.GONE)
        }

        // ---- Nx1 içinde genişliğe göre sadeleşme ----
        val narrow = widthDp < 150f          // ~2 hücre: kapak + oynat
        val medium = widthDp < 220f          // ~3 hücre: kapak + başlık + prev/play/next
        val wide = widthDp >= 320f           // ~5 hücre: kalp de görünür
        val showClose = shouldShowWidgetCloseButton(widthDp) // >= 220dp (standart 4x1)
        val showArtist = heightDp >= 78f && widthDp >= 220f

        rv.setViewVisibility(R.id.txt_title, if (narrow) View.GONE else View.VISIBLE)
        rv.setViewVisibility(R.id.txt_artist, if (showArtist) View.VISIBLE else View.GONE)
        rv.setViewVisibility(R.id.btn_favorite, if (wide) View.VISIBLE else View.GONE)
        rv.setViewVisibility(R.id.btn_stop, if (showClose) View.VISIBLE else View.GONE)
        rv.setViewVisibility(R.id.btn_prev, if (narrow) View.GONE else View.VISIBLE)
        rv.setViewVisibility(R.id.btn_next, if (narrow) View.GONE else View.VISIBLE)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val artSize = when {
                narrow -> 44f
                widthDp < 250f -> 56f
                heightDp >= 84f -> 70f
                else -> 56f
            }
            rv.setViewLayoutWidth(
                R.id.widget_album_art, artSize, TypedValue.COMPLEX_UNIT_DIP
            )
            rv.setViewLayoutHeight(
                R.id.widget_album_art, artSize, TypedValue.COMPLEX_UNIT_DIP
            )
            if (medium && !narrow) {
                // 3 hücre: üç kontrol tam sığsın.
                rv.setViewLayoutWidth(
                    R.id.btn_prev, 30f, TypedValue.COMPLEX_UNIT_DIP
                )
                rv.setViewLayoutWidth(
                    R.id.btn_next, 30f, TypedValue.COMPLEX_UNIT_DIP
                )
            } else if (showClose && widthDp < 250f) {
                // Dar 4x1 (220dp–249dp): tüm 4 kontrol + X tuşu kırpılmadan sığsın.
                rv.setViewLayoutWidth(
                    R.id.btn_prev, 30f, TypedValue.COMPLEX_UNIT_DIP
                )
                rv.setViewLayoutWidth(
                    R.id.btn_play_pause, 32f, TypedValue.COMPLEX_UNIT_DIP
                )
                rv.setViewLayoutWidth(
                    R.id.btn_next, 30f, TypedValue.COMPLEX_UNIT_DIP
                )
                rv.setViewLayoutWidth(
                    R.id.btn_stop, 30f, TypedValue.COMPLEX_UNIT_DIP
                )
            }
        }

        return rv
    }

    /**
     * Şarkı tint'inden düz zemin rengi. Doku/gradyan YOK; metin okunurluğu
     * için parlak renkler koyulaştırılır.
     */
    private fun widgetBackgroundColor(palette: LiquidPalette, hasTrack: Boolean): Int {
        if (!hasTrack) return Color.parseColor("#171315")
        val base = ColorUtils.blendARGB(palette.secondaryDark, palette.accentGlow, 0.16f)
        val lum = ColorUtils.calculateLuminance(base)
        return if (lum > 0.34f) {
            ColorUtils.blendARGB(base, Color.BLACK, 0.45f)
        } else {
            base
        }
    }

    private fun buildLaunchAppPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            100,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    // ---------- kapak indirme ve önbellek ----------

    /** Şeffaf zeminli marka logosu (boş durum + kapaksız parça). */
    private fun logoBitmap(context: Context): Bitmap {
        logoCache.get()?.get()?.let { if (!it.isRecycled) return it }
        val bmp = renderDrawableToBitmap(context, R.drawable.ic_logo)
            ?: Bitmap.createBitmap(CARD_ART_SIZE_PX, CARD_ART_SIZE_PX, Bitmap.Config.ARGB_8888)
        logoCache.set(java.lang.ref.WeakReference(bmp))
        return bmp
    }

    /**
     * Kapaksız parçalarda albüm kapağı yerine kullanılan marka döşemesi:
     * koyu marka zemini + ortada logo. Müzik notası/boş kutu YOK.
     */
    private fun brandArtBitmap(context: Context): Bitmap {
        brandArtCache.get()?.get()?.let { if (!it.isRecycled) return it }
        val side = CARD_ART_SIZE_PX
        val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.parseColor("#2A1518"))
        val logo = logoBitmap(context)
        val target = (side * 0.60f).toInt()
        val left = (side - target) / 2
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(
            logo,
            null,
            Rect(left, left, left + target, left + target),
            paint
        )
        brandArtCache.set(java.lang.ref.WeakReference(bmp))
        return bmp
    }

    private fun renderDrawableToBitmap(context: Context, resId: Int): Bitmap? = runCatching {
        val drawable = context.getDrawable(resId) ?: return@runCatching null
        val side = CARD_ART_SIZE_PX
        val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, side, side)
        drawable.draw(canvas)
        bmp
    }.getOrNull()

    private fun loadBitmapFromCover(context: Context, cover: String?): Bitmap? {
        if (cover.isNullOrBlank()) return null
        return runCatching {
            val localPath = resolveLocalPath(cover)
            if (localPath != null) {
                decodeSampledBitmap(File(localPath), CARD_ART_SIZE_PX)
            } else if (cover.startsWith("content://")) {
                decodeContentUriBitmap(context, Uri.parse(cover))
            } else if (cover.startsWith("http://") || cover.startsWith("https://")) {
                val cached = cachedCoverFile(context, cover)
                if (cached.exists()) {
                    decodeSampledBitmap(cached, CARD_ART_SIZE_PX)
                } else null
            } else null
        }.getOrNull()
    }

    internal fun decodeContentUriBitmap(
        context: Context,
        uri: Uri,
        openStream: (Uri) -> Bitmap? = { targetUri ->
            runCatching {
                context.contentResolver.openInputStream(targetUri)?.use { input ->
                    BitmapFactory.decodeStream(input)
                }
            }.getOrNull()
        },
        loadPlatformThumbnail: (Uri) -> Bitmap? = { targetUri ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching {
                    context.contentResolver.loadThumbnail(targetUri, Size(128, 128), null)
                }.getOrNull()
            } else {
                null
            }
        },
        extractEmbedded: (Uri) -> Bitmap? = { targetUri ->
            runCatching {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(context, targetUri)
                    mmr.embeddedPicture?.takeIf { it.isNotEmpty() }?.let { bytes ->
                        decodeSampledBytes(bytes, CARD_ART_SIZE_PX)
                    }
                } finally {
                    runCatching { mmr.release() }
                }
            }.getOrNull()
        },
    ): Bitmap? =
        openStream(uri)
            ?: loadPlatformThumbnail(uri)
            ?: extractEmbedded(uri)

    private fun decodeSampledBytes(bytes: ByteArray, targetPx: Int): Bitmap? = runCatching {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        val w = boundsOpts.outWidth
        val h = boundsOpts.outHeight
        if (w <= 0 || h <= 0) return@runCatching null

        var sample = 1
        while (w / (sample * 2) >= targetPx && h / (sample * 2) >= targetPx) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }.getOrNull()

    private fun resolveLocalPath(cover: String?): String? = when {
        cover.isNullOrBlank() -> null
        cover.startsWith("file://") -> runCatching { Uri.parse(cover).path }.getOrNull()
        cover.startsWith("/") -> cover
        else -> null
    }

    private fun maybeFetchRemoteCover(context: Context, cover: String?) {
        val url = cover?.trim().takeUnless { it.isNullOrEmpty() } ?: return
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        val target = cachedCoverFile(context, url)
        if (target.exists()) return
        if (!inFlightCoverUrl.compareAndSet(null, url)) return
        scope.launch(Dispatchers.IO) {
            try {
                val ok = runCatching { downloadToFile(url, target) }.getOrDefault(false)
                if (ok && url == lastState.coverUri?.trim()) {
                    val bmp = decodeSampledBitmap(target, CARD_ART_SIZE_PX)
                    if (bmp != null) {
                        withContext(Dispatchers.Main) {
                            // İndirme sürerken track değiştiyse eski kapağı yeni
                            // state'in üzerine yazma.
                            if (url == lastState.coverUri?.trim()) {
                                lastState = lastState.copy(albumArt = bmp)
                                pushState(context, lastState)
                            }
                        }
                    }
                }
            } catch (c: CancellationException) {
                throw c // WP-09 S1: iptal yutulmaz (finally yine in-flight'ı temizler)
            } catch (e: Throwable) {
                Log.w(TAG, "Kapak indirme hatası: ${e.message}")
            } finally {
                inFlightCoverUrl.set(null)
            }
        }
    }

    private fun downloadToFile(url: String, target: File): Boolean {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = FETCH_TIMEOUT_MS
                readTimeout = FETCH_TIMEOUT_MS
                instanceFollowRedirects = true
            }
            if (connection.responseCode !in 200..299) return false
            val partFile = File(target.absolutePath + ".part")
            connection.inputStream.use { input ->
                partFile.outputStream().use { out ->
                    val buffer = ByteArray(8 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        total += read
                        if (total > MAX_COVER_BYTES) {
                            partFile.delete()
                            return false
                        }
                        out.write(buffer, 0, read)
                    }
                }
            }
            if (!partFile.renameTo(target)) {
                partFile.delete()
                return false
            }
            return true
        } catch (_: Throwable) {
            return false
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun cachedCoverFile(context: Context, url: String): File {
        val hash = MessageDigest.getInstance("MD5")
            .digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val dir = File(context.cacheDir, "widget_covers").apply { if (!exists()) mkdirs() }
        return File(dir, "$hash.img")
    }

    private fun decodeSampledBitmap(file: File, targetPx: Int): Bitmap? = runCatching {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        val w = boundsOpts.outWidth
        val h = boundsOpts.outHeight
        if (w <= 0 || h <= 0) return@runCatching null

        var sample = 1
        while (w / (sample * 2) >= targetPx && h / (sample * 2) >= targetPx) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
    }.getOrNull()

    // ---------- kalıcılık (SharedPreferences) ----------

    private fun ensureStateLoaded(context: Context) {
        if (stateLoaded) return
        synchronized(this) {
            if (stateLoaded) return
            val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val title = sp.getString("title", "") ?: ""
            val artist = sp.getString("artist", "") ?: ""
            val nextTrack = sp.getString("next_track", "") ?: ""
            // Eski sürümde has_track yok: "Ysiken Music" varsayılanı boş sayılır.
            val hasTrack = sp.getBoolean(
                "has_track",
                title.isNotBlank() && title != "Ysiken Music"
            )
            val isPlaying = hasTrack && sp.getBoolean("is_playing", false)
            val isLiked = sp.getBoolean("is_liked", false)
            val pos = sp.getLong("pos", 0L)
            val dur = sp.getLong("dur", 0L)
            val cover = sp.getString("cover", null)
            val safeDuration = if (hasTrack) dur.coerceAtLeast(0L) else 0L

            lastState = WidgetPlaybackState(
                hasTrack = hasTrack,
                title = if (hasTrack) title else "",
                artist = if (hasTrack) artist else "",
                nextTrackTitle = if (hasTrack) nextTrack else "",
                isPlaying = isPlaying,
                isFavorite = isLiked,
                positionMs = if (hasTrack) clampWidgetPosition(pos, safeDuration) else 0L,
                durationMs = safeDuration,
                coverUri = if (hasTrack) cover else null
            )
            stateLoaded = true
        }
    }

    private fun persistState(context: Context) {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        sp.edit()
            .putBoolean("has_track", lastState.hasTrack)
            .putString("title", lastState.title)
            .putString("artist", lastState.artist)
            .putString("next_track", lastState.nextTrackTitle)
            .putBoolean("is_playing", lastState.isPlaying)
            .putBoolean("is_liked", lastState.isFavorite)
            .putLong("pos", lastState.positionMs)
            .putLong("dur", lastState.durationMs)
            .putString("cover", lastState.coverUri)
            .apply()
    }
}

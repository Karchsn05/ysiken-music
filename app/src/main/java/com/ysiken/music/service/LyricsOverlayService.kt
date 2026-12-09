package com.ysiken.music.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Choreographer
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.ysiken.music.R
import com.ysiken.music.core.common.LyricsSyncController
import com.ysiken.music.core.player.PlaybackService
import com.ysiken.music.core.util.DevicePerformanceManager
import com.ysiken.music.data.lyrics.LyricsRepository
import com.ysiken.music.data.lyrics.SyncedLyrics
import com.ysiken.music.data.settings.SettingsRepository
import com.ysiken.music.domain.model.ThemeModeId
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs

/**
 * GÖREV L (2026-10-06) — YÜZER SÖZ PENCERESİ (ekran üstü overlay).
 *
 * Kullanıcı sözleşmesi: "yüzer lyrics, uygulama içinde ve dışında da çarpılmadığı
 * sürece ekranda görünmeye devam etmeli." Yani pencere yalnız KENDİ X'İYLE
 * kapanır; uygulama arka plana geçse, oynatıcı sheet kapansa, hatta uygulama
 * process'i ölse bile pencere EKRANDA KALIR ve sözler akmaya devam eder
 * (FGS + TYPE_APPLICATION_OVERLAY bunu sağlar). Kapatma tek yol: penceredeki X
 * (veya bildirimdeki Kapat aksiyonu).
 *
 * Mimari [RecognitionBubbleService] ile aynı damarda: WindowManager.addView +
 * TYPE_APPLICATION_OVERLAY + foreground service (specialUse|microphone —
 * manifest'te MEVCUT iki izin yeter, yeni izin yok). O servise DOKUNULMADI.
 *
 * Pozisyon/söz hattı:
 *  - Kısa ömürlü DEĞİL, servis ömürlük TEK MediaController
 *    (SessionToken → PlaybackService; MediaWidgetProvider'ın withWidgetSession
 *    deseni servis yaşamına genelleştirildi): (a) şarkı değişimi
 *    onEvents(EVENT_MEDIA_ITEM_TRANSITION / TIMELINE_CHANGED) ile izlenir,
 *    (b) pozisyon 500 ms'de bir poll edilir (az yemek için yeterli),
 *    (c) çalma/duraklatma EVENTS_IS_PLAYING_CHANGED.
 *  - Şarkı değişince söz LRCLIB'den yeniden çekilir ([LyricsRepository] —
 *    Hilt inject; generation guard'ı geç cevabın eski şarkıya yazılmasını
 *    engeller).
 *
 * REV11 GÖREV F KURALLARI (2026-10-07, kullanıcı tespitleri):
 *  (a) SÖZÜ OLMAYAN ŞARKIDA PANEL GÖRÜNMEZ: pencere yalnız SENKRONİZE SÖZ
 *      AKARKEN görünür (görünürlük = currentLyrics != null). Söz yok /
 *      çalan yok / controller yok → pencere GIZLENIR (0x0 — dokunma alanı
 *      kalmaz); servis ve bildirim kalır, sözü olan şarkıda kendiliğinden
 *      geri gelir. Açılış çipi de söz VARKEN çizilir (PlayerScreen kural a).
 *  (b) PANEL BOYUTU SABİT: 300dp × 124dp — içerik uzunluğu boyutu değiştirmez
 *      (uzun satır ellipsize; "panel boyutu içerik satırına göre değişmesin").
 *  (c) RESIZE'DA PUNTO DA ÖLÇEKLENİR: ekran/yoğunluk değişiminde
 *      (onConfigurationChanged) genişlik ekrana kenetlenir, punto aynı oranda
 *      ölçeklenir ("pencere küçülüp yazı büyük kalmamalı"; 0.5..1.3 kenetli).
 *
 * Pencere davranışı (FloatingLyricsPanel karakteri):
 *  - Şeffaf koyu zemin (siyah %45 + beyaz %16 rim, 16dp köşe) —
 *    overlay_lyr_bg.
 *  - 3 satırlık görünür alan: AKTİF satır 21sp ExtraBold tema aksanı, üst/alt
 *    pasif satırlar 16sp Medium beyaz %82 (panelin stili).
 *  - HER YERİNDEN tutup sürükleme; bırakıldığı yerde kalır (ekran içine
 *    kenetlenir).
 *  - X: dokunuşta belirir, 1 sn sonra 0.3 sn'de solar; X'e dokunmak pencereyi
 *    kapatır (service durur). Görünmezken INVISIBLE olduğundan sürükleme
 *    gövdeye düşer — alan kaybı yok.
 *  - Tema aksanı [SettingsRepository] akışından canlı izlenir (aktif satır
 *    rengi anında değişir).
 */
@AndroidEntryPoint
class LyricsOverlayService : Service() {

    @Inject lateinit var lyricsRepository: LyricsRepository
    @Inject lateinit var settingsRepository: SettingsRepository

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** MediaController yalnız ana thread'de kurulanır/kullanılır. */
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var windowManager: WindowManager? = null
    private var rootView: ViewGroup? = null
    private var linesBlock: LinearLayout? = null
    private var linePrev: TextView? = null
    private var lineActive: TextView? = null
    private var lineNext: TextView? = null
    private var stateText: TextView? = null
    private var closeButton: ImageView? = null

    private var windowParams: WindowManager.LayoutParams? = null

    /** Servis ömürlük medya köprüsü (null = bağlanamadı/henüz bağlanmadı). */
    private var controller: MediaController? = null

    /** Tema aksanı (aktif satır rengi); overlay kurulmadan da tutulur. */
    @Volatile
    private var accentColor: Int = 0xFFFF7EB6.toInt()

    /** Son bilinen tema modu (overlay kurulmadan da tutulur). */
    @Volatile
    private var currentThemeMode: ThemeModeId = ThemeModeId.RED

    // Söz durumu
    private var currentLyrics: SyncedLyrics? = null
    private var shownLineIndex: Int = Int.MIN_VALUE
    /** Şarkı değişim anahtarı (mediaId|title) — aynı şarkıda refetch yok. */
    private var shownTrackKey: String? = null
    private val lyricsByVideoId = object : LinkedHashMap<String, SyncedLyrics>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SyncedLyrics>?): Boolean =
            size > LYRICS_CACHE_SIZE
    }
    private var lyricsJob: Job? = null
    private var controllerConnectJob: Job? = null
    private var networkRetryCallback: ConnectivityManager.NetworkCallback? = null
    private var networkRetryAttempted = false

    /** Faz geçişlerinde artar — geç dönen söz cevabı eski şarkıya yazılamaz. */
    private var generation: Int = 0

    // ~10 Hz akıcı söz ekstrapolasyonu (her vsync yerine 100 ms'de bir)
    private var basePositionMs: Long = 0L
    private var basePositionUptime: Long = 0L
    private var lastLyricsFrameUpdateMs: Long = 0L

    private val choreographerCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val c = controller
            val visible = rootView?.visibility == View.VISIBLE
            if (c == null || !c.isPlaying || currentLyrics == null || !visible) {
                // Görünür/çalıyor değilken zincir durur; callback yeniden post edilmez.
                lastLyricsFrameUpdateMs = 0L
                return
            }
            val now = SystemClock.uptimeMillis()
            if (now - lastLyricsFrameUpdateMs >= LYRICS_FRAME_UPDATE_MS) {
                lastLyricsFrameUpdateMs = now
                updateLyricsLines(basePositionMs + (now - basePositionUptime))
            }
            // Yalnızca görünür + çalarken bir sonraki kare istenir.
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    // Sürükleme durumu
    private var downRawX = 0f
    private var downRawY = 0f
    private var startWinX = 0
    private var startWinY = 0
    private var dragged = false
    private var touchSlop = 24

    // ---------------------------------------------------------------------
    // Yaşam döngüsü
    // ---------------------------------------------------------------------

    override fun onCreate() {
        super.onCreate()
        touchSlop = android.view.ViewConfiguration.get(this).scaledTouchSlop * 2
        createChannel()
        // Tema aksanı canlı akışı (RecognitionBubbleService deseni): tema
        // değişince aktif satırın rengi ANINDA değişir.
        serviceScope.launch {
            settingsRepository.settings.collect { s ->
                val mode = ThemeModeId.fromId(s.themeMode)
                currentThemeMode = mode
                mainHandler.post { applyThemeAccent(mode) }
            }
        }
        connectController()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // FGS sözleşmesi: startForegroundService çağıran herkes için ZORUNLU.
        startInForeground()

        if (intent?.action == ACTION_STOP) {
            // Bildirim "Kapat" aksiyonu: pencereyi X ile kapatmakla aynı anlama
            // gelir — service tamamen durur (overlay kurulmadan önce bitir).
            stopSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            // İzin yoksa overlay ekleyemeyiz — sessizce öl (Ayarlar akışı izni ister).
            stopSelf()
            return START_NOT_STICKY
        }
        ensureOverlay()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        generation++ // bekleyen söz cevaplarını geçersiz kıl
        lyricsJob?.cancel()
        lyricsJob = null
        controllerConnectJob?.cancel()
        controllerConnectJob = null
        clearNetworkRetry()
        networkRetryAttempted = false
        currentLyrics = null
        isPositionPolling = false
        mainHandler.removeCallbacks(positionPoll)
        Choreographer.getInstance().removeFrameCallback(choreographerCallback)
        mainHandler.removeCallbacksAndMessages(null)
        serviceScope.cancel()
        mainScope.cancel()
        // Controller yalnız ana thread'de bırakılır (onDestroy ana thread'dedir).
        runCatching { controller?.release() }
        controller = null
        removeOverlay()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // Overlay kurulumu (klasik View — WindowManager.addView)
    // ---------------------------------------------------------------------

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    private fun ensureOverlay() {
        if (rootView != null) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val inflated = LayoutInflater.from(this)
            .inflate(R.layout.overlay_lyrics, null) as ViewGroup
        rootView = inflated
        linesBlock = inflated.findViewById(R.id.overlay_lyr_lines)
        linePrev = inflated.findViewById(R.id.overlay_lyr_line_prev)
        lineActive = inflated.findViewById(R.id.overlay_lyr_line_active)
        lineNext = inflated.findViewById(R.id.overlay_lyr_line_next)
        stateText = inflated.findViewById(R.id.overlay_lyr_state)
        closeButton = inflated.findViewById(R.id.overlay_lyr_close)

        // Panel stili: aktif = ExtraBold (sans-serif-black ~900), pasif =
        // SemiBold (sans-serif-medium ~500, ağırlık görünür eşdeğeri).
        lineActive?.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL))
        linePrev?.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
        lineNext?.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
        stateText?.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
        lineActive?.setTextColor(accentColor)
        inflated.contentDescription = getString(R.string.overlay_lyr_root_cd)
        closeButton?.setOnClickListener {
            // TEK kapatma yolu: pencereyi ekrandan kaldır + service durur.
            stopSelf()
        }

        // DEVIR 28 (Madde 10): pencere genişliği ve yüksekliği wrap_content — dinamik daralan kompakt cam hap.
        windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (android.content.res.Resources.getSystem().displayMetrics.widthPixels * 0.15f).toInt()
            y = (android.content.res.Resources.getSystem().displayMetrics.heightPixels * 0.18f).toInt()
        }

        inflated.setOnTouchListener(dragTouchListener)

        // SÖZ GELDİĞİNDE görünür; ilk kurulumda GİZLİ eklenir.
        inflated.visibility = View.GONE
        inflated.alpha = 0f

        val added = runCatching { wm.addView(inflated, windowParams) }.isSuccess
        if (added) {
            // Gerçek ölçüler gelince yatay ortala (wrap_content genişlik).
            mainHandler.post {
                val root = rootView ?: return@post
                val p = windowParams ?: return@post
                val screenW = android.content.res.Resources.getSystem().displayMetrics.widthPixels
                val rootW = root.width.takeIf { it > 0 } ?: 160.dp
                p.x = ((screenW - rootW) / 2).coerceAtLeast(0)
                updateWindow()
            }
            // Mevcut durum hemen yansıt: söz VARKEN pencere açılır, yoksa GİZLİ kalır.
            if (currentLyrics != null && currentLyrics?.lines?.isNotEmpty() == true) {
                showLyricsBlock()
                setOverlayVisible(true)
            } else {
                showStateText(defaultStateText())
                setOverlayVisible(false)
            }
        } else {
            rootView = null
            stopSelf()
        }
    }

    // ---------------------------------------------------------------------
    // DEVIR 28 — Dinamik hap/kapsül boyutlandırma + görünürlük
    // ---------------------------------------------------------------------

    private fun applyFontScale() {
        lineActive?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14.5f)
        stateText?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
    }

    private fun setOverlayVisible(visible: Boolean) {
        val root = rootView ?: return
        val p = windowParams ?: return
        val targetVis = if (visible) View.VISIBLE else View.GONE
        val targetW = if (visible) WindowManager.LayoutParams.WRAP_CONTENT else 0
        val targetH = if (visible) WindowManager.LayoutParams.WRAP_CONTENT else 0

        val needUpdate = root.visibility != targetVis || p.width != targetW || p.height != targetH

        root.visibility = targetVis
        root.alpha = if (visible) 1f else 0f
        p.width = targetW
        p.height = targetH

        if (visible) {
            applyFontScale()
        }
        syncPositionPolling()

        if (needUpdate) {
            updateWindow()
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        mainHandler.post {
            val p = windowParams ?: return@post
            applyFontScale()
            p.x = clampX(p.x)
            p.y = clampY(p.y)
            updateWindow()
        }
    }

    private fun removeOverlay() {
        rootView?.let { root ->
            rootView = null
            runCatching { windowManager?.removeView(root) }
        }
        windowManager = null
        windowParams = null
    }

    private fun updateWindow() {
        val root = rootView ?: return
        val p = windowParams ?: return
        runCatching { windowManager?.updateViewLayout(root, p) }
    }

    private fun clampX(x: Int): Int {
        val screen = android.content.res.Resources.getSystem().displayMetrics.widthPixels
        val width = rootView?.width?.takeIf { it > 0 } ?: 160.dp
        return x.coerceIn(0, (screen - width).coerceAtLeast(0))
    }

    private fun clampY(y: Int): Int {
        val screen = android.content.res.Resources.getSystem().displayMetrics.heightPixels
        val height = rootView?.height?.takeIf { it > 0 } ?: 48.dp
        return y.coerceIn(0, (screen - height).coerceAtLeast(0))
    }

    // ---------------------------------------------------------------------
    // Dokunma: her yerinden tut + sürükle; X belirir/solar
    // ---------------------------------------------------------------------

    private val dragTouchListener = View.OnTouchListener { _, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                startWinX = windowParams?.x ?: 0
                startWinY = windowParams?.y ?: 0
                dragged = false
                showCloseThenFade()
                true
            }
            MotionEvent.ACTION_MOVE -> {
                val p = windowParams
                if (p == null) {
                    false
                } else {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragged && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragged = true
                    }
                    if (dragged) {
                        p.x = clampX(startWinX + dx.toInt())
                        p.y = clampY(startWinY + dy.toInt())
                        updateWindow()
                    }
                    true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // Bırakıldığı yerde kalır; X zaten fade sayacında.
                true
            }
            else -> false
        }
    }

    /** X: dokunuşta belirir, 1 sn sonra 0.3 sn'de solar (panel davranışı). */
    private fun showCloseThenFade() {
        val btn = closeButton ?: return
        mainHandler.removeCallbacks(closeFadeRunnable)
        btn.animate()?.cancel()
        btn.visibility = View.VISIBLE
        btn.alpha = 1f
        mainHandler.postDelayed(closeFadeRunnable, CONTROLS_HIDE_DELAY_MS)
    }

    private val closeFadeRunnable = Runnable {
        closeButton?.animate()
            ?.alpha(0f)
            ?.setDuration(300L)
            ?.withEndAction { closeButton?.visibility = View.INVISIBLE }
            ?.start()
    }

    // ---------------------------------------------------------------------
    // Medya köprüsü: servis ömürlük MediaController
    // ---------------------------------------------------------------------

    private fun connectController() {
        controllerConnectJob?.cancel()
        controllerConnectJob = mainScope.launch {
            // PlaybackService henüz yoksa veya koptuysa üstel geri çekilme ile yeniden bağlanır.
            var attempt = 0
            var delayMs = 1_000L
            while (attempt < CONTROLLER_CONNECT_RETRIES && controller == null) {
                try {
                    val token = SessionToken(
                        this@LyricsOverlayService,
                        ComponentName(this@LyricsOverlayService, PlaybackService::class.java),
                    )
                    val c = MediaController.Builder(this@LyricsOverlayService, token)
                        .setListener(controllerListener)
                        .buildAsync()
                        .await()
                    // Media3 1.4.1: MediaController.Listener Player olaylarını taşımaz —
                    // onEvents Player.Listener ile ayrıca eklenir (jar'dan doğrulandı).
                    c.addListener(playerListener)
                    controller = c
                    onMediaStateChanged()
                    syncPositionPolling()
                    return@launch
                } catch (c: CancellationException) {
                    throw c // WP-09 S1: iptal bağlantı denemesi sayılmaz
                } catch (t: Throwable) {
                    attempt++
                    if (attempt >= CONTROLLER_CONNECT_RETRIES) {
                        // Kuyruk boş / service yok: REV11 F kural (a) — pencere
                        // GİZLİ bekler (ekranda sözsüz panel yok).
                        mainHandler.post {
                            showStateText(defaultStateText())
                            setOverlayVisible(false)
                        }
                        // Bağlantı denemeleri tükendiğinde zombie overlay servisi olarak
                        // bellekte kalmamak için zamanında stopSelf() ile sonlandırılır.
                        android.util.Log.w("LyricsOverlay", "MediaController bağlantısı tükendi ($attempt deneme), servis sonlandırılıyor.")
                        stopSelf()
                    } else {
                        delay(delayMs)
                        delayMs = (delayMs * 2).coerceAtMost(8_000L) // Üstel geri çekilme (exponential backoff)
                    }
                }
            }
        }
    }

    /** Player olayları (şarkı geçişi/pozisyon durumu) — MediaController'a
     *  addListener ile bağlanır (MediaController.Listener bunları taşımaz). */
    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_IS_PLAYING_CHANGED,
                )
            ) {
                syncPositionPolling()
            }
            if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)) {
                val c = controller
                if (c != null && rootView?.visibility == View.VISIBLE) {
                    basePositionMs = c.currentPosition.coerceAtLeast(0)
                    basePositionUptime = SystemClock.uptimeMillis()
                    updateLyricsLines(basePositionMs)
                }
            }
            if (events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_IS_PLAYING_CHANGED,
                )
            ) {
                onMediaStateChanged()
            }
        }
    }

    private val controllerListener = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            // PlaybackService koptuğunda controller serbest bırakılır ve üstel geri çekilme
            // ile yeniden bağlanma tetiklenir; bağlanamazsa stopSelf() ile kapatılır.
            runCatching { controller.release() }
            this@LyricsOverlayService.controller = null
            mainHandler.post {
                showStateText(getString(R.string.overlay_lyr_not_playing))
                setOverlayVisible(false)
                syncPositionPolling()
            }
            connectController()
        }
    }

    /** Şarkı/çalma durumu değişimi: ana thread'de çağrılır (onEvents / connect). */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun onMediaStateChanged() {
        val c = controller ?: return
        val item = c.currentMediaItem
        if (item == null) {
            // Kuyruk boş: REV11 F kural (a) — pencere GİZLENİR ("söz penceresi
            // söz olmadan ekranda kalmaz"); servis kalır, çalan gelirse açılır.
            generation++
            lyricsJob?.cancel()
            lyricsJob = null
            clearNetworkRetry()
            currentLyrics = null
            shownLineIndex = Int.MIN_VALUE
            shownTrackKey = null
            showStateText(getString(R.string.overlay_lyr_not_playing))
            setOverlayVisible(false)
            return
        }
        val title = item.mediaMetadata.title?.toString()?.trim().orEmpty()
        val artist = item.mediaMetadata.artist?.toString()?.trim().orEmpty()
        clearNetworkRetry()
        val durationMs = c.duration.takeIf { it > 0 }
            ?: (item.mediaMetadata.durationMs ?: 0L)
        val key = "${item.mediaId}|$title"
        if (key == shownTrackKey) return // aynı şarkı: refetch yok, akış sürer
        shownTrackKey = key
        generation++
        val gen = generation
        networkRetryAttempted = false
        currentLyrics = null
        shownLineIndex = Int.MIN_VALUE
        // REV11 F: yeni şarkıya geçişte pencere ÖNCE gizlenir — söz bulunursa
        // açılır; bulunmazsa gizli kalır ("sözü olmayan şarkıda panel HİÇ
        // açılmasın" — geçiş anında eski şarkının sözleri gösterilmez).
        setOverlayVisible(false)
        showStateText(
            if (title.isBlank()) {
                "♪"
            } else {
                getString(R.string.overlay_lyr_track_fmt, title)
            },
        )
        lyricsJob?.cancel()
        clearNetworkRetry()
        cachedLyrics(item.mediaId)?.let { cached ->
            applyLyrics(cached, key)
            return
        }
        lyricsJob = serviceScope.launch {
            val result = lyricsRepository.fetchSyncedLyricsResult(
                videoId = item.mediaId,
                title = title,
                artist = artist,
                durationSec = durationMs / 1000,
            )
            if (gen != generation) return@launch
            mainHandler.post {
                if (gen != generation || key != shownTrackKey) return@post
                when (result) {
                    is com.ysiken.music.data.lyrics.LyricsLookupResult.Found -> {
                        cacheLyrics(item.mediaId, result.lyrics)
                        applyLyrics(result.lyrics, key)
                    }
                    com.ysiken.music.data.lyrics.LyricsLookupResult.NotFound ->
                        applyLyrics(null, key)
                    is com.ysiken.music.data.lyrics.LyricsLookupResult.NetworkError ->
                        waitForNetworkAndRetry(item.mediaId, title, artist, durationMs / 1000, gen, key)
                }
            }
        }
    }

    private fun waitForNetworkAndRetry(
        videoId: String,
        title: String,
        artist: String,
        durationSec: Long,
        gen: Int,
        key: String,
    ) {
        val connectivity = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val active = connectivity.activeNetwork
        val capabilities = active?.let(connectivity::getNetworkCapabilities)
        val hasInternet = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        if (hasInternet && networkRetryAttempted) return
        clearNetworkRetry()
        var retryStarted = false
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                mainHandler.post {
                    if (retryStarted) return@post
                    retryStarted = true
                    networkRetryAttempted = true
                    if (gen != generation || key != shownTrackKey) {
                        clearNetworkRetry()
                        return@post
                    }
                    clearNetworkRetry()
                    lyricsJob?.cancel()
                    lyricsJob = serviceScope.launch {
                        val result = lyricsRepository.fetchSyncedLyricsResult(
                            videoId = videoId,
                            title = title,
                            artist = artist,
                            durationSec = durationSec,
                        )
                        if (gen != generation) return@launch
                        mainHandler.post {
                            if (gen != generation || key != shownTrackKey) return@post
                            when (result) {
                                is com.ysiken.music.data.lyrics.LyricsLookupResult.Found -> {
                                    cacheLyrics(videoId, result.lyrics)
                                    applyLyrics(result.lyrics, key)
                                }
                                com.ysiken.music.data.lyrics.LyricsLookupResult.NotFound ->
                                    applyLyrics(null, key)
                                is com.ysiken.music.data.lyrics.LyricsLookupResult.NetworkError ->
                                    waitForNetworkAndRetry(videoId, title, artist, durationSec, gen, key)
                            }
                        }
                    }
                }
            }
        }
        networkRetryCallback = callback
        runCatching { connectivity.registerDefaultNetworkCallback(callback) }
            .onFailure {
                networkRetryCallback = null
                return
            }
        // Close the race where connectivity returns after the first check but before
        // registration; already-connected failures are not retried indefinitely.
        val currentNetwork = connectivity.activeNetwork
        val currentCapabilities = currentNetwork?.let(connectivity::getNetworkCapabilities)
        if (currentNetwork != null &&
            currentCapabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        ) {
            callback.onAvailable(currentNetwork)
        }
    }

    private fun cachedLyrics(videoId: String): SyncedLyrics? {
        if (videoId.isBlank()) return null
        return synchronized(lyricsByVideoId) { lyricsByVideoId[videoId] }
    }

    private fun cacheLyrics(videoId: String, lyrics: SyncedLyrics) {
        if (videoId.isBlank()) return
        synchronized(lyricsByVideoId) { lyricsByVideoId[videoId] = lyrics }
    }

    private fun clearNetworkRetry() {
        val callback = networkRetryCallback ?: return
        networkRetryCallback = null
        val connectivity = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { connectivity.unregisterNetworkCallback(callback) }
    }

    private var isPositionPolling = false

    private fun syncPositionPolling() {
        val c = controller
        val isVisible = rootView?.visibility == View.VISIBLE
        val isPlaying = c?.isPlaying == true
        if (c != null && isVisible && isPlaying) {
            if (!isPositionPolling) {
                isPositionPolling = true
                mainHandler.removeCallbacks(positionPoll)
                mainHandler.post(positionPoll)
            }
        } else {
            if (isPositionPolling) {
                isPositionPolling = false
                mainHandler.removeCallbacks(positionPoll)
                Choreographer.getInstance().removeFrameCallback(choreographerCallback)
            }
        }
    }

    /** 500 ms pozisyon tiki: aktif satırı hesaplar, ekstrapolasyon tabanını günceller.
     *  Overlay gizliyken veya müzik durmuşken binder okuması ve Looper uyanmasını durdurur. */
    private val positionPoll = object : Runnable {
        override fun run() {
            val c = controller
            val isVisible = rootView?.visibility == View.VISIBLE
            val isPlaying = c?.isPlaying == true
            if (c == null || !isVisible || !isPlaying) {
                isPositionPolling = false
                Choreographer.getInstance().removeFrameCallback(choreographerCallback)
                return
            }
            basePositionMs = c.currentPosition.coerceAtLeast(0)
            basePositionUptime = SystemClock.uptimeMillis()
            updateLyricsLines(basePositionMs)
            Choreographer.getInstance().removeFrameCallback(choreographerCallback)
            Choreographer.getInstance().postFrameCallback(choreographerCallback)
            mainHandler.postDelayed(this, POSITION_POLL_MS)
        }
    }

    // ---------------------------------------------------------------------
    // Görünüm güncelleme (ana thread)
    // ---------------------------------------------------------------------

    private fun applyLyrics(synced: SyncedLyrics?, key: String) {
        if (key != shownTrackKey) return // geç cevap: şarkı değişmiş
        if (synced == null || synced.lines.isEmpty()) {
            currentLyrics = null
            shownLineIndex = Int.MIN_VALUE
            showStateText(defaultStateText())
            setOverlayVisible(false)
            return
        }
        currentLyrics = synced
        shownLineIndex = Int.MIN_VALUE
        showLyricsBlock()
        setOverlayVisible(true)
        val pos = controller?.currentPosition?.coerceAtLeast(0) ?: 0L
        updateLyricsLines(pos)
    }

    private fun updateLyricsLines(positionMs: Long) {
        val lyrics = currentLyrics ?: return
        val effectivePosition = LyricsSyncController.effectivePosition(
            positionMs,
            LYRICS_SYNC_OFFSET_MS,
        )
        val idx = LyricsSyncController.lineIndexAt(
            lyrics.lines.map { it.timeMs },
            effectivePosition,
        )
        if (idx == shownLineIndex) return
        shownLineIndex = idx
        val lines = lyrics.lines
        if (idx < 0) {
            // İlk satırdan önce: aktif "…", ilk söz alt pasif satırda görünür.
            linePrev?.text = ""
            lineActive?.text = "…"
            lineNext?.text = lines.firstOrNull()?.text?.ifBlank { "…" }.orEmpty()
        } else {
            linePrev?.text = lines.getOrNull(idx - 1)?.text.orEmpty()
            lineActive?.text = lines[idx].text.ifBlank { "…" }
            lineNext?.text = lines.getOrNull(idx + 1)?.text.orEmpty()
        }
    }

    private fun showLyricsBlock() {
        linesBlock?.visibility = View.VISIBLE
        stateText?.visibility = View.GONE
    }

    private fun showStateText(text: String) {
        linesBlock?.visibility = View.GONE
        val state = stateText ?: return
        state.visibility = View.VISIBLE
        state.text = text
    }

    /** Kuyruk boş / çalan yok varsayılanı. */
    private fun defaultStateText(): String = getString(R.string.overlay_lyr_not_playing)

    /** Tema aksanı → aktif satır rengi (PASTEL #FF7EB6 / RETRO #FF007F). */
    private fun applyThemeAccent(mode: ThemeModeId) {
        accentColor = mode.accentArgb.toInt()
        lineActive?.setTextColor(accentColor)
    }

    // ---------------------------------------------------------------------
    // Bildirim (foreground): "Yüzer söz açık" + Kapat aksiyonu
    // ---------------------------------------------------------------------

    private fun startInForeground() {
        val notification = buildNotification()
        // REV9/G2 izin disiplini (RecognitionBubbleService ile aynı kök neden):
        // Android 14+ (API 34+) `microphone` FGS tipi için RECORD_AUDIO
        // startForeground ANINDA granted olmalıdır; aksi hâlde SecurityException
        // (taze kurulumda "Yüzen Altyazı" çipi çökmesi). Tip izne göre seçilir:
        // granted → SPECIAL_USE|MICROPHONE; değilse yalnız SPECIAL_USE — servis
        // yine de yüzer (bu pencere mikrofon KULLANMAZ; tip yalnız bildirim
        // doğrulaması içindir).
        val type = when {
            Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            else -> 0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        } catch (t: Throwable) {
            android.util.Log.w("LyricsOverlay", "startForeground failed: ${t.message}")
        }
    }

    private fun buildNotification(): Notification {
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, LyricsOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // RecognitionBubbleService bildirim dili: yalnız başlık + Kapat aksiyonu,
        // tık-navigasyonu yok.
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.overlay_lyr_notif_title))
            .addAction(0, getString(R.string.overlay_close_cd), stop)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.overlay_lyr_notif_channel),
            NotificationManager.IMPORTANCE_LOW,
        )
        channel.description = getString(R.string.overlay_lyr_notif_channel_desc)
        manager.createNotificationChannel(channel)
    }

    private val Int.dp: Int
        get() = (this * resources.displayMetrics.density).toInt()

    companion object {
        const val CHANNEL_ID = "ysiken_lyrics_overlay"
        const val NOTIFICATION_ID = 4712
        const val ACTION_START = "com.ysiken.music.action.LYRICS_OVERLAY_START"
        const val ACTION_STOP = "com.ysiken.music.action.LYRICS_OVERLAY_STOP"

        /** Ses gecikmesini ve vokal başlangıç gecikmesini telafi eden lookahead ofseti (+250ms). */
        const val LYRICS_SYNC_OFFSET_MS = LyricsSyncController.DEFAULT_OFFSET_MS

        /** Pozisyon poll aralığı (az yemek için 500 ms yeterli). */
        private const val POSITION_POLL_MS = 500L

        /** Söz satırı ekstrapolasyon güncellemesi: ~10 Hz (her vsync değil). */
        private const val LYRICS_FRAME_UPDATE_MS = 100L
        private const val CONTROLS_HIDE_DELAY_MS = 1_000L
        private const val LYRICS_CACHE_SIZE = 20
        private const val CONTROLLER_CONNECT_RETRIES = 3
        private const val CONTROLLER_RETRY_DELAY_MS = 3_000L

        // REV11 Görev F — sabit boyut / punto ölçeği sabitleri (kural b+c)
        const val BASE_OVERLAY_WIDTH_DP = 300f
        const val BASE_OVERLAY_HEIGHT_DP = 124f
        const val MIN_OVERLAY_WIDTH_DP = 200f
        const val MIN_FONT_SCALE = 0.5f
        const val MAX_FONT_SCALE = 1.3f
        /** Ekran genişliğinin bu payını aşmayan pencere. */
        const val MAX_SCREEN_FRACTION = 0.86f

        /**
         * Yüzer söz penceresini başlatır: "Yüzen Altyazı" çipi ARTIK bunu
         * çağırır (eski akış: in-app FloatingLyricsPanel açılıyordu — o panel
         * PlayerSheet ile gittiği için sözleşmeyi çiğniyordu).
         */
        fun start(context: Context) {
            val intent = Intent(context, LyricsOverlayService::class.java)
                .setAction(ACTION_START)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (t: Throwable) {
                android.util.Log.w("LyricsOverlay", "startForegroundService failed: ${t.message}")
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LyricsOverlayService::class.java))
        }
    }
}

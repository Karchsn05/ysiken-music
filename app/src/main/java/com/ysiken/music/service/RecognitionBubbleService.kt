package com.ysiken.music.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.ysiken.music.R
import com.ysiken.music.core.common.LyricsSyncController
import com.ysiken.music.core.network.InnertubeClient
import com.ysiken.music.data.lyrics.LyricsRepository
import com.ysiken.music.data.lyrics.SyncedLyrics
import com.ysiken.music.data.recognition.Errors
import com.ysiken.music.data.recognition.RecognizedTrack
import com.ysiken.music.data.recognition.RecognitionHistoryRepository
import com.ysiken.music.data.recognition.recognizedTargetId
import com.ysiken.music.data.recognition.SongRecognitionManager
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.hypot

/**
 * SİMGE-ONLY (kullanıcı revizyonu 2026-10-06) — Yüzen tanıma simgesi:
 *  - EKRANDA YALNIZ LOGO İKONU (44dp) yüzer: cam daire, glow halkası ve dönen
 *    çember (spinner) kaldırıldı — simgeyi çevreleyen hiçbir görsel katman yok.
 *  - TEMA RENGİ: programatik boyama (Görev E) — ic_logo_glyph altta,
 *    ic_logo_hand aksanla SrcIn tint ÜSTTE (REV11 E 2026-10-07: katman sırası
 *    orijinal ic_logo.xml ile aynılandı); her paletten (yeni dahil)
 *    ThemeModeId.accentArgb gelir; Ayarlar'da tema değişince simge ANINDA
 *    değişir (applyThemeAccent eski glow görevini ikon seçimine çevirdi).
 *  - NABIZ yalnız TANIMA SIRASINDA: boşta simge sabit durur (pulse YOK); dinleme
 *    başlayınca scale 1.0 → 1.12 nabız, bırakınca durur. Dinleme göstergesi budur.
 *  - Ekranda ORTADA DURAMAZ: parmak bırakılınca en yakın sol/sağ kenara yumuşak
 *    mıknatıs; hızlı FIRLATMADA momentum ile kenara dinamik gönderilir.
 *  - Kapatma: sürüklerken alt-ortada X hedefi belirir — simgeyi hedefe
 *    sürükleyip bırakınca kapanır. (Eski basılı-tut=kapat kaldırıldı.)
 *  - SÖZ AKIŞI İPTAL (kullanıcı kararı): sonuç yalnız ufak rozet — kapak +
 *    şarkı adı (+ sanatçı). LyricsRepository hattı tamamen kaldırıldı.
 *  - Bildirim: yalnız "Baloncuk açık" + Kapat aksiyonu; içeriğe tap navigasyonu yok.
 *
 * Tanıma: mevcut [SongRecognitionManager] (kayıt → imza → Shazam). Kayıt:
 * tanınan HER şarkı [RecognitionHistoryRepository] ile "Sesle Bulunanlar"a girer.
 */
@AndroidEntryPoint
class RecognitionBubbleService : Service() {

    @Inject lateinit var recognitionManager: SongRecognitionManager
    @Inject lateinit var historyRepository: RecognitionHistoryRepository
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var innertubeClient: InnertubeClient
    @Inject lateinit var lyricsRepository: LyricsRepository
    @Inject lateinit var session: RecognitionSession

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var windowManager: WindowManager? = null
    private var rootView: android.view.ViewGroup? = null
    private var bubbleIcon: ImageView? = null
    private var bubbleContainer: FrameLayout? = null
    private var resultRoot: FrameLayout? = null
    private var resultThumb: ImageView? = null
    private var resultTitle: TextView? = null
    private var resultArtist: TextView? = null
    private var resultInfoBlock: LinearLayout? = null
    private var resultClose: ImageView? = null
    private var lyricsBlock: LinearLayout? = null
    private var lyricsActive: TextView? = null
    private var lyricsNext: TextView? = null
    private var isCloseButtonVisible: Boolean = false
    private var hideCloseButtonRunnable: Runnable? = null

    /** Simge varyantı için son bilinen tema (overlay kurulmadan önce de tutulur). */
    @Volatile
    private var currentThemeMode: ThemeModeId = ThemeModeId.RED

    /** Sürükleme sırasında görünen alt-orta kapatma hedefi (ayrı window). */
    private var closeTarget: FrameLayout? = null
    private var closeTargetParams: WindowManager.LayoutParams? = null
    private var closeTargetVisible = false
    private var closeTargetArmed = false

    private lateinit var windowParams: WindowManager.LayoutParams

    private var pulseAnimator: ValueAnimator? = null
    private var settleAnimator: ValueAnimator? = null
    private var velocityTracker: android.view.VelocityTracker? = null

    /** Faz geçişlerinde artar — geç asenkron devam eden işlerin (kapak, kayıt)
     *  eski faza yazmasını engeller (yarış guard'ı). */
    private var generation: Int = 0
    private var recognizeJob: Job? = null
    private var lyricsJob: Job? = null
    private var lyricsFlowJob: Job? = null
    private var lastRecognizedVideoId: String? = null
    private var resultShownTimestamp: Long = 0L
    private var recognizedMatchOffsetMs: Long = 0L

    // Sürükleme/dokunma durumu
    private var downRawX = 0f
    private var downRawY = 0f
    private var startWinX = 0
    private var startWinY = 0
    private var dragged = false
    private var touchSlop = 24

    override fun onCreate() {
        super.onCreate()
        session.serviceRunning.value = true
        touchSlop = android.view.ViewConfiguration.get(this).scaledTouchSlop * 2
        createChannel()
        // Tema akışı: tema değişince simge varyantı (ikon) anında yenilenir.
        serviceScope.launch {
            settingsRepository.settings.collect { s ->
                val mode = ThemeModeId.fromId(s.themeMode)
                currentThemeMode = mode
                mainHandler.post { applyThemeAccent(mode) }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // FGS sözleşmesi: startForegroundService çağıran herkes için ZORUNLU.
        startInForeground()

        if (!Settings.canDrawOverlays(this)) {
            // İzin yoksa overlay ekleyemeyiz — sessizce öl (Ayarlar akışı izni ister).
            stopSelf()
            return START_NOT_STICKY
        }
        ensureOverlay()

        when (intent?.action) {
            ACTION_STOP -> stopSelf()
            ACTION_START_RECOGNITION -> startRecognition(preferHeadphone = false)
            ACTION_RECOGNIZE_MIC -> startRecognition(preferHeadphone = false)
            ACTION_RECOGNIZE_HEADPHONE -> startRecognition(preferHeadphone = true)
            else -> Unit // düz başlatma: baloncuk boşta bekler
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        generation++ // bekleyen tüm asenkron yazımları geçersiz kıl
        session.serviceRunning.value = false
        session.setIdle()
        recognizeJob?.cancel()
        recognizeJob = null
        lyricsJob?.cancel()
        lyricsJob = null
        lyricsFlowJob?.cancel()
        lyricsFlowJob = null
        pulseAnimator?.cancel()
        settleAnimator?.cancel()
        velocityTracker?.recycle()
        velocityTracker = null
        mainHandler.removeCallbacksAndMessages(null)
        serviceScope.cancel()
        removeOverlay()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        // Doğruluk: baloncuk öldüyse Ayarlar anahtarı da kapanmalı (switch ↔ gerçek durum).
        runCatching { settingsRepository.setFloatingRecognition(false) }
            .onFailure { android.util.Log.w("RecognitionBubble", "floatingRecognition kapatılamadı: ${it.message}") } // WP-09 S2: servis ölürken tercih uyumu sessiz kalmaz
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

        val inflated = android.view.LayoutInflater.from(this)
            .inflate(R.layout.overlay_recognition, null) as android.view.ViewGroup
        rootView = inflated
        bubbleIcon = inflated.findViewById(R.id.bubble_icon)
        bubbleContainer = inflated.findViewById(R.id.bubble_icon_container)
        resultRoot = inflated.findViewById(R.id.result_root)
        resultThumb = inflated.findViewById(R.id.result_thumb)
        resultTitle = inflated.findViewById(R.id.result_title)
        resultArtist = inflated.findViewById(R.id.result_artist)
        resultInfoBlock = inflated.findViewById(R.id.result_info_block)
        resultClose = inflated.findViewById(R.id.result_close)
        lyricsBlock = inflated.findViewById(R.id.result_lyrics_block)
        lyricsActive = inflated.findViewById(R.id.result_lyrics_active)
        lyricsNext = inflated.findViewById(R.id.result_lyrics_next)

        resultRoot?.setOnClickListener { handleCardClick() }
        resultClose?.setOnClickListener { closeCard() }
        // Overlay kurulmadan tema akışı gelmiş olabilir — ikonu son bilinen
        // temayla hemen hizala (XML default'u PASTEL'dir).
        applyThemeAccent(currentThemeMode)

        val metrics = android.content.res.Resources.getSystem().displayMetrics
        windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Sağ kenara yakın başlar (kenar mıknatısı düzeni).
            x = (metrics.widthPixels - 80.dp).coerceIn(0, metrics.widthPixels)
            y = metrics.heightPixels / 5
        }

        bubbleContainer?.setOnTouchListener(bubbleTouchListener)

        val added = runCatching { wm.addView(inflated, windowParams) }.isSuccess
        if (added) {
            ensureCloseTarget(wm)
            showIdleUi()
        } else {
            // Overlay ekleme reddedildi (izin araya çekilmiş olabilir) — sessizce öl.
            rootView = null
            stopSelf()
        }
    }

    /** Alt-orta kapatma hedefi: sürükleme sırasında belirir, dokunma ALMAZ. */
    private fun ensureCloseTarget(wm: WindowManager) {
        if (closeTarget != null) return
        val metrics = android.content.res.Resources.getSystem().displayMetrics
        val view = FrameLayout(this).apply {
            clipChildren = false
            val icon = ImageView(this@RecognitionBubbleService).apply {
                setImageResource(R.drawable.overlay_ic_close)
                setContentDescriptionCompat()
                layoutParams = FrameLayout.LayoutParams(24.dp, 24.dp, Gravity.CENTER)
            }
            addView(icon)
            visibility = View.GONE
            alpha = 0f
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = 64.dp
        }
        closeTarget = view
        closeTargetParams = params
        runCatching { wm.addView(view, params) }
    }

    private fun ImageView.setContentDescriptionCompat() {
        contentDescription = getString(R.string.overlay_drag_close_cd)
    }

    private fun removeOverlay() {
        rootView?.let { root ->
            rootView = null
            runCatching { windowManager?.removeView(root) }
        }
        closeTarget?.let { target ->
            closeTarget = null
            runCatching { windowManager?.removeView(target) }
        }
        windowManager = null
    }

    private fun updateWindow() {
        val root = rootView ?: return
        runCatching { windowManager?.updateViewLayout(root, windowParams) }
    }

    private fun setCloseTargetVisible(visible: Boolean) {
        val target = closeTarget ?: return
        if (closeTargetVisible == visible) return
        closeTargetVisible = visible
        mainHandler.post {
            target.animate()
                .alpha(if (visible) 1f else 0f)
                .scaleX(if (visible) 1f else 0.7f)
                .scaleY(if (visible) 1f else 0.7f)
                .setDuration(160L)
                .start()
        }
    }

    /** Baloncuk merkezi X hedef bölgesinde mi? */
    private fun isOverCloseTarget(): Boolean {
        val target = closeTarget ?: return false
        val targetParams = closeTargetParams ?: return false
        val screen = android.content.res.Resources.getSystem().displayMetrics
        val targetCenterY = screen.heightPixels - 64.dp - (target.height.takeIf { it > 0 } ?: 56.dp) / 2
        val bubbleW = rootView?.width?.takeIf { it > 0 } ?: 44.dp
        val bubbleH = rootView?.height?.takeIf { it > 0 } ?: 44.dp
        val bubbleCenterX = windowParams.x + bubbleW / 2f
        val bubbleCenterY = windowParams.y + bubbleH / 2f
        val hitRadius = 56.dp + bubbleW / 2f
        return hypot(
            (bubbleCenterX - screen.widthPixels / 2f).toDouble(),
            (bubbleCenterY - targetCenterY).toDouble(),
        ) <= hitRadius
    }

    private fun markCloseTargetArmed(armed: Boolean) {
        if (closeTargetArmed == armed) return
        closeTargetArmed = armed
        closeTarget?.animate()
            ?.scaleX(if (armed) 1.18f else 1f)
            ?.scaleY(if (armed) 1.18f else 1f)
            ?.setDuration(120L)
            ?.start()
    }

    // ---------------------------------------------------------------------
    // Dokunma: sürükle + fırlat + kenar mıknatısı + X hedefine bırak = kapat
    // ---------------------------------------------------------------------

    private val bubbleTouchListener = View.OnTouchListener { _, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                startWinX = windowParams.x
                startWinY = windowParams.y
                dragged = false
                settleAnimator?.cancel()
                velocityTracker?.recycle()
                velocityTracker = android.view.VelocityTracker.obtain()
                velocityTracker?.addMovement(event)
                // Dokunuş squash tepkisi (nabız anında durur).
                pulseAnimator?.cancel()
                bubbleContainer?.animate()?.scaleX(0.92f)?.scaleY(0.92f)?.setDuration(90L)?.start()
                true
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragged && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    dragged = true
                    setCloseTargetVisible(true)
                }
                if (dragged) {
                    windowParams.x = clampX(startWinX + dx.toInt())
                    windowParams.y = clampY(startWinY + dy.toInt())
                    updateWindow()
                    val armed = isOverCloseTarget()
                    markCloseTargetArmed(armed)
                }
                true
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                val vy = velocityTracker?.yVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null
                bubbleContainer?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(90L)?.start()
                if (!dragged) {
                    // Tek dokunuş: tanı / iptal (kapatma YOK — kapatma X hedefiyle).
                    onBubbleTapped()
                } else if (closeTargetArmed && isOverCloseTarget()) {
                    dismissWithCloseTarget()
                    return@OnTouchListener true
                } else {
                    setCloseTargetVisible(false)
                    markCloseTargetArmed(false)
                    releaseBubbleWithPhysics(vx, vy)
                }
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.recycle()
                velocityTracker = null
                setCloseTargetVisible(false)
                markCloseTargetArmed(false)
                bubbleContainer?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(90L)?.start()
                true
            }
            else -> false
        }
    }

    private fun onBubbleTapped() {
        android.util.Log.d("RecognitionBubble", "onBubbleTapped: current phase=${session.state.value.phase}")
        when (session.state.value.phase) {
            RecognitionSession.Phase.IDLE -> startRecognition(preferHeadphone = false)
            RecognitionSession.Phase.LISTENING -> cancelRecognition()
            RecognitionSession.Phase.HEADPHONE_PROMPT -> triggerHeadphoneCapture()
            else -> openRecognizedTrackInApp()
        }
    }

    private fun handleCardClick() {
        if (session.state.value.phase == RecognitionSession.Phase.HEADPHONE_PROMPT) {
            triggerHeadphoneCapture()
            return
        }
        if (lyricsBlock?.visibility == View.VISIBLE) {
            if (!isCloseButtonVisible) {
                showCloseButton()
            } else {
                openRecognizedTrackInApp()
            }
        } else {
            openRecognizedTrackInApp()
        }
    }

    private fun showCloseButton() {
        isCloseButtonVisible = true
        val closeBtn = resultClose ?: return
        closeBtn.animate()?.cancel()
        closeBtn.visibility = View.VISIBLE
        closeBtn.alpha = 0f
        closeBtn.scaleX = 0.8f
        closeBtn.scaleY = 0.8f
        closeBtn.animate()
            ?.alpha(1f)
            ?.scaleX(1f)
            ?.scaleY(1f)
            ?.setDuration(180L)
            ?.start()

        hideCloseButtonRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable { hideCloseButton() }
        hideCloseButtonRunnable = runnable
        mainHandler.postDelayed(runnable, 4000L)
    }

    private fun hideCloseButton() {
        isCloseButtonVisible = false
        val closeBtn = resultClose ?: return
        closeBtn.animate()?.cancel()
        closeBtn.animate()
            ?.alpha(0f)
            ?.scaleX(0.8f)
            ?.scaleY(0.8f)
            ?.setDuration(180L)
            ?.withEndAction {
                closeBtn.visibility = View.GONE
            }
            ?.start()
    }

    /** Bırakış fiziği: hızlı fırlatmada momentum ile kenara dinamik gönderim,
     *  aksi halde en yakın sol/sağ kenara yumuşak mıknatıs — ORTADA DURAMAZ. */
    private fun releaseBubbleWithPhysics(vx: Float, vy: Float) {
        val screen = android.content.res.Resources.getSystem().displayMetrics
        val width = rootView?.width?.takeIf { it > 0 } ?: 44.dp
        val height = rootView?.height?.takeIf { it > 0 } ?: 44.dp
        val margin = EDGE_MARGIN.dp
        val targetX = if (abs(vx) >= FLING_MIN_PX_PER_S) {
            if (vx > 0) screen.widthPixels - width - margin else margin
        } else {
            val centerX = windowParams.x + width / 2f
            if (centerX < screen.widthPixels / 2f) margin else screen.widthPixels - width - margin
        }
        val targetY: Int = if (abs(vx) >= FLING_MIN_PX_PER_S) {
            // Fırlatma: dikey konum hız oranıyla taşınır (dinamik his).
            (windowParams.y + (vy * FLING_DURATION_MS / 1000f * 0.55f).toInt())
        } else {
            windowParams.y
        }
        animateBubbleTo(
            targetX.coerceIn(0, (screen.widthPixels - width).coerceAtLeast(0)),
            targetY.coerceIn(0, (screen.heightPixels - height).coerceAtLeast(0)),
            overshoot = abs(vx) < FLING_MIN_PX_PER_S,
        )
    }

    private fun animateBubbleTo(targetX: Int, targetY: Int, overshoot: Boolean) {
        settleAnimator?.cancel()
        val startX = windowParams.x
        val startY = windowParams.y
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (overshoot) 260L else FLING_DURATION_MS
            interpolator = if (overshoot) OvershootInterpolator(0.9f) else DecelerateInterpolator(1.2f)
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                windowParams.x = (startX + (targetX - startX) * t).toInt()
                windowParams.y = (startY + (targetY - startY) * t).toInt()
                updateBubbleOrientation()
                updateWindow()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    windowParams.x = targetX
                    windowParams.y = targetY
                    updateBubbleOrientation()
                    updateWindow()
                    startPulse()
                }
            })
        }
        settleAnimator = anim
        anim.start()
    }

    /** Ekranın solunda mı sağında mı olduğuna göre kutucuğun simgeye göre yönünü uyarlar (LTR/RTL). */
    private fun updateBubbleOrientation() {
        val root = rootView ?: return
        if (resultRoot?.visibility != View.VISIBLE) {
            root.layoutDirection = View.LAYOUT_DIRECTION_LTR
            return
        }
        val screen = resources.displayMetrics.widthPixels
        val width = root.width.takeIf { it > 0 } ?: (bubbleContainer?.width?.takeIf { it > 0 } ?: 44.dp)
        val isLeft = (windowParams.x + width / 2) < (screen / 2)
        root.layoutDirection = if (isLeft) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
        resultRoot?.layoutDirection = View.LAYOUT_DIRECTION_LTR
    }

    /** X hedefine bırakıldı: küçülerek kaybol + kapat. */
    private fun dismissWithCloseTarget() {
        setCloseTargetVisible(false)
        markCloseTargetArmed(false)
        pulseAnimator?.cancel()
        bubbleContainer?.animate()
            ?.scaleX(0f)?.scaleY(0f)?.alpha(0f)
            ?.setDuration(180L)
            ?.withEndAction { stopSelf() }
            ?.start()
    }

    private fun clampX(x: Int): Int {
        val screen = android.content.res.Resources.getSystem().displayMetrics.widthPixels
        val width = rootView?.width?.takeIf { it > 0 } ?: (44.dp)
        return x.coerceIn(0, (screen - width).coerceAtLeast(0))
    }

    private fun clampY(y: Int): Int {
        val screen = android.content.res.Resources.getSystem().displayMetrics.heightPixels
        val height = rootView?.height?.takeIf { it > 0 } ?: (44.dp)
        return y.coerceIn(0, (screen - height).coerceAtLeast(0))
    }

    // ---------------------------------------------------------------------
    // Nabız animasyonu + tema ikonu
    // ---------------------------------------------------------------------

    /** Nabız YALNIZ TANIMA SIRASINDA (kullanıcı kararı): boşta simge SABİT
     *  durur (scale 1.0, animator kurulmaz); dinleme başlayınca scale
     *  1.0 → 1.12 nabız, bırakınca durur. Glow/spinner kaldırıldığı için
     *  dinleme göstergesi yalnız budur. */
    private fun startPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        val icon = bubbleIcon ?: return
        val container = bubbleContainer ?: return
        icon.animate()?.cancel()
        container.animate()?.cancel()
        icon.scaleX = 1f
        icon.scaleY = 1f
        container.scaleX = 1f
        container.scaleY = 1f
        if (session.state.value.phase != RecognitionSession.Phase.LISTENING) return
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 550L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = DecelerateInterpolator(1.2f)
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                val scale = 1f + 0.10f * t // 1.0 → 1.10 nabız
                container.scaleX = scale
                container.scaleY = scale
            }
        }
        pulseAnimator = anim
        anim.start()
    }

    /** Tema aksanı → programatik logo boyama (Görev E, 2026-10-06): artık
     *  palet-başına ikon varyantı YOK — ic_logo_hand (beyaz dolgu) aksanla
     *  SrcIn boyanır, glyph (beyaz üçgen) katmanı boyanmaz. NOT: MULTIPLY DEĞİL —
     *  PorterDuff alpha birleşimi transparent alanları aksanla doldurup
     *  logonun arkasında renkli kare üretir (rev5/d00 kullanıcı bulgusu);
     *  SrcIn transparent'ı 0 alpha'da tutar (yalnız el silueti boyanır).
     *  Yeni palet eklemek vektör XML İSTEMEZ; accentArgb'den otomatik
     *  gelir. Tema değişince ANINDA yeniden boyar.
     *  REV11 Görev E (2026-10-07) — KATMAN SIRALASI DÜZELTİLDİ (kullanıcı:
     *  "katman sıralaması ters"): LayerDrawable İLK üyeyi ALTA çizer. Orijinal
     *  ic_logo.xml'de üçgen önce, el sonra çizilir (elin parmağı üçgeni örter).
     *  Eski arrayOf(hand, glyph) sırası üçgeni elin ÜSTÜNE biniyordu → artık
     *  arrayOf(glyph, hand): üçgen altta, el üstte. */
    private fun applyThemeAccent(mode: ThemeModeId) {
        currentThemeMode = mode
        lyricsActive?.setTextColor(mode.accentArgb.toInt())
        val icon = bubbleIcon ?: return
        val glyph = androidx.core.content.ContextCompat.getDrawable(this, R.drawable.ic_logo_glyph)
            ?.mutate() ?: return
        val handFill = androidx.core.content.ContextCompat.getDrawable(this, R.drawable.ic_logo_hand_fill)
            ?.mutate() ?: return
        handFill.setTintMode(android.graphics.PorterDuff.Mode.SRC_IN)
        handFill.setTint(mode.accentArgb.toInt())
        val handOutline = androidx.core.content.ContextCompat.getDrawable(this, R.drawable.ic_logo_hand_outline)
            ?.mutate() ?: return
        icon.setImageDrawable(android.graphics.drawable.LayerDrawable(arrayOf(glyph, handFill, handOutline)))
    }

    // ---------------------------------------------------------------------
    // Faz görünümü (ana thread)
    // ---------------------------------------------------------------------

    private fun showIdleUi() {
        updateForegroundServiceType(isRecording = false)
        bubbleContainer?.visibility = View.VISIBLE
        bubbleIcon?.visibility = View.VISIBLE
        resultRoot?.visibility = View.GONE
        resultInfoBlock?.visibility = View.VISIBLE
        resultInfoBlock?.alpha = 1f
        resultInfoBlock?.translationY = 0f
        lyricsBlock?.visibility = View.GONE
        lyricsJob?.cancel()
        lyricsFlowJob?.cancel()
        lyricsJob = null
        lyricsFlowJob = null
        rootView?.layoutDirection = View.LAYOUT_DIRECTION_LTR

        hideCloseButtonRunnable?.let { mainHandler.removeCallbacks(it) }
        hideCloseButtonRunnable = null
        isCloseButtonVisible = false
        resultClose?.animate()?.cancel()
        resultClose?.visibility = View.GONE
        resultClose?.alpha = 1f
        resultClose?.scaleX = 1f
        resultClose?.scaleY = 1f

        val screen = resources.displayMetrics.widthPixels
        val margin = EDGE_MARGIN.dp
        val bubbleSize = 44.dp
        if (windowParams.x > screen / 2) {
            windowParams.x = screen - bubbleSize - margin
        } else {
            windowParams.x = margin
        }

        bubbleContainer?.animate()?.cancel()
        bubbleContainer?.scaleX = 1f
        bubbleContainer?.scaleY = 1f
        bubbleContainer?.alpha = 1f
        bubbleIcon?.animate()?.cancel()
        bubbleIcon?.scaleX = 1f
        bubbleIcon?.scaleY = 1f
        bubbleIcon?.alpha = 1f
        mainHandler.post {
            updateWindow()
            startPulse()
        }
    }

    private fun showListeningUi() {
        updateForegroundServiceType(isRecording = true)
        bubbleContainer?.visibility = View.VISIBLE
        bubbleIcon?.visibility = View.VISIBLE
        resultRoot?.visibility = View.GONE
        resultInfoBlock?.visibility = View.VISIBLE
        lyricsBlock?.visibility = View.GONE
        mainHandler.post { startPulse() }
    }

    private fun showResultUi(track: RecognizedTrack, gen: Int, songPositionAtResultMs: Long = 0L) {
        pulseAnimator?.cancel()
        resultShownTimestamp = android.os.SystemClock.uptimeMillis()
        recognizedMatchOffsetMs = songPositionAtResultMs
        bubbleContainer?.visibility = View.VISIBLE
        bubbleIcon?.visibility = View.VISIBLE
        resultRoot?.visibility = View.VISIBLE
        resultInfoBlock?.visibility = View.VISIBLE
        resultInfoBlock?.alpha = 1f
        resultInfoBlock?.translationY = 0f
        resultTitle?.text = track.title
        resultArtist?.text = track.artist
        resultThumb?.animate()?.cancel()
        resultThumb?.visibility = View.VISIBLE
        resultThumb?.alpha = 1f
        resultThumb?.scaleX = 1f
        resultThumb?.scaleY = 1f
        resultThumb?.setImageResource(R.drawable.widget_ic_note)
        lyricsBlock?.visibility = View.GONE
        lyricsBlock?.alpha = 0f
        lyricsBlock?.translationY = 0f

        hideCloseButtonRunnable?.let { mainHandler.removeCallbacks(it) }
        hideCloseButtonRunnable = null
        isCloseButtonVisible = false
        resultClose?.animate()?.cancel()
        resultClose?.visibility = View.VISIBLE
        resultClose?.alpha = 1f
        resultClose?.scaleX = 1f
        resultClose?.scaleY = 1f

        val screen = resources.displayMetrics.widthPixels
        val margin = EDGE_MARGIN.dp
        rootView?.measure(
            View.MeasureSpec.makeMeasureSpec((screen - margin * 2).coerceAtLeast(0), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val totalW = rootView?.measuredWidth?.takeIf { it > 0 } ?: 300.dp
        val isRight = windowParams.x > screen / 2
        if (isRight) {
            windowParams.x = (screen - totalW - margin).coerceAtLeast(margin)
        } else {
            windowParams.x = margin
        }
        updateBubbleOrientation()

        val cardW = resultRoot?.measuredWidth?.takeIf { it > 0 }?.toFloat() ?: (totalW - 44.dp).toFloat()
        val cardH = resultRoot?.measuredHeight?.takeIf { it > 0 }?.toFloat() ?: 44.dp.toFloat()
        resultRoot?.pivotX = if (isRight) cardW else 0f
        resultRoot?.pivotY = cardH / 2f
        resultRoot?.scaleX = 0.4f
        resultRoot?.scaleY = 0.4f
        resultRoot?.alpha = 0f
        resultRoot?.animate()
            ?.scaleX(1f)?.scaleY(1f)?.alpha(1f)
            ?.setDuration(240L)
            ?.setInterpolator(OvershootInterpolator(1.05f))
            ?.start()
        updateWindow()
        track.artworkUrl?.let { url -> loadArtwork(url, gen) }
    }

    private fun showLyrics(synced: SyncedLyrics, gen: Int) {
        if (gen != generation || resultRoot?.visibility != View.VISIBLE) return
        val block = lyricsBlock ?: return
        val info = resultInfoBlock ?: return

        hideCloseButtonRunnable?.let { mainHandler.removeCallbacks(it) }
        hideCloseButtonRunnable = null
        isCloseButtonVisible = false
        resultClose?.animate()?.cancel()
        resultClose?.visibility = View.GONE
        resultClose?.alpha = 0f

        // 1.5 sn sonra sol taraftaki albüm kapağı yumuşakça kaybolur; kutucuk sabit boyutunu (260dp) korur
        resultThumb?.animate()
            ?.alpha(0f)
            ?.scaleX(0.7f)
            ?.scaleY(0.7f)
            ?.setDuration(200L)
            ?.withEndAction {
                if (gen == generation) {
                    resultThumb?.visibility = View.GONE
                    resultThumb?.alpha = 1f
                    resultThumb?.scaleX = 1f
                    resultThumb?.scaleY = 1f
                }
            }
            ?.start()

        // 1.5 sn sonra dinamik morphing animasyonu:
        // Şarkı adı yukarı kayıp kaybolur, şarkı sözü paneli aşağıdan süzülerek yerine geçer
        info.animate()
            ?.alpha(0f)
            ?.translationY(-14f)
            ?.setDuration(220L)
            ?.setInterpolator(android.view.animation.AccelerateInterpolator())
            ?.withEndAction {
                if (gen == generation) {
                    info.visibility = View.GONE
                    info.alpha = 1f
                    info.translationY = 0f
                }
            }
            ?.start()

        block.visibility = View.VISIBLE
        block.alpha = 0f
        block.translationY = 14f
        block.animate()
            ?.alpha(1f)
            ?.translationY(0f)
            ?.setDuration(260L)
            ?.setInterpolator(DecelerateInterpolator(1.2f))
            ?.start()

        lyricsActive?.setTextColor(currentThemeMode.accentArgb.toInt())

        lyricsFlowJob?.cancel()
        lyricsFlowJob = serviceScope.launch {
            val startUptime = resultShownTimestamp
            val lines = synced.lines.sortedBy { it.timeMs }
            val lineTimesMs = lines.map { it.timeMs }
            val lastLine = lines.lastOrNull()
            var lastActiveText = ""
            while (isActive && gen == generation) {
                // Senkronize canlı karaoke akışı (+250ms vokal erken algılama ofseti ile tam senkron)
                val currentTrackTime = LyricsSyncController.effectivePosition(
                    LyricsSyncController.extrapolate(
                        recognizedMatchOffsetMs,
                        startUptime,
                        android.os.SystemClock.uptimeMillis(),
                    ),
                    LYRICS_SYNC_OFFSET_MS,
                )

                // Şarkının son sözü söylendikten ve süre tamamlandıktan sonra kutucuk otomatik kapanır
                if (lastLine != null && currentTrackTime >= lastLine.timeMs + 4000L) {
                    mainHandler.post {
                        if (gen == generation) {
                            closeCard()
                        }
                    }
                    break
                }

                val currIdx = LyricsSyncController.lineIndexAt(lineTimesMs, currentTrackTime)
                val curr = if (currIdx < 0) {
                    "♪ Müzik Çalıyor ♪"
                } else {
                    lines.getOrNull(currIdx)?.text?.trim().orEmpty()
                }

                if (curr != lastActiveText) {
                    lastActiveText = curr
                    mainHandler.post {
                        if (gen == generation) {
                            lyricsActive?.text = curr
                            lyricsNext?.visibility = View.GONE
                            lyricsActive?.alpha = 0.4f
                            lyricsActive?.translationY = 4f
                            lyricsActive?.animate()
                                ?.alpha(1f)
                                ?.translationY(0f)
                                ?.setDuration(180L)
                                ?.start()
                        }
                    }
                }
                delay(100L)
            }
        }
    }

    private fun showErrorUi(message: String, gen: Int) {
        pulseAnimator?.cancel()
        hideCloseButtonRunnable?.let { mainHandler.removeCallbacks(it) }
        hideCloseButtonRunnable = null
        isCloseButtonVisible = false
        bubbleIcon?.visibility = View.VISIBLE
        resultRoot?.visibility = View.VISIBLE
        resultInfoBlock?.visibility = View.VISIBLE
        resultTitle?.text = message
        resultArtist?.text = getString(R.string.overlay_error_hint)
        resultThumb?.animate()?.cancel()
        resultThumb?.visibility = View.VISIBLE
        resultThumb?.alpha = 1f
        resultThumb?.setImageResource(R.drawable.widget_ic_note)
        resultClose?.animate()?.cancel()
        resultClose?.visibility = View.VISIBLE
        resultClose?.alpha = 1f
        lyricsBlock?.visibility = View.GONE
        updateBubbleOrientation()
        updateWindow()
        // Hata rozeti 4 sn sonra kendiliğinden kapanır (baloncuk geri gelir).
        mainHandler.postDelayed({
            if (gen == generation && session.state.value.phase == RecognitionSession.Phase.ERROR) {
                closeCard()
            }
        }, ERROR_CARD_MS)
    }

    /** Rozet kapanır → baloncuk boşta bekler (akıcı küçülme ve solma shrink+fade çıkış animasyonu). */
    private fun closeCard() {
        hideCloseButtonRunnable?.let { mainHandler.removeCallbacks(it) }
        hideCloseButtonRunnable = null
        isCloseButtonVisible = false
        resultClose?.animate()?.cancel()

        val root = resultRoot
        if (root != null && root.visibility == View.VISIBLE) {
            val isRight = windowParams.x > (resources.displayMetrics.widthPixels / 2)
            root.pivotX = if (isRight) root.width.toFloat() else 0f
            root.pivotY = root.height.toFloat() / 2f
            root.animate()
                ?.scaleX(0f)?.scaleY(0f)?.alpha(0f)
                ?.setDuration(190L)
                ?.setInterpolator(android.view.animation.AccelerateInterpolator(1.3f))
                ?.withEndAction {
                    generation++
                    lyricsJob?.cancel()
                    lyricsFlowJob?.cancel()
                    lyricsJob = null
                    lyricsFlowJob = null
                    lastRecognizedVideoId = null
                    session.setIdle()
                    showIdleUi()
                    root.scaleX = 1f
                    root.scaleY = 1f
                    root.alpha = 1f
                }
                ?.start()
        } else {
            generation++
            lyricsJob?.cancel()
            lyricsFlowJob?.cancel()
            lyricsJob = null
            lyricsFlowJob = null
            lastRecognizedVideoId = null
            session.setIdle()
            showIdleUi()
        }
    }

    private fun openRecognizedTrackInApp() {
        val state = session.state.value
        val stateTrack = if (
            state.phase == RecognitionSession.Phase.RESULT &&
            !state.title.isNullOrBlank() &&
            !state.artist.isNullOrBlank()
        ) {
            RecognizedTrack(state.title!!, state.artist!!, state.artworkUrl)
        } else null
        val targetId = recognizedTargetId(lastRecognizedVideoId, stateTrack)
        val intent = Intent(this, com.ysiken.music.MainActivity::class.java).apply {
            action = ACTION_OPEN_RECOGNIZED
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN_RECOGNIZED, true)
            putExtra(EXTRA_TARGET_VIDEO_ID, targetId)
        }
        startActivity(intent)
        stopSelf()
    }

    // ---------------------------------------------------------------------
    // Tanıma akışı
    // ---------------------------------------------------------------------

    private fun startRecognition(preferHeadphone: Boolean = false) {
        if (session.state.value.phase == RecognitionSession.Phase.LISTENING) return
        // WP-06 rıza kapısı: Shazam izni yoksa recognize ÇAĞRILMAZ. Servis
        // bağlamında mevcut desen hata rozetidir; mesaj kullanıcıyı
        // Ayarlar'daki rıza anahtarına yönlendirir.
        if (!settingsRepository.settings.value.shazamConsent) {
            val gen = ++generation
            val msg = getString(R.string.shazam_consent_required)
            session.setError(msg)
            showErrorUi(msg, gen)
            return
        }
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            val gen = ++generation
            session.setError(getString(R.string.overlay_error_mic))
            showErrorUi(getString(R.string.overlay_error_mic), gen)
            return
        }

        val hasHeadphones = recognitionManager.isHeadphoneConnected()
        android.util.Log.d("RecognitionBubble", "startRecognition: preferHeadphone=$preferHeadphone, hasHeadphones=$hasHeadphones, activeProj=${SongRecognitionManager.activeMediaProjection != null}")

        val gen = ++generation
        session.setListening()
        showListeningUi()
        recognizeJob = serviceScope.launch {
            try {
                val actualHeadphoneCapture = preferHeadphone && hasHeadphones && SongRecognitionManager.activeMediaProjection != null
                android.util.Log.d("RecognitionBubble", "Calling recognitionManager.recognize(preferHeadphoneCapture=$actualHeadphoneCapture)")
                val result = recognitionManager.recognize(preferHeadphoneCapture = actualHeadphoneCapture)
                if (gen != generation) return@launch
                result.fold(
                    onSuccess = { track ->
                        android.util.Log.d("RecognitionBubble", "Recognized successfully: ${track.title} by ${track.artist}")
                        onRecognized(track, gen)
                    },
                    onFailure = { t ->
                        android.util.Log.w("RecognitionBubble", "Recognition failed: ${t.message}", t)
                        val isCancellation = (t as? com.ysiken.music.data.recognition.SongRecognitionException)?.isCancellation == true ||
                            t is CancellationException
                        if (isCancellation) {
                            mainHandler.post { closeCard() } // kullanıcı iptali: sessizce boşta dön
                        } else if (!preferHeadphone && recognitionManager.isHeadphoneConnected()) {
                            // Kulaklık bağlıyken mikrofondan arama başarısız oldu:
                            // Kullanıcıya ek etkileşim sorusu göster:
                            // "Şarkı bulunamadı, kulaklık takıyorsanız bir de böyle deneyelim"
                            mainHandler.post { showHeadphonePromptUi(gen) }
                        } else {
                            val msg = (t as? com.ysiken.music.data.recognition.SongRecognitionException)
                                ?.userMessage ?: Errors.FAILED
                            session.setError(msg)
                            mainHandler.post { showErrorUi(msg, gen) }
                        }
                    },
                )
            } catch (ce: CancellationException) {
                throw ce // iptal: UI zaten boşta durumuna alındı
            }
        }
    }

    private fun showHeadphonePromptUi(gen: Int) {
        pulseAnimator?.cancel()
        hideCloseButtonRunnable?.let { mainHandler.removeCallbacks(it) }
        hideCloseButtonRunnable = null
        isCloseButtonVisible = false
        bubbleIcon?.visibility = View.VISIBLE
        resultRoot?.visibility = View.VISIBLE
        resultInfoBlock?.visibility = View.VISIBLE
        resultTitle?.text = "Şarkı bulunamadı"
        resultArtist?.text = "Kulaklık takıyorsanız bir de böyle deneyelim mi? (Dokun)"
        resultThumb?.animate()?.cancel()
        resultThumb?.visibility = View.VISIBLE
        resultThumb?.alpha = 1f
        resultThumb?.setImageResource(R.drawable.widget_ic_note)
        resultClose?.animate()?.cancel()
        resultClose?.visibility = View.VISIBLE
        resultClose?.alpha = 1f
        lyricsBlock?.visibility = View.GONE
        session.setHeadphonePrompt()
        updateBubbleOrientation()
        updateWindow()
        mainHandler.postDelayed({
            if (gen == generation && session.state.value.phase == RecognitionSession.Phase.HEADPHONE_PROMPT) {
                closeCard()
            }
        }, 6_000L)
    }

    private fun triggerHeadphoneCapture() {
        // WP-06: kulaklık yakalama yolu da rıza kapısından geçer.
        if (!settingsRepository.settings.value.shazamConsent) {
            val gen = ++generation
            val msg = getString(R.string.shazam_consent_required)
            session.setError(msg)
            showErrorUi(msg, gen)
            return
        }
        generation++
        session.setIdle()
        closeCard()
        val captureIntent = Intent(this, com.ysiken.music.ui.recognition.RecognitionCaptureActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(com.ysiken.music.ui.recognition.RecognitionCaptureActivity.EXTRA_SOURCE, com.ysiken.music.ui.recognition.RecognitionCaptureActivity.SOURCE_BUBBLE)
        }
        startActivity(captureIntent)
    }

    /** Dinleme iptali: kaydı kes, işi bitir, sessizce boşta dön. */
    private fun cancelRecognition() {
        closeCard()
        recognitionManager.cancelRecording()
        recognizeJob?.cancel()
        recognizeJob = null
    }

    private fun onRecognized(track: RecognizedTrack, gen: Int) {
        session.setResult(track)
        val fallbackId = RecognitionHistoryRepository.fallbackKey(track)
        // The result card can be tapped before search resolution completes. A stable
        // history key keeps that early navigation targeted instead of passing null.
        lastRecognizedVideoId = fallbackId
        val resultReceivedUptime = android.os.SystemClock.uptimeMillis()
        val networkLatencyMs = if (track.recordEndTimeUptime > 0L) {
            (resultReceivedUptime - track.recordEndTimeUptime).coerceIn(0L, 8_000L)
        } else 1200L
        val songPositionNow = com.ysiken.music.data.recognition.matchPositionAtResult(
            track.matchOffsetMs,
            networkLatencyMs,
        )

        // Bu blok Dispatchers.IO'da akar — görünüm güncellemesi ana thread'e.
        mainHandler.post { showResultUi(track, gen, songPositionNow) }
        serviceScope.launch {
            // Persist immediately; a slow or cancelled YTM lookup must not lose a match.
            historyRepository.record(track, null)
            if (gen != generation) return@launch
            val videoId = try {
                kotlinx.coroutines.withTimeoutOrNull(2500L) {
                    historyRepository.resolveVideoId("${track.title} ${track.artist}")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (gen != generation) return@launch
            historyRepository.resolveHistoryEntry(track, videoId)
            if (gen == generation) lastRecognizedVideoId = videoId ?: fallbackId
        }
        lyricsJob?.cancel()
        lyricsJob = serviceScope.launch {
            val synced = runCatching {
                lyricsRepository.fetchSyncedLyrics(track.title, track.artist, 0L)
            }.onFailure { if (it is CancellationException) throw it } // WP-09 S1: söz çekmede iptal yutulmaz
                .getOrNull()
            if (gen != generation) return@launch
            if (synced != null && synced.lines.isNotEmpty()) {
                val elapsed = android.os.SystemClock.uptimeMillis() - resultShownTimestamp
                val waitRemaining = (1500L - elapsed).coerceAtLeast(0L)
                if (waitRemaining > 0) kotlinx.coroutines.delay(waitRemaining)
                if (gen != generation) return@launch
                mainHandler.post { showLyrics(synced, gen) }
            }
        }
    }

    // ---------------------------------------------------------------------
    // Kapak yükleme (yeni dependency YOK — paylaşılan OkHttpClient + BitmapFactory)
    // ---------------------------------------------------------------------

    private fun loadArtwork(url: String, gen: Int) {
        serviceScope.launch {
            val bitmap = runCatching {
                val request = okhttp3.Request.Builder().url(url).build()
                innertubeClient.rawClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val bytes = response.body?.bytes() ?: return@use null
                    decodeSampled(bytes, 256)
                }
            }.getOrNull() ?: return@launch
            if (gen != generation) return@launch
            mainHandler.post { resultThumb?.setImageBitmap(bitmap) }
        }
    }

    /** Gövdeyi belleğe alıp iki geçişli örneklemeli çözer (Shazam kapakları büyük). */
    private fun decodeSampled(bytes: ByteArray, targetSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetSize && bounds.outHeight / (sample * 2) >= targetSize) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    // ---------------------------------------------------------------------
    // Bildirim (foreground): yalnız "Baloncuk açık" + Kapat aksiyonu
    // ---------------------------------------------------------------------

    private fun startInForeground() {
        updateForegroundServiceType(isRecording = false)
    }

    private fun updateForegroundServiceType(isRecording: Boolean) {
        val notification = buildNotification()
        val micGranted = ContextCompat.checkSelfPermission(
            this,
            android.Manifest.permission.RECORD_AUDIO,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val type = when {
            Build.VERSION.SDK_INT >= 34 ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    if (isRecording && micGranted) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            Build.VERSION.SDK_INT >= 30 && isRecording && micGranted ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            else -> 0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        } catch (t: Throwable) {
            android.util.Log.w("RecognitionBubble", "startForeground failed: ${t.message}")
        }
    }

    private fun buildNotification(): Notification {
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, RecognitionBubbleService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // Kullanıcı kararı: içerik YALNIZ "Baloncuk açık" — açıklama metni yok,
        // tık-navigasyonu yok; genişletince KAPAT aksiyonu görünür.
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.overlay_notif_title))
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
            getString(R.string.overlay_notif_channel),
            NotificationManager.IMPORTANCE_LOW,
        )
        channel.description = getString(R.string.overlay_notif_channel_desc)
        manager.createNotificationChannel(channel)
    }

    private val Int.dp: Int
        get() = (this * resources.displayMetrics.density).toInt()

    companion object {
        const val CHANNEL_ID = "ysiken_recognition"
        const val NOTIFICATION_ID = 4711
        const val ACTION_START = "com.ysiken.music.action.RECOGNITION_START"
        const val ACTION_START_RECOGNITION = "com.ysiken.music.action.RECOGNITION_BEGIN"
        const val ACTION_RECOGNIZE_MIC = "com.ysiken.music.action.RECOGNITION_MIC"
        const val ACTION_RECOGNIZE_HEADPHONE = "com.ysiken.music.action.RECOGNITION_HEADPHONE"
        const val ACTION_STOP = "com.ysiken.music.action.RECOGNITION_STOP"
        const val ACTION_OPEN_RECOGNIZED = "com.ysiken.music.action.OPEN_RECOGNIZED"
        const val EXTRA_OPEN_RECOGNIZED = "com.ysiken.music.extra.OPEN_RECOGNIZED"
        const val EXTRA_TARGET_VIDEO_ID = "com.ysiken.music.extra.TARGET_VIDEO_ID"

        /** Bırakış fiziği eşikleri. */
        private const val FLING_MIN_PX_PER_S = 1400f
        private const val FLING_DURATION_MS = 320L
        private const val EDGE_MARGIN = 20
        private const val ERROR_CARD_MS = 4_000L
        private const val LYRICS_SYNC_OFFSET_MS = LyricsSyncController.DEFAULT_OFFSET_MS

        /** Baloncuğu başlatır; [autoRecognize] true ise açılır açılmaz tanımaya kalkar; [preferHeadphone] true ise kulaklık içi yakalamayı tercih eder. */
        fun start(
            context: Context,
            autoRecognize: Boolean = false,
            preferHeadphone: Boolean = false,
        ) {
            val action = when {
                preferHeadphone -> ACTION_RECOGNIZE_HEADPHONE
                autoRecognize -> ACTION_START_RECOGNITION
                else -> ACTION_START
            }
            val intent = Intent(context, RecognitionBubbleService::class.java).setAction(action)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (t: Throwable) {
                android.util.Log.w("RecognitionBubble", "startForegroundService failed: ${t.message}")
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RecognitionBubbleService::class.java))
        }
    }
}

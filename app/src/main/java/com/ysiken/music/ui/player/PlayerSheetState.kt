package com.ysiken.music.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationEndReason
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/** REV11 Görev F (2026-10-07) — MORPH SALINIM GUARD'I (salt gözcü, mimari yok).
 *
 *  Belirti (REV10 kanıtı: glitch*.mp4): konfig değişimi (wm size / BT fare
 *  bağlama-çıkarma) sonrası oynatıcı↔liste sürekli salınıyor, ekrana tap ile
 *  geçiyordu. Bu döngünün yakıtı, expand()/collapse() tetiklerinin kısa
 *  sürede ZIT YÖNLERDE arka arkaya ateşlenmesidir; normal kullanımda tek
 *  jest = TEK tetik olduğundan "kısa pencerede 3+ zıt tetik" DİZAYN DIŞI
 *  bir sinyaldir.
 *
 *  Guard bu sinyali sayar: pencere içinde hem true hem false hedefli ≥3 tetik
 *  görürse salınım ilan eder — (a) bu tetik yoksayılır, (b) kısa HOLD açılır
 *  (bir sonraki tetikle yumuşak bırakılır; kullanıcının gerçek dokunuşu
 *  gecikmez), (c) salınım öncesi durumu temsil eden EN ESKİ hedefe yerleşme
 *  önerilir. Sayım yalnız unikal yön değişimlerinde artar (aynı yönden tekrar
 *  tetikler sayılmaz) — tek yönlü hızlı çağrılar (ör. animateTo'nun finally
 *  snapTo'su) guard'ı tetikleyemez.
 *
 *  SAF sınıftır (Android bağımlılığı yok): saat enjekte edilir → unit test
 *  edilebilir (MorphOscillationGuardTest). */
class MorphOscillationGuard(
    private val nowMs: () -> Long,
    private val windowMs: Long = 1_200,
    private val holdMs: Long = 2_500,
) {
    /** register() sonucu: ALLOW = tetik normal işler; SUPPRESS = tetik
     *  yoksayılır ve settleTarget'a TEK SEFERLİK snap yerleşmesi önerilir. */
    sealed interface Decision {
        data object Allow : Decision
        data class Suppress(val settleTarget: Boolean) : Decision
    }

    private data class Trigger(val at: Long, val target: Boolean)

    private var log = emptyList<Trigger>()
    private var holdUntil = 0L

    /** Konfig-değişim settle'ının tohum damperı: kısa süre salınım kabul etme. */
    fun holdFor(durationMs: Long) {
        holdUntil = nowMs() + durationMs
    }

    fun isHolding(): Boolean = nowMs() < holdUntil

    /** Yeni expand(true)/collapse(false) tetiği. */
    fun register(target: Boolean): Decision {
        val now = nowMs()
        if (isHolding()) {
            // Yumuşak bırakma: guard aktifken GELEN İLK tetik geçer (kullanıcı
            // dokunuşu gecikmesin); salınım sürüyorsa pencere sayacı yeniden
            // yakalar ve guard tekrar devreye girer.
            holdUntil = 0L
            log = emptyList()
        }
        val last = log.lastOrNull()
        if (last != null && last.target == target) {
            // Aynı yön: salınım sinyali DEĞİL; günlüğü tazele, sayma.
            log = (log + Trigger(now, target)).filter { it.at > now - windowMs }
            return Decision.Allow
        }
        val next = (log + Trigger(now, target)).filter { it.at > now - windowMs }
        log = next
        val hasOpen = next.any { it.target }
        val hasClose = next.any { !it.target }
        return if (next.size >= 3 && hasOpen && hasClose) {
            val settleTarget = next.first().target // salınım ÖNCESİ niyet
            holdUntil = now + holdMs
            log = emptyList()
            Decision.Suppress(settleTarget)
        } else {
            Decision.Allow
        }
    }
}

/**
 * 0f = mini bar, 1f = tam ekran.
 * Faz 3: 450/380 ms tween — taşma (overshoot) yok, uçlarda hız sıfır.
 *
 * REV11 Görev F: expand/collapse artık MorphOscillationGuard gözcüsünden
 * geçer (dokümanı yukarıda) — konfig değişimi sonrası oynatıcı↔liste
 * salınımını keser; tek jest/tek tetik akışlarında davranış AYNEN korunur.
 */
@Stable
class PlayerSheetState {
    val progress = Animatable(0f)

    // Faz 3: Sert yay (stiffness = 380f) yerine 450/380 ms tween. Geçiş artık
    // ~130 ms'lik bir "kesme" değil, uçlarda türevi sıfır olan sakin bir morph.
    private val openSpec = PlayerTransitionSpec.openSpec()
    private val closeSpec = PlayerTransitionSpec.closeSpec()
    private val dragSettleSpec = PlayerTransitionSpec.dragSettleSpec()

    /** Salınım gözcüsü (REV11 Görev F). */
    private val morphGuard = MorphOscillationGuard(
        nowMs = { android.os.SystemClock.uptimeMillis() },
    )

    var isDragging by mutableStateOf(false)
        internal set

    /** Prewarm: FullPlayer'ın ağır içeriği (blur/kapak/kontroller) animasyon
     *  başlamadan bir kare önce layout ağacına girer. Composition'da yalnız
     *  boolean okunur; ara karelerde recomposition tetiklenmez. */
    var fullContentPrewarmed by mutableStateOf(false)
        private set

    fun requestPrewarm() {
        fullContentPrewarmed = true
    }

    /** Sheet tamamen kapalıyken ağır full ağacını bırak (idle maliyet = 0). */
    fun releasePrewarm() {
        if (!isDragging && progress.value <= 0.001f) {
            fullContentPrewarmed = false
        }
    }

    suspend fun onDragStart() {
        isDragging = true
        // İlk sürükleme karesinden önce full içeriği hazırla: parmak hareket
        // ettiğinde blur/kapak decode aynı kareye sıkışmaz.
        requestPrewarm()
        progress.stop()
    }

    fun onDragStop() {
        isDragging = false
    }

    /** Çalışırken hedefe, dururken gerçek konuma bakar: iptal edilen animasyonun
     *  bayat targetValue'su yüzünden "açık" sanılmaz. */
    val isOpenTarget: Boolean
        get() = if (progress.isRunning) progress.targetValue > 0.5f else progress.value > 0.5f

    suspend fun expand(velocity: Float = 0f) {
        val decision = morphGuard.register(target = true)
        if (decision is MorphOscillationGuard.Decision.Suppress) {
            // Salınım guard'ı: animasyonu öldür, önerilen çıpaya TEK snap.
            progress.stop()
            progress.snapTo(if (decision.settleTarget) 1f else 0f)
            return
        }

        val wasPrewarmed = fullContentPrewarmed
        requestPrewarm()
        if (!wasPrewarmed && progress.value <= 0.001f) {
            // Bir kare bekle: FullPlayer compose + measure + draw olsun,
            // animateTo ilk karesinde ağır iş yapılmasın. p > 0 ise full ağaç
            // zaten layout'ta (drag boyunca görünürdü); ek bekleme gereksiz.
            withFrameNanos { }
        }
        // Kullanıcı prewarm karesi içinde sürüklemeye başladıysa animasyonu
        // zorla başlatma; drag akışı (settle) niyeti devralır.
        if (isDragging) return

        // try/finally YOK: iptal (drag / predictive back / ters tetik) hedefe
        // snapTo yapmaz. Yalnız animasyon doğal biterse hedefe bağlanır.
        val result = progress.animateTo(
            targetValue = 1f,
            animationSpec = openSpec,
            initialVelocity = velocity.coerceIn(0f, 6.0f),
        )
        if (result.endReason == AnimationEndReason.Finished) {
            progress.snapTo(1f)
        }
    }

    suspend fun collapse(velocity: Float = 0f) {
        val decision = morphGuard.register(target = false)
        if (decision is MorphOscillationGuard.Decision.Suppress) {
            progress.stop()
            progress.snapTo(if (decision.settleTarget) 1f else 0f)
            return
        }

        val result = progress.animateTo(
            targetValue = 0f,
            animationSpec = closeSpec,
            initialVelocity = velocity.coerceIn(-6.0f, 0f),
        )
        if (result.endReason == AnimationEndReason.Finished) {
            progress.snapTo(0f)
            releasePrewarm()
        }
    }

    /** Parmak bırakılınca: konum + hız birlikte karar verir. velocity: progress/sn (yukarı = +). */
    suspend fun settle(velocity: Float) {
        val current = progress.value.coerceIn(0f, 1f)
        val target = when {
            velocity > 0.35f -> 1f
            velocity < -0.35f -> 0f
            current > 0.50f -> 1f
            else -> 0f
        }
        val result = progress.animateTo(
            targetValue = target,
            animationSpec = dragSettleSpec,
            initialVelocity = velocity.coerceIn(-6.0f, 6.0f),
        )
        if (result.endReason == AnimationEndReason.Finished) {
            progress.snapTo(target)
            if (target == 0f) releasePrewarm()
        }
    }

    /** REV11 Görev F — KONFİG DEĞİŞİMİ TEK-SETTLE'I: wm size / BT fare vb.
     *  konfig değişiminde çağrılır. Devam eden animasyonu öldürür, progress'i
     *  MEVCUT değerine en yakın çıpaya tek snap ile indirir (salınım tohumu
     *  kalmaz) ve gözcüye kısa hold açar. İlk kompozisyonda ÇAĞRILMAZ
     *  (PlayerSheet'teki lastConfig kilidi) — activity yeniden kurulumunda
     *  Effect-A expand yolu bozulmaz. */
    suspend fun settleAfterConfigurationChange() {
        progress.stop()
        val target = if (progress.value > 0.5f) 1f else 0f
        progress.snapTo(target)
        if (target == 0f) releasePrewarm()
        morphGuard.holdFor(MORPH_GUARD_CONFIG_HOLD_MS)
    }

    private companion object {
        /** Konfig settle'ı sonrası yumuşak hold: salınım tohumu bu pencerede
         *  doğarsa ilk tetikle bırakılır (kullanıcı dokunuşu öncelikli). */
        const val MORPH_GUARD_CONFIG_HOLD_MS = 1_200L
    }
}

/**
 * Büyük oynatıcı için dikey sürükleme:
 * SADECE açma ve mini bara küçültme (0f..1f) yapar.
 * Şarkıyı ASLA durdurmaz/kapatmaz.
 */
@Composable
fun Modifier.fullSheetDraggable(
    state: PlayerSheetState,
    dragRangePx: Float,
): Modifier {
    val scope = rememberCoroutineScope()
    val range by rememberUpdatedState(dragRangePx)

    val draggableState = rememberDraggableState { dy ->
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            state.progress.snapTo((state.progress.value - dy / range).coerceIn(0f, 1f))
        }
    }
    return draggable(
        state = draggableState,
        orientation = Orientation.Vertical,
        onDragStarted = {
            state.onDragStart()
        },
        onDragStopped = { vy ->
            state.onDragStop()
            state.settle(velocity = -vy / range)
        },
    )
}

/**
 * Mini oynatıcı için dikey sürükleme:
 * - Yukarı çekildiğinde büyük oynatıcıyı açar (progress 0 -> 1).
 * - Aşağı çekildiğinde mini bar fiziksel olarak parmakla aşağı kayar, solar ve bırakıldığında kapatır.
 */
@Composable
fun Modifier.miniSheetDraggable(
    state: PlayerSheetState,
    dragRangePx: Float,
    dismissOffsetY: Animatable<Float, *>,
    onDismissMini: (() -> Unit)? = null,
): Modifier {
    val scope = rememberCoroutineScope()
    val range by rememberUpdatedState(dragRangePx)

    val draggableState = rememberDraggableState { dy ->
        if (state.progress.value > 0.001f) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                state.progress.snapTo((state.progress.value - dy / range).coerceIn(0f, 1f))
            }
        } else {
            if (dy < 0f) {
                // Yukarı çekiliyor -> büyük oynatıcıyı aç
                if (dismissOffsetY.value > 0f) {
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        dismissOffsetY.snapTo((dismissOffsetY.value + dy).coerceAtLeast(0f))
                    }
                } else {
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        state.progress.snapTo((state.progress.value - dy / range).coerceIn(0f, 1f))
                    }
                }
            } else {
                // Aşağı çekiliyor -> mini oynatıcıyı kapatma etkileşimi (aşağı kayma ve solma)
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    dismissOffsetY.snapTo(dismissOffsetY.value + dy)
                }
            }
        }
    }

    return draggable(
        state = draggableState,
        orientation = Orientation.Vertical,
        onDragStarted = {
            state.onDragStart()
        },
        onDragStopped = { vy ->
            state.onDragStop()
            if (dismissOffsetY.value > 0f) {
                scope.launch {
                    if (dismissOffsetY.value > 80f || vy > 500f) {
                        // Kapanma animasyonu: aşağı kayarak solma
                        dismissOffsetY.animateTo(
                            targetValue = 300f,
                            animationSpec = tween(200, easing = FastOutSlowInEasing),
                        )
                        onDismissMini?.invoke()
                        kotlinx.coroutines.delay(150)
                        dismissOffsetY.snapTo(0f)
                        state.releasePrewarm()
                    } else {
                        // İptal: yaylanarak geri yerine oturma
                        dismissOffsetY.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        )
                        // Aşağı sürükleme iptal edildi: full ağacı boşta çizili kalmasın.
                        state.releasePrewarm()
                    }
                }
            } else {
                state.settle(velocity = -vy / range)
            }
        },
    )
}

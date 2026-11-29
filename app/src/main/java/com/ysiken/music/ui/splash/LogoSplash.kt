/*
 * Açılış animasyonu: "Oynat" logosuna orta parmak çakılır (≈0,82 sn + 0,15 sn bekleme).
 * Jetpack Compose + Canvas. Ek kütüphane yok. Zamanlama web sürümüyle birebir aynı.
 *
 * KURULUM
 * 1) build.gradle(.kts):  implementation("androidx.core:core-splashscreen:1.0.1")
 *
 * 2) res/values/themes.xml: sistem splash'i siyahta aç (composable siyah zeminde başlar,
 *    animasyon boyunca hedef gradyana lerp'lenir)
 *      <style name="Theme.MyApp.Starting" parent="Theme.SplashScreen">
 *          <item name="windowSplashScreenBackground">#000000</item>
 *          <item name="windowSplashScreenAnimatedIcon">@android:color/transparent</item>
 *          <item name="postSplashScreenTheme">@style/Theme.MyApp</item>
 *      </style>
 *    AndroidManifest.xml:
 *      <activity android:name=".MainActivity" android:theme="@style/Theme.MyApp.Starting" ...>
 *
 * 3) MainActivity:
 *      override fun onCreate(savedInstanceState: Bundle?) {
 *          installSplashScreen()
 *          super.onCreate(savedInstanceState)
 *          setContent {
 *              var splashDone by rememberSaveable { mutableStateOf(false) }
 *              if (splashDone) AppRoot() else LogoSplash(onFinished = { splashDone = true })
 *          }
 *      }
 *
 * NOTLAR
 * - Ağır başlangıç işlerini (DB, ağ vb.) splash bitene kadar ertele; ilk karede takılma olursa animasyon kare atlar.
 * - Cihazda "animasyonları kaldır" açıksa Compose animasyonu atlar, logo doğrudan son karede görünür.
 * - Titreşim: HapticFeedbackType.LongPress. Daha sert istersen Vibrator + VibrationEffect.EFFECT_HEAVY_CLICK kullan.
 */
package com.ysiken.music.ui.splash

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.ysiken.music.ui.theme.LocalAppTheme

/** Hedef zemin gradyanının durakları; zemin siyahtan bu renklere lerp'lenerek açılır. */
private val SplashStops = listOf(Color(0xFF161A1D), Color(0xFF0C0E10), Color(0xFF000000))

/**
 * @param backgroundBrush  Animasyon sonundaki hedef zemin gradyanı. Zemin siyahtan başlar ve
 *                         animasyon boyunca bu gradyanın duraklarına lerp'lenir; p=1'de
 *                         (animasyon biti + hold fazı) zemin hedefin birebir aynısı olur →
 *                         ana menüye (Keşfet) geçiş görsel olarak dikişsiz. Varsayılan dışı
 *                         bir fırça verilirse geçiş yine varsayılan duraklar üzerinden kurulur
 *                         ve animasyon bitince verilen fırçaya devreder.
 * @param holdMillis  Animasyon bittikten sonra son karede bekleme süresi.
 * @param onFinished  Animasyon + bekleme bitince çağrılır; ana ekrana geç.
 */
@Composable
fun LogoSplash(
    modifier: Modifier = Modifier,
    backgroundBrush: Brush = Brush.verticalGradient(SplashStops),
    holdMillis: Long = 150L,
    onFinished: () -> Unit = {},
) {
    val clock = remember { Animatable(0f) } // tek zaman çizelgesi, ms: 0 → 820
    val fade = remember { Animatable(0f) } // zemin: 0 = siyah, 1 = hedef gradyan
    val paths = remember { LogoPaths() }
    // Hedef zemin gradyanı bir kez üretilir; fade yalnızca alfa olarak uygulanır
    // (siyah zemin üzerinde lerp ile birebir aynı sonucu verir, kare başına
    // gradyan + renk listesi allocation'ı yok).
    val splashStopsBrush = remember { Brush.verticalGradient(SplashStops) }
    val haptic = LocalHapticFeedback.current
    // El rengi temadan (kullanıcı kararı 2026-10-06: "uygulama açılışında uygun
    // renklerde"): PASTEL → #FF7EB6, RETRO → #FF007F. Splash süresince tema
    // değişmediği için kompozisyonda bir kez okunması yeterlidir.
    val handColor = LocalAppTheme.current.primaryAccent

    LaunchedEffect(Unit) {
        launch {
            snapshotFlow { clock.value }.first { it >= Timeline.IMPACT }
            haptic.performHapticFeedback(HapticFeedbackType.LongPress) // çarpma hissi
        }
        launch {
            // clock ile aynı tempo: 0 → 1, toplam süre, lineer
            fade.animateTo(1f, tween(Timeline.TOTAL.toInt(), easing = LinearEasing))
        }
        clock.animateTo(Timeline.TOTAL, tween(Timeline.TOTAL.toInt(), easing = LinearEasing))
        delay(holdMillis)
        onFinished()
    }

    Canvas(modifier.fillMaxSize()) {
        // Zemin: siyah üzerine hedef gradyan fade alfasıyla çizilir. fade.value
        // yalnızca çizim aşamasında okunduğu için recomposition yok.
        val p = fade.value
        if (p < 1f) {
            drawRect(Color.Black)
            drawRect(splashStopsBrush, alpha = p)
        } else {
            drawRect(backgroundBrush) // animasyon biti + hold: hedef gradyanın birebir aynısı
        }
        drawLogo(clock.value, paths, handColor) // state yalnızca çizim aşamasında okunur, recomposition yok
    }
}

// ───────────────────────── Çizim ─────────────────────────

private fun DrawScope.drawLogo(ms: Float, p: LogoPaths, handColor: Color) {
    val k = minOf(size.width * 0.94f, size.height * 0.64f) / 1024f
    val ox = (size.width - 1024f * k) / 2f
    val oy = (size.height - 1024f * k) / 2f
    val t = ms - Timeline.IMPACT // çarpmadan beri geçen süre

    withTransform({
        translate(ox, oy)
        scale(k, k, Offset.Zero) // 1024×1024'lük logo uzayı
        translate(Timeline.Shake.at(t, Timeline.ShakeX), Timeline.Shake.at(t, Timeline.ShakeY))
        rotate(Timeline.Shake.at(t, Timeline.ShakeR), Timeline.Center)
    }) {
        drawPlay(ms, p)
        drawShock(t, p)
        drawHand(ms - 80f, p, handColor)
    }

    if (t in 0f..160f) { // beyaz flaş
        drawRect(Color.White, alpha = .5f * (1f - Timeline.EaseOut.transform(t / 160f)))
    }
}

private fun DrawScope.drawPlay(ms: Float, p: LogoPaths) {
    val e = Timeline.Pop.transform((ms / 200f).coerceIn(0f, 1f))
    val pop = .5f + .5f * e
    val alpha = e.coerceIn(0f, 1f)
    val t = ms - Timeline.IMPACT
    val hit = Timeline.Hit.at(t, Timeline.HitS)
    withTransform({
        scale(pop, pop, Timeline.TriO)
        translate(Timeline.Hit.at(t, Timeline.HitX), Timeline.Hit.at(t, Timeline.HitY))
        scale(hit, hit, Timeline.TriO)
        rotate(Timeline.Hit.at(t, Timeline.HitR), Timeline.TriO)
    }) {
        drawPath(p.play, Color.White, alpha)
        drawPath(p.play, Color.White, alpha, Stroke(width = 40f, join = StrokeJoin.Round))
    }
}

private fun DrawScope.drawShock(t: Float, p: LogoPaths) {
    if (t in 0f..480f) { // şok dalgası halkası
        val e = Timeline.Ring.transform(t / 480f)
        drawCircle(
            color = Color.White,
            radius = 100f * (.3f + 3.3f * e),
            center = Offset(500f, 640f),
            alpha = .9f * (1f - e),
            style = Stroke(width = 24f),
        )
    }
    if (t in 0f..380f) { // çizgi patlaması
        val e = Timeline.Burst.transform(t / 380f)
        val s = .6f + .65f * e
        withTransform({ scale(s, s, Timeline.BurstO) }) {
            drawPath(p.burst, Color.White, 1f - e, Stroke(width = 14f, cap = StrokeCap.Round))
        }
    }
}

private fun DrawScope.drawHand(h: Float, p: LogoPaths, handColor: Color) {
    withTransform({
        translate(0f, Timeline.Slam.at(h, Timeline.SlamY))
        scale(Timeline.Slam.at(h, Timeline.SlamSx), Timeline.Slam.at(h, Timeline.SlamSy), Timeline.HandO)
        rotate(Timeline.Slam.at(h, Timeline.SlamR), Timeline.HandO)
    }) {
        drawPath(p.hand, handColor)
        drawPath(p.hand, Color.Black, style = LogoOutline)
        drawPath(p.fingers, Color.Black, style = LogoOutline)
    }
}

// ───────────────────────── Şekiller (1024×1024 uzayında) ─────────────────────────

// Eski sabit LogoRed (#991616) kaldırıldı — el rengi artık temanın
// primaryAccent'inden gelir (PASTEL #FF7EB6 / RETRO #FF007F).
private val LogoOutline = Stroke(width = 42f, cap = StrokeCap.Round, join = StrokeJoin.Round)

private class LogoPaths {
    val play = Path().apply { // yuvarlak köşeli üçgen: dolgu + kalın çizgi
        moveTo(405f, 303f); lineTo(750f, 510f); lineTo(405f, 717f); close()
    }

    val hand = Path().apply { // elin dış hattı (çizgi ortası); parmak uçları yarım daire
        moveTo(369f, 535f)
        lineTo(369f, 477f)
        arcTo(Rect(Offset(415f, 477f), 46f), 180f, 180f, false) // işaret
        lineTo(461f, 257f)
        arcTo(Rect(Offset(502.5f, 257f), 41.5f), 180f, 180f, false) // orta
        lineTo(544f, 518f)
        arcTo(Rect(Offset(586f, 518f), 42f), 180f, 180f, false) // yüzük
        lineTo(628f, 544f)
        arcTo(Rect(Offset(663.5f, 544f), 35.5f), 180f, 180f, false) // serçe
        lineTo(699f, 690f)
        lineTo(673f, 814f)
        lineTo(440f, 814f)
        cubicTo(380f, 814f, 330f, 775f, 300f, 725f)
        cubicTo(286f, 704f, 277f, 678f, 276f, 650f)
        cubicTo(276f, 610f, 296f, 580f, 326f, 553f)
        cubicTo(340f, 541f, 354f, 536f, 369f, 535f)
        close()
    }

    val fingers = Path().apply { // parmak araları ve başparmak çizgisi
        moveTo(461f, 477f); lineTo(461f, 539f)
        moveTo(544f, 518f); lineTo(544f, 564f)
        moveTo(628f, 544f); lineTo(628f, 594f)
        moveTo(369f, 535f); lineTo(369f, 644f)
    }

    val burst = Path().apply { // 16 ışın
        for (i in 0 until 16) {
            val a = Math.toRadians(i * 22.5 + 8.0)
            val r = 350f + (i % 2) * 34f
            val e = r + 64f + (i % 3) * 22f
            moveTo(490f + r * cos(a).toFloat(), 520f + r * sin(a).toFloat())
            lineTo(490f + e * cos(a).toFloat(), 520f + e * sin(a).toFloat())
        }
    }
}

// ───────────────────────── Zaman çizelgesi (ms) ─────────────────────────
// 0 oynat belirir · 80 parmak düşmeye başlar · 340 çarpma · ~820 son efekt söner

private object Timeline {
    const val IMPACT = 340f
    const val TOTAL = 820f

    // CSS easing karşılıkları
    val Ease = CubicBezierEasing(.25f, .1f, .25f, 1f)
    val EaseInOut = CubicBezierEasing(.42f, 0f, .58f, 1f)
    val EaseOut = CubicBezierEasing(0f, 0f, .58f, 1f)
    val Pop = CubicBezierEasing(.2f, 1.5f, .4f, 1f)
    val Ring = CubicBezierEasing(.1f, .7f, .3f, 1f)
    val Burst = CubicBezierEasing(.1f, .8f, .3f, 1f)

    // Dönüşüm merkezleri
    val HandO = Offset(487.5f, 814f) // avuç içi tabanı: ezilme zemine basar
    val TriO = Offset(577.5f, 510f)
    val BurstO = Offset(490f, 520f)
    val Center = Offset(512f, 512f)

    // Parmak: 80 ms'de başlar, 520 ms sürer (düşüş → ezilme → geri tepme → oturma)
    val Slam = LogoKeys(
        floatArrayOf(0f, 260f, 343.2f, 426.4f, 520f),
        listOf(CubicBezierEasing(.6f, 0f, 1f, .55f), CubicBezierEasing(.2f, .8f, .3f, 1f), EaseInOut, Ease),
    )
    val SlamY = floatArrayOf(-2000f, 0f, -16f, 3f, 0f)
    val SlamSx = floatArrayOf(1.5f, 1.12f, .97f, 1.01f, 1f)
    val SlamSy = floatArrayOf(2f, .84f, 1.05f, .99f, 1f)
    val SlamR = floatArrayOf(-8f, 1.5f, -.6f, 0f, 0f)

    // Üçgenin çarpmaya tepkisi: 340 ms'de başlar, 420 ms sürer
    val Hit = LogoKeys(floatArrayOf(0f, 75.6f, 189f, 294f, 420f), List(4) { Ease })
    val HitX = floatArrayOf(0f, 24f, -8f, 2f, 0f)
    val HitY = floatArrayOf(0f, 44f, -10f, 2f, 0f)
    val HitS = floatArrayOf(1f, .88f, 1.04f, .99f, 1f)
    val HitR = floatArrayOf(0f, 2.5f, -1f, 0f, 0f)

    // Ekran sarsıntısı: 340 ms'de başlar, 280 ms sürer
    val Shake = LogoKeys(floatArrayOf(0f, 28f, 70f, 112f, 154f, 196f, 238f, 280f), List(7) { Ease })
    val ShakeX = floatArrayOf(0f, -34f, 28f, -18f, 11f, -6f, 2f, 0f)
    val ShakeY = floatArrayOf(0f, 24f, -18f, 12f, -8f, 4f, -1f, 0f)
    val ShakeR = floatArrayOf(0f, -1.2f, 1f, -.6f, .3f, 0f, 0f, 0f)
}

/** CSS @keyframes karşılığı: duraklar arası easing'li interpolasyon, uçlarda sabit kalır. */
private class LogoKeys(private val times: FloatArray, private val ease: List<Easing>) {
    fun at(ms: Float, v: FloatArray): Float {
        if (ms <= times.first()) return v.first()
        if (ms >= times.last()) return v.last()
        var i = 0
        while (ms > times[i + 1]) i++
        val f = (ms - times[i]) / (times[i + 1] - times[i])
        return v[i] + (v[i + 1] - v[i]) * ease[i].transform(f)
    }
}

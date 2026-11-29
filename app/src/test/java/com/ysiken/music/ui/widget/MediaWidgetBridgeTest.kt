package com.ysiken.music.ui.widget

import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Widget options bundle'ı → boyut eşlemesi ([mediaWidgetSizeFromOptions]) —
 * SAF fonksiyon. MediaWidgetBridge object'ine (CoroutineScope +
 * Dispatchers.Main) dokunmadan JVM'de koşar; responsive render yolu cihaz
 * render testiyle doğrulanır.
 *
 * 2026-10-06: dikey boyutlandırma özelliği kaldırıldı (yükseklik hep 1 hücre)
 * — eski widgetVerticalGaps hesabının 7 unit testi bu değişiklikle SİLİNDİ
 * (MediaWidgetBridgeTest 9 → 3 test). Kalan testler genişlik okumasını
 * (SizeF responsive harita anahtarı) ve sabit 1 hücre yükseklik sözleşmesini
 * doğrular.
 */
class MediaWidgetBridgeTest {

    @Test
    fun `null options yield null size`() {
        assertNull(mediaWidgetSizeFromOptions(null))
    }

    @Test
    fun `empty options bundle yields null size`() {
        // JVM'de Bundle.putInt gerçekten yazmaz (returnDefaultValues) —
        // boş/okunamayan bundle'ın null'a düşmesi sözleşmesi bu kadarıyla
        // test edilir; dolu bundle yolu cihaz render testiyle doğrulanır.
        assertNull(mediaWidgetSizeFromOptions(Bundle()))
    }

    @Test
    fun `widget height is pinned to one cell`() {
        // Dikey boyutlandırma kaldırıldı (2026-10-06): yükseklik options'tan
        // okunmaz, sabit 1 hücre karşılığıdır (media_widget_info minHeight).
        assertEquals(40f, ONE_CELL_HEIGHT_DP, 0.001f)
    }

    @Test
    fun `widget position is clamped to duration`() {
        assertEquals(90_000L, clampWidgetPosition(120_000L, 90_000L))
        assertEquals(0L, clampWidgetPosition(-5_000L, 90_000L))
        assertEquals(42_000L, clampWidgetPosition(42_000L, 90_000L))
    }

    @Test
    fun `unknown duration forces widget position to zero`() {
        assertEquals(0L, clampWidgetPosition(42_000L, 0L))
        assertEquals(0L, clampWidgetPosition(42_000L, -1L))
    }
}

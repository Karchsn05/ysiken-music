package com.ysiken.music.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Faz 3 — MiniPlayer <-> FullPlayer geçişinin saf alpha matematiği.
 *
 * Kural: p = 0.20..0.40 "el değiştirme" bölgesinde mini + full toplam
 * görünürlüğü 0.70'in altına DÜŞMEZ; aksi halde ekranda boş cam/kare kalır.
 */
class PlayerTransitionSpecTest {

    @Test
    fun `el degistirme bolgesinde toplam gorunurluk 070 altina inmez`() {
        for (i in 0..100) {
            val p = i / 100f
            if (p < 0.20f || p > 0.40f) continue
            val a = playerTransitionAlphas(p)
            assertTrue(
                "p=$p mini=${a.mini} full=${a.full} toplam=${a.mini + a.full}",
                a.mini + a.full >= 0.70f,
            )
        }
    }

    @Test
    fun `mini azalir full artar - titreme yok`() {
        var prevMini = 1f
        var prevFull = 0f
        for (i in 0..100) {
            val a = playerTransitionAlphas(i / 100f)
            assertTrue("mini arttı: p=${i / 100f}", a.mini <= prevMini + 1e-4f)
            assertTrue("full azaldı: p=${i / 100f}", a.full >= prevFull - 1e-4f)
            prevMini = a.mini
            prevFull = a.full
        }
    }

    @Test
    fun `uclarda dogru degerler`() {
        val start = playerTransitionAlphas(0f)
        assertEquals(1f, start.mini, 1e-4f)
        assertEquals(0f, start.full, 1e-4f)
        assertEquals(0f, start.corner, 1e-4f)

        val end = playerTransitionAlphas(1f)
        assertEquals(0f, end.mini, 1e-4f)
        assertEquals(1f, end.full, 1e-4f)
        assertEquals(1f, end.corner, 1e-4f)
        assertEquals(0f, end.nav, 1e-4f)
    }

    @Test
    fun `sureler 120 fps icin 400-450 ms bandinda`() {
        assertTrue(PlayerTransitionSpec.OPEN_DURATION_MS in 400..450)
        assertTrue(PlayerTransitionSpec.CLOSE_DURATION_MS in 340..400)
        assertTrue(PlayerTransitionSpec.DRAG_SETTLE_DAMPING >= 0.9f)
    }
}

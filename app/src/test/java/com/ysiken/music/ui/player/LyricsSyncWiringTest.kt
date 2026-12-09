package com.ysiken.music.ui.player

import com.ysiken.music.core.common.LyricsSyncController
import com.ysiken.music.testutil.ProjectPaths
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Üç kopya senkron mantığının (PlayerScreen / LyricsOverlayService /
 * RecognitionBubbleService) tek [LyricsSyncController] motoruna bağlandığını
 * ve davranış eşiklerinin birebir korunduğunu doğrular.
 */
class LyricsSyncWiringTest {

    @Test
    fun `saf hesaplar eski kopya matematikle ayni sonucu uretir`() {
        assertEquals(250L, LyricsSyncController.DEFAULT_OFFSET_MS)

        // effectivePosition: position + offset (+ lookahead)
        assertEquals(1_250L, LyricsSyncController.effectivePosition(1_000L, 250L))
        assertEquals(
            1_350L,
            LyricsSyncController.effectivePosition(1_000L, 250L, 100L),
        )

        // extrapolate: base + (now - baseAt); negatif elapsed 0'a kıstılır
        // (PlayerScreen/Bubble'da baseAt geçmişte yakalandığı için ulaşılabilir akış aynıdır)
        assertEquals(2_000L, LyricsSyncController.extrapolate(1_000L, 5_000L, 6_000L))
        assertEquals(1_000L, LyricsSyncController.extrapolate(1_000L, 5_000L, 4_500L))

        // lineIndexAt: son satiri gectikce ilerler, cift damgada son kopyayi secer
        val times = listOf(0L, 1_000L, 2_000L, 2_000L, 3_000L)
        assertEquals(-1, LyricsSyncController.lineIndexAt(times, -1L))
        assertEquals(0, LyricsSyncController.lineIndexAt(times, 0L))
        assertEquals(1, LyricsSyncController.lineIndexAt(times, 1_999L))
        assertEquals(3, LyricsSyncController.lineIndexAt(times, 2_000L))
        assertEquals(4, LyricsSyncController.lineIndexAt(times, 9_999L))
        assertEquals(-1, LyricsSyncController.lineIndexAt(emptyList(), 100L))

        // nextLineRemainingMs: sonraki satira kalan; son satirda null
        // aktif satir yokken bile next=0. satir; pozisyon 0. satirin otesindeyse
        // kalan negatif olur, cagiran <=0 dalinda aninda gecer (0 - 500 = -500)
        assertEquals(-500L, LyricsSyncController.nextLineRemainingMs(times, -1, 500L))
        assertEquals(500L, LyricsSyncController.nextLineRemainingMs(times, 0, 500L))
        assertEquals(-500L, LyricsSyncController.nextLineRemainingMs(times, 1, 2_500L))
        assertNull(LyricsSyncController.nextLineRemainingMs(times, times.lastIndex, 3_500L))
        assertNull(LyricsSyncController.nextLineRemainingMs(emptyList(), -1, 0L))

        // idleDelayMs: eski minOf(remaining - 8, 100).coerceAtLeast(8) davranisi
        assertEquals(100L, LyricsSyncController.idleDelayMs(2_000L))
        assertEquals(100L, LyricsSyncController.idleDelayMs(108L))
        assertEquals(99L, LyricsSyncController.idleDelayMs(107L))
        assertEquals(12L, LyricsSyncController.idleDelayMs(20L))
        assertEquals(9L, LyricsSyncController.idleDelayMs(17L))
        assertEquals(8L, LyricsSyncController.idleDelayMs(16L))
    }

    @Test
    fun `uc kopaninda kopya hesap kalmaz ve esikler korunur`() {
        val player = readMainSource(
            "src/main/java/com/ysiken/music/ui/player/PlayerScreen.kt",
        )
        assertTrue(player.contains("LyricsSyncController.extrapolate"))
        assertTrue(player.contains("LyricsSyncController.effectivePosition"))
        assertTrue(player.contains("LyricsSyncController.lineIndexAt"))
        assertTrue(player.contains("LyricsSyncController.nextLineRemainingMs"))
        assertTrue(player.contains("LyricsSyncController.idleDelayMs"))
        assertTrue(player.contains("LyricsSyncController.DEFAULT_OFFSET_MS"))
        assertTrue(player.contains("remainingMs <= 16L"))
        assertTrue(player.contains("withTimeoutOrNull(500L)"))
        assertTrue(player.contains("seekSignal"))
        assertFalse(player.contains("activeLineIndex"))
        assertFalse(player.contains("250L + lyricsOffsetMs"))
        assertFalse(player.contains("minOf(remainingMs"))

        val overlay = readMainSource(
            "src/main/java/com/ysiken/music/service/LyricsOverlayService.kt",
        )
        assertTrue(overlay.contains("LyricsSyncController.effectivePosition"))
        assertTrue(overlay.contains("LyricsSyncController.lineIndexAt"))
        assertTrue(
            overlay.contains(
                "const val LYRICS_SYNC_OFFSET_MS = LyricsSyncController.DEFAULT_OFFSET_MS",
            ),
        )
        assertFalse(overlay.contains("activeLineIndex"))
        assertFalse(overlay.contains("positionMs + LYRICS_SYNC_OFFSET_MS"))

        val bubble = readMainSource(
            "src/main/java/com/ysiken/music/service/RecognitionBubbleService.kt",
        )
        assertTrue(bubble.contains("LyricsSyncController.extrapolate"))
        assertTrue(bubble.contains("LyricsSyncController.effectivePosition"))
        assertTrue(bubble.contains("LyricsSyncController.lineIndexAt"))
        assertTrue(
            bubble.contains(
                "LYRICS_SYNC_OFFSET_MS = LyricsSyncController.DEFAULT_OFFSET_MS",
            ),
        )
        assertFalse(bubble.contains("activeLineIndex"))
        assertFalse(bubble.contains("indexOfLast { it.timeMs"))
        assertFalse(bubble.contains("(android.os.SystemClock.uptimeMillis() - startUptime)"))
    }

    private fun readMainSource(relativeFromApp: String): String {
        val file: File = ProjectPaths.appFile(relativeFromApp)
        assertTrue("Kaynak bulunamadı: ${file.path}", file.isFile)
        return file.readText()
    }
}

package com.ysiken.music.core.common

import com.ysiken.music.data.lyrics.LyricLine
import com.ysiken.music.data.lyrics.SyncedLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LyricsSyncControllerTest {

    private val times = listOf(5_000L, 10_000L, 20_000L)

    // --- lineIndexAt ---

    @Test
    fun `empty list yields -1`() {
        assertEquals(-1, LyricsSyncController.lineIndexAt(emptyList(), 0L))
        assertEquals(-1, LyricsSyncController.lineIndexAt(emptyList(), 10_000L))
        assertEquals(-1, LyricsSyncController.lineIndexAt(emptyList(), -1L))
    }

    @Test
    fun `before first line yields -1`() {
        assertEquals(-1, LyricsSyncController.lineIndexAt(times, 0L))
        assertEquals(-1, LyricsSyncController.lineIndexAt(times, 4_999L))
        assertEquals(-1, LyricsSyncController.lineIndexAt(times, -100L))
    }

    @Test
    fun `exact threshold yields that index`() {
        assertEquals(0, LyricsSyncController.lineIndexAt(times, 5_000L))
        assertEquals(1, LyricsSyncController.lineIndexAt(times, 10_000L))
        assertEquals(2, LyricsSyncController.lineIndexAt(times, 20_000L))
    }

    @Test
    fun `between lines yields previous index`() {
        assertEquals(0, LyricsSyncController.lineIndexAt(times, 5_001L))
        assertEquals(0, LyricsSyncController.lineIndexAt(times, 9_999L))
        assertEquals(1, LyricsSyncController.lineIndexAt(times, 15_000L))
        assertEquals(1, LyricsSyncController.lineIndexAt(times, 19_999L))
    }

    @Test
    fun `after last line yields lastIndex`() {
        assertEquals(2, LyricsSyncController.lineIndexAt(times, 20_001L))
        assertEquals(2, LyricsSyncController.lineIndexAt(times, 999_999L))
    }

    @Test
    fun `single line boundaries`() {
        val single = listOf(7_000L)
        assertEquals(-1, LyricsSyncController.lineIndexAt(single, 6_999L))
        assertEquals(0, LyricsSyncController.lineIndexAt(single, 7_000L))
        assertEquals(0, LyricsSyncController.lineIndexAt(single, 7_001L))
        assertEquals(0, LyricsSyncController.lineIndexAt(single, 99_999L))
    }

    @Test
    fun `duplicate timestamps yield last duplicate index`() {
        // Mevcut SyncedLyrics.activeLineIndex ile birebir aynı sınır davranışı:
        // lines[mid].timeMs <= positionMs koşulu eşit damgalarda ileri sarar.
        val dup = listOf(10_000L, 10_000L, 20_000L)
        assertEquals(-1, LyricsSyncController.lineIndexAt(dup, 9_999L))
        assertEquals(1, LyricsSyncController.lineIndexAt(dup, 10_000L))
        assertEquals(2, LyricsSyncController.lineIndexAt(dup, 20_000L))
    }

    // --- effectivePosition ---

    @Test
    fun `effectivePosition sums offset and lookahead`() {
        assertEquals(1_250L, LyricsSyncController.effectivePosition(1_000L, 250L))
        assertEquals(1_350L, LyricsSyncController.effectivePosition(1_000L, 250L, 100L))
        assertEquals(800L, LyricsSyncController.effectivePosition(1_000L, -200L))
        assertEquals(750L, LyricsSyncController.effectivePosition(1_000L, -200L, -50L))
        assertEquals(
            1_000L + LyricsSyncController.DEFAULT_OFFSET_MS,
            LyricsSyncController.effectivePosition(1_000L, LyricsSyncController.DEFAULT_OFFSET_MS),
        )
    }

    @Test
    fun `default offset is 250ms`() {
        assertEquals(250L, LyricsSyncController.DEFAULT_OFFSET_MS)
    }

    // --- extrapolate ---

    @Test
    fun `extrapolate adds elapsed time monotonically`() {
        assertEquals(10_000L, LyricsSyncController.extrapolate(10_000L, 1_000L, 1_000L))
        assertEquals(10_500L, LyricsSyncController.extrapolate(10_000L, 1_000L, 1_500L))
        assertEquals(12_000L, LyricsSyncController.extrapolate(10_000L, 1_000L, 3_000L))

        val earlier = LyricsSyncController.extrapolate(10_000L, 1_000L, 1_500L)
        val later = LyricsSyncController.extrapolate(10_000L, 1_000L, 2_500L)
        assertTrue(later > earlier)
    }

    @Test
    fun `extrapolate clamps negative elapsed to base position`() {
        assertEquals(10_000L, LyricsSyncController.extrapolate(10_000L, 1_500L, 1_000L))
        assertEquals(10_000L, LyricsSyncController.extrapolate(10_000L, 1_500L, 0L))
    }

    // --- nextLineRemainingMs ---

    @Test
    fun `nextLineRemainingMs for active -1 targets first line`() {
        assertEquals(1_000L, LyricsSyncController.nextLineRemainingMs(times, -1, 4_000L))
        assertEquals(5_000L, LyricsSyncController.nextLineRemainingMs(times, -1, 0L))
        assertEquals(500L, LyricsSyncController.nextLineRemainingMs(times, -1, 4_500L))
    }

    @Test
    fun `nextLineRemainingMs for middle line targets following line`() {
        assertEquals(5_000L, LyricsSyncController.nextLineRemainingMs(times, 0, 5_000L))
        assertEquals(500L, LyricsSyncController.nextLineRemainingMs(times, 0, 9_500L))
        assertEquals(10_000L, LyricsSyncController.nextLineRemainingMs(times, 1, 10_000L))
        assertEquals(3_000L, LyricsSyncController.nextLineRemainingMs(times, 1, 17_000L))
    }

    @Test
    fun `nextLineRemainingMs for last line and empty list is null`() {
        assertNull(LyricsSyncController.nextLineRemainingMs(times, 2, 20_000L))
        assertNull(LyricsSyncController.nextLineRemainingMs(times, 2, 99_999L))
        assertNull(LyricsSyncController.nextLineRemainingMs(times, 99, 0L))
        assertNull(LyricsSyncController.nextLineRemainingMs(emptyList(), -1, 0L))
        assertNull(LyricsSyncController.nextLineRemainingMs(emptyList(), 0, 0L))
    }

    // --- idleDelayMs ---

    @Test
    fun `idleDelayMs caps at capMs`() {
        assertEquals(100L, LyricsSyncController.idleDelayMs(500L))
        assertEquals(100L, LyricsSyncController.idleDelayMs(10_000L))
    }

    @Test
    fun `idleDelayMs subtracts 8ms margin below cap`() {
        assertEquals(42L, LyricsSyncController.idleDelayMs(50L))
        assertEquals(92L, LyricsSyncController.idleDelayMs(100L))
    }

    @Test
    fun `idleDelayMs floors at minMs`() {
        assertEquals(8L, LyricsSyncController.idleDelayMs(10L))
        assertEquals(8L, LyricsSyncController.idleDelayMs(16L))
        assertEquals(8L, LyricsSyncController.idleDelayMs(8L))
        assertEquals(9L, LyricsSyncController.idleDelayMs(17L))
    }

    @Test
    fun `idleDelayMs for non-positive remaining returns minMs`() {
        assertEquals(8L, LyricsSyncController.idleDelayMs(0L))
        assertEquals(8L, LyricsSyncController.idleDelayMs(-5L))
    }

    @Test
    fun `idleDelayMs honours custom cap and min`() {
        assertEquals(200L, LyricsSyncController.idleDelayMs(10_000L, capMs = 200L, minMs = 8L))
        assertEquals(20L, LyricsSyncController.idleDelayMs(0L, capMs = 200L, minMs = 20L))
        assertEquals(42L, LyricsSyncController.idleDelayMs(50L, capMs = 200L, minMs = 8L))
    }

    // --- Parity with SyncedLyrics.activeLineIndex ---

    @Test
    fun `parity between lineIndexAt and SyncedLyrics activeLineIndex over 500 random positions`() {
        val lines = listOf(
            LyricLine(0L, "bir"),
            LyricLine(1_000L, "iki"),
            LyricLine(5_000L, "üç"),
            LyricLine(10_000L, "dört"),
            LyricLine(10_000L, "dört (eşzamanlı)"),
            LyricLine(20_000L, "beş"),
            LyricLine(60_000L, "altı"),
        )
        val lyrics = SyncedLyrics(lines = lines, plainLyrics = null)
        val lineTimes = lines.map { it.timeMs }

        val random = Random(42)
        repeat(500) {
            val positionMs = random.nextLong(-1_000L, 70_001L)
            assertEquals(
                "positionMs=$positionMs",
                lyrics.activeLineIndex(positionMs).toLong(),
                LyricsSyncController.lineIndexAt(lineTimes, positionMs).toLong(),
            )
        }

        // Sınır değerleri de parity içinde: tam eşikler ve ilk satır öncesi.
        listOf(-1L, 0L, 999L, 1_000L, 4_999L, 5_000L, 9_999L, 10_000L, 19_999L, 20_000L, 59_999L, 60_000L, 70_000L)
            .forEach { positionMs ->
                assertEquals(
                    "positionMs=$positionMs",
                    lyrics.activeLineIndex(positionMs).toLong(),
                    LyricsSyncController.lineIndexAt(lineTimes, positionMs).toLong(),
                )
            }
    }
}

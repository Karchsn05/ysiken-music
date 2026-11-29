package com.ysiken.music.data.jam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Jam senkron matematiği + paket kontratı testleri (2026-10-03 refactor):
 * drift ekstrapolasyonu, hedefli devir alanı, nabız/full snapshot ayrımı.
 */
class JamSyncMathTest {

    private fun pb(
        positionMs: Long,
        isPlaying: Boolean = true,
        startEpochMs: Long = 0L,
    ) = JamPlayback(
        videoId = "abc",
        title = "T",
        artist = "A",
        durationSec = 200_000,
        positionMs = positionMs,
        isPlaying = isPlaying,
        startEpochMs = startEpochMs,
    )

    @Test
    fun `clockOffset shifts host epoch to guest clock`() {
        // Host epoch 1_000_000_000, misafir saati 400ms geride (offset = -400)
        val p = pb(positionMs = 60_000, startEpochMs = 1_000_000_000L)
        assertEquals(1_000_000_000L - (-400L), JamSyncMath.localTargetEpochMs(p, clockOffset = -400L))
    }

    @Test
    fun `expected position extrapolates elapsed time while playing`() {
        // Host: 60.000ms'deydi, oynatma hostEpoch 1_000_000_000'da başladı.
        // Misafir saati offset=0 ile 2.500ms sonra okur → 62.500 beklenir.
        val p = pb(positionMs = 60_000, startEpochMs = 1_000_000_000L)
        assertEquals(62_500L, JamSyncMath.expectedPositionMs(p, localNowEpochMs = 1_000_002_500L, clockOffset = 0L))
    }

    @Test
    fun `expected position ignores elapsed time when paused`() {
        val p = pb(positionMs = 60_000, isPlaying = false, startEpochMs = 0L)
        assertEquals(60_000L, JamSyncMath.expectedPositionMs(p, localNowEpochMs = 1_000_002_500L, clockOffset = 0L))
        assertTrue(JamSyncMath.shouldPreparePaused(p))
        assertFalse(JamSyncMath.shouldPreparePaused(pb(positionMs = 0L, isPlaying = true)))
    }

    @Test
    fun `expected position falls back to raw position when no start epoch`() {
        val p = pb(positionMs = 61_000, startEpochMs = 0L)
        assertEquals(61_000L, JamSyncMath.expectedPositionMs(p, localNowEpochMs = 1_000_002_500L, clockOffset = 0L))
        assertEquals(0L, JamSyncMath.localTargetEpochMs(p, clockOffset = 0L))
    }

    @Test
    fun `negative elapsed never rewinds position`() {
        // Paket gelecekteki bir epoch taşıyorsa (host ileri planladı) pozisyon
        // geriye gitmez — ham pozisyon döner.
        val p = pb(positionMs = 60_000, startEpochMs = 1_000_010_000L)
        val expected = JamSyncMath.expectedPositionMs(p, localNowEpochMs = 1_000_000_000L, clockOffset = 0L)
        assertEquals(60_000L, expected)
    }

    @Test
    fun `state packet roundtrip keeps takeover target and empty library pulse`() {
        val pulse = JamStatePacket(
            hostName = "Host",
            playback = pb(positionMs = 42_000, startEpochMs = 1_000_000_000L),
            takeOver = false,
        )
        val decoded = JamPackets.decodeState(JamPackets.encodeState(pulse))
        assertNotNull(decoded)
        assertTrue(decoded!!.hostPlaylists.isEmpty())
        assertEquals(42_000L, decoded.playback.positionMs)

        val takeover = JamStatePacket(
            hostName = "Host",
            takeOver = true,
            takeOverTarget = "Misafir-1",
        )
        val decodedTakeover = JamPackets.decodeState(JamPackets.encodeState(takeover))
        assertNotNull(decodedTakeover)
        assertTrue(decodedTakeover!!.takeOver)
        assertEquals("Misafir-1", decodedTakeover.takeOverTarget)
        // Eski (alanı bilmeyen) göndericiden gelen pakette hedef null → broadcast
        val legacy = JamPackets.decodeState("""{"ok":true,"hostName":"X","takeOver":true}""")
        assertNotNull(legacy)
        assertNull(legacy!!.takeOverTarget)
        assertFalse(legacy.playback.isPlaying)
    }
}

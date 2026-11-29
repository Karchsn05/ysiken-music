package com.ysiken.music.data.jam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-10-05 kritik fix paketi — protokol kontratı testleri:
 *  - senderClientId / takeOverTargetClientId (devir spoof fix) roundtrip
 *  - note = "host_lost" (ghost-host LWT fix) roundtrip
 *  - Eski sürüm payload toleransı: yeni alanlar yoksa null/default, parse
 *    patlamaz (JSON alan ekleme geriye-uyumlu olmalı).
 */
class JamPacketCompatTest {

    // --- JamCommand.senderClientId -----------------------------------------

    @Test
    fun `command roundtrip keeps sender client id`() {
        val cmd = JamCommand(
            token = "tok",
            action = "REQUEST_TAKEOVER",
            requesterName = "Misafir-1",
            senderClientId = "cid-1234",
        )
        val decoded = JamPackets.decodeCommand(JamPackets.encodeCommand(cmd))
        assertNotNull(decoded)
        assertEquals("cid-1234", decoded!!.senderClientId)
        assertEquals("Misafir-1", decoded.requesterName)
        assertEquals("REQUEST_TAKEOVER", decoded.action)
    }

    @Test
    fun `legacy command without sender client id decodes to null`() {
        // Eski sürüm misafirin payload'unda senderClientId YOKTUR — decode
        // başarılı olmalı ve alan null kalmalı (host isim-uyumu yedeğine döner).
        val raw = """{"token":"k","action":"REQUEST_TAKEOVER","requesterName":"Ali"}"""
        val decoded = JamPackets.decodeCommand(raw)
        assertNotNull(decoded)
        assertNull(decoded!!.senderClientId)
        assertEquals("Ali", decoded.requesterName)
    }

    // --- JamStatePacket.takeOverTargetClientId -----------------------------

    @Test
    fun `takeover target client id roundtrip`() {
        val packet = JamStatePacket(
            hostName = "Host",
            takeOver = true,
            takeOverTarget = "Misafir-1",
            takeOverTargetClientId = "cid-1234",
        )
        val decoded = JamPackets.decodeState(JamPackets.encodeState(packet))
        assertNotNull(decoded)
        assertTrue(decoded!!.takeOver)
        assertEquals("Misafir-1", decoded.takeOverTarget)
        assertEquals("cid-1234", decoded.takeOverTargetClientId)
    }

    @Test
    fun `legacy takeover state without client id decodes to null`() {
        // Eski sürüm host'un devir paketi: yalnız takeOverTarget — yeni misafir
        // isim-uyumu yedeğiyle eşleşmeyi sürdürebilmeli.
        val decoded = JamPackets.decodeState(
            """{"ok":true,"hostName":"X","takeOver":true,"takeOverTarget":"Misafir-1"}""",
        )
        assertNotNull(decoded)
        assertTrue(decoded!!.takeOver)
        assertEquals("Misafir-1", decoded.takeOverTarget)
        assertNull(decoded.takeOverTargetClientId)
        assertNull(decoded.note)
    }

    // --- JamStatePacket.note (host_lost / LWT) -----------------------------

    @Test
    fun `host lost note roundtrip`() {
        val lost = JamStatePacket(note = JamPackets.NOTE_HOST_LOST)
        val decoded = JamPackets.decodeState(JamPackets.encodeState(lost))
        assertNotNull(decoded)
        assertEquals(JamPackets.NOTE_HOST_LOST, decoded!!.note)
        // Boş playback: misafir mirrorPlayback'ta videoId blank → dokunmaz
        assertTrue(decoded.playback.videoId.isEmpty())
        assertTrue(!decoded.takeOver)
    }

    @Test
    fun `unknown note value is tolerated`() {
        val decoded = JamPackets.decodeState("""{"ok":true,"note":"something_else"}""")
        assertNotNull(decoded)
        assertEquals("something_else", decoded!!.note)
    }
}

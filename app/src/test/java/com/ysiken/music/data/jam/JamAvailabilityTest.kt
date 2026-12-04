package com.ysiken.music.data.jam

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Test

/** v1.0.3 kill-switch: bayrak kapalıyken MQTT yolu tamamen no-op olmalı. */
class JamAvailabilityTest {

    @After
    fun tearDown() {
        JamAvailability.enabled = false
    }

    @Test
    fun `kill switch defaults to disabled`() {
        assertFalse(JamAvailability.enabled)
    }

    @Test
    fun `disabled link does not connect or publish`() = runBlocking {
        val link = JamInternetLink(room = "KILLSWITCH", isHost = true)
        link.connect()
        assertFalse(link.publishStateImportant(JamStatePacket()))
        assertFalse(link.publishCommand(JamCommand(action = "ping")))
        link.publishHostLost()
    }
}

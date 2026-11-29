package com.ysiken.music.ui.hifi

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiFiRequestGuardTest {

    @Test
    fun `only the newest search may publish its result`() {
        assertTrue(isCurrentHiFiSearch(3, 3))
        assertFalse(isCurrentHiFiSearch(2, 3))
    }

    @Test
    fun `track load publishes only while its request and container remain active`() {
        assertTrue(isCurrentHiFiTrackLoad(4, 4, "item-a", "item-a"))
        assertFalse(isCurrentHiFiTrackLoad(3, 4, "item-a", "item-a"))
        assertFalse(isCurrentHiFiTrackLoad(4, 4, "item-a", "item-b"))
        assertFalse(isCurrentHiFiTrackLoad(4, 4, "item-a", null))
    }
}

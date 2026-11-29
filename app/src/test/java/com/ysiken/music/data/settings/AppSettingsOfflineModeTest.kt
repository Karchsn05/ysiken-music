package com.ysiken.music.data.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSettingsOfflineModeTest {

    @Test
    fun `default offlineMode is false`() {
        val settings = AppSettings(jamDisplayName = "TestPhone")
        assertFalse(settings.offlineMode)
    }

    @Test
    fun `copy with offlineMode updates correctly`() {
        val settings = AppSettings(jamDisplayName = "TestPhone")
        val offline = settings.copy(offlineMode = true)
        assertTrue(offline.offlineMode)
    }
}

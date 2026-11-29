package com.ysiken.music.ui.cache

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CacheEntryPolicyTest {

    @Test
    fun `savePermanently is allowed only for fullyCached non-downloaded non-busy entries`() {
        val fullReady = CacheEntryUi(
            videoId = "vid1",
            title = "Song 1",
            artist = "Artist 1",
            thumbnail = "",
            bytes = 4_000_000L,
            downloaded = false,
            busy = false,
            fullyCached = true,
        )
        assertTrue(canSaveCacheEntryPermanently(fullReady))

        assertFalse(canSaveCacheEntryPermanently(fullReady.copy(fullyCached = false)))
        assertFalse(canSaveCacheEntryPermanently(fullReady.copy(downloaded = true)))
        assertFalse(canSaveCacheEntryPermanently(fullReady.copy(busy = true)))
    }
}

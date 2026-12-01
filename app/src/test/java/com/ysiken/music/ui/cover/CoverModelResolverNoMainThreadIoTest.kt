package com.ysiken.music.ui.cover

import android.app.Application
import android.os.StrictMode
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.ysiken.music.core.player.NowPlaying
import com.ysiken.music.core.player.QueueEntry
import com.ysiken.music.domain.model.Song
import com.ysiken.music.ui.library.coverThumbModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CoverModelResolverNoMainThreadIoTest {

    @Test
    fun `non-existent local paths are normalized as single model without synchronous File stat`() {
        val previousPolicy = StrictMode.getThreadPolicy()
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .penaltyDeath()
                .build(),
        )
        try {
            val missingThumb = " /nonexistent/m3b/missing_thumb.jpg "
            val missingCover = "/nonexistent/m3b/missing_cover.jpg"

            assertTrue(isReadableLocalCoverPath(missingThumb))
            assertTrue(isReadableLocalCoverPath("file:///nonexistent/m3b/file.jpg"))
            assertTrue(isReadableLocalCoverPath("content://media/external/audio/albumart/999"))
            assertFalse(isReadableLocalCoverPath("https://example.invalid/thumb.jpg"))
            assertFalse(isReadableLocalCoverPath("   "))
            assertFalse(isReadableLocalCoverPath("file://   "))
            assertFalse(isReadableLocalCoverPath("content://"))
            assertFalse(isReadableLocalCoverPath("/"))

            val songModel: String? = Song(
                videoId = "vk:nonexistent_1",
                title = "Missing Local",
                artist = "Artist",
                thumbnail = "https://example.invalid/remote.jpg",
                thumbnailHigh = "https://example.invalid/remote_hi.jpg",
                localThumbPath = missingThumb,
                localCoverPath = missingCover,
            ).coverModel(preferHighRes = false)

            assertEquals("/nonexistent/m3b/missing_thumb.jpg", songModel)

            val fallbackToLocalCover: String? = Song(
                videoId = "vk:nonexistent_2",
                title = "Local Cover Fallback",
                artist = "Artist",
                thumbnail = "https://example.invalid/remote.jpg",
                localThumbPath = "   ",
                localCoverPath = missingCover,
            ).coverModel(preferHighRes = false)
            assertEquals(missingCover, fallbackToLocalCover)

            val highResNowPlaying: String? = NowPlaying(
                videoId = "archive:item_1",
                title = "Now Playing",
                artist = "Artist",
                thumbnail = "https://example.invalid/np_low.jpg",
                thumbnailHigh = "https://example.invalid/np_high.jpg",
                localThumbPath = missingThumb,
                localCoverPath = missingCover,
                durationSec = 180L,
            ).coverModel(preferHighRes = true)

            assertEquals(missingCover, highResNowPlaying)

            val highResRemoteNowPlaying: String? = NowPlaying(
                videoId = "archive:item_2",
                title = "Now Playing Remote",
                artist = "Artist",
                thumbnail = "https://example.invalid/np_low.jpg",
                thumbnailHigh = "https://example.invalid/np_high.jpg",
                localThumbPath = null,
                localCoverPath = null,
                durationSec = 180L,
            ).coverModel(preferHighRes = true)
            assertEquals("https://example.invalid/np_high.jpg", highResRemoteNowPlaying)

            assertEquals(
                "/nonexistent/m3b/missing_thumb.jpg",
                coverThumbModel(
                    localThumbPath = missingThumb,
                    thumbnail = "https://example.invalid/fallback.jpg",
                    localCoverPath = missingCover,
                ),
            )
            assertEquals(
                missingCover,
                coverThumbModel(
                    localThumbPath = "  ",
                    thumbnail = "https://example.invalid/fallback.jpg",
                    localCoverPath = missingCover,
                ),
            )
            assertNull(coverThumbModel(localThumbPath = null, thumbnail = "", localCoverPath = null))
        } finally {
            StrictMode.setThreadPolicy(previousPolicy)
        }
    }

    @Test
    fun `fake youtube url synthesis remains blocked for vk archive shazam and device-audio ids`() {
        for (nonYtId in listOf("vk:123", "archive:abc", "shazam:999", "device-audio:77", "custom:source")) {
            val model = resolveSongCoverModel(
                videoId = nonYtId,
                localThumbPath = null,
                localCoverPath = null,
                thumbnail = "",
                thumbnailHigh = null,
            )
            assertNull("Expected null cover model for $nonYtId", model)

            val queueModel = QueueEntry(
                videoId = nonYtId,
                title = "Track",
                artist = "Artist",
                thumbnail = "",
                durationSec = 120L,
                isCurrent = false,
            ).coverModel()
            assertNull("Expected null queue cover model for $nonYtId", queueModel)
        }

        val genuineYt = resolveSongCoverModel(videoId = "dQw4w9WgXcQ", thumbnail = "")
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", genuineYt)
    }

    @Test
    fun `coverModel returns single String and brandLogoCoverPainter reuses cached singleton instance`() {
        val songA = Song(
            videoId = "dQw4w9WgXcQ",
            title = "Title",
            artist = "Artist",
            thumbnail = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            thumbnailHigh = "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg",
        )
        val songB = songA.copy()

        val first: String? = songA.coverModel(preferHighRes = false)
        val second: String? = songB.coverModel(preferHighRes = false)

        assertTrue(first is String)
        assertEquals(first, second)

        val accent = Color(0xFF991616)
        val painterA = brandLogoCoverPainter(primaryColor = accent, frameless = false)
        val painterB = brandLogoCoverPainter(primaryColor = accent, frameless = false)
        assertSame(painterA, painterB)
        assertEquals(Size.Unspecified, painterA.intrinsicSize)
    }
}

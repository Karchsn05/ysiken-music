package com.ysiken.music.data.local

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class LocalAudioArtworkResolverTest {

    private lateinit var context: Context
    private lateinit var coversDir: File

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        coversDir = File(context.filesDir, "covers")
        coversDir.deleteRecursively()
    }

    @After
    fun tearDown() {
        coversDir.deleteRecursively()
    }

    @Test
    fun `resolve uses MediaStore loadThumbnail when available and caches files on disk`() {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        var probeCalls = 0
        val probe = object : LocalArtworkProbe {
            override fun loadMediaStoreThumbnail(contentUri: Uri): Bitmap? {
                probeCalls++
                return bitmap
            }

            override fun openAlbumArtBytes(albumArtUri: Uri): ByteArray? =
                error("albumArt should not be queried when loadThumbnail succeeds")

            override fun extractEmbeddedPicture(contentUri: Uri, filePath: String?): ByteArray? =
                error("embeddedPicture should not be queried when loadThumbnail succeeds")
        }
        val resolver = LocalAudioArtworkResolver(context, probe)

        val first = resolver.resolve(
            id = 101L,
            contentUri = Uri.parse("content://media/external/audio/media/101"),
            albumId = 55L,
        )

        assertNotNull(first.localThumbPath)
        assertNotNull(first.localCoverPath)
        assertTrue(File(first.localThumbPath!!).exists())
        assertTrue(File(first.localCoverPath!!).exists())
        assertTrue(first.thumbnail.startsWith("file:"))
        assertEquals(1, probeCalls)

        // Second call hits disk cache without invoking probe again.
        val second = resolver.resolve(
            id = 101L,
            contentUri = Uri.parse("content://media/external/audio/media/101"),
            albumId = 55L,
        )
        assertEquals(first.localThumbPath, second.localThumbPath)
        assertEquals(1, probeCalls)
    }

    @Test
    fun `resolve falls back to embeddedPicture when albumart URI is unbacked`() {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
        var albumArtChecked = false
        var embeddedChecked = false
        val probe = object : LocalArtworkProbe {
            override fun loadMediaStoreThumbnail(contentUri: Uri): Bitmap? = null

            override fun openAlbumArtBytes(albumArtUri: Uri): ByteArray? {
                albumArtChecked = true
                return null // Simulates unbacked content://media/external/audio/albumart/<albumId>
            }

            override fun extractEmbeddedPicture(contentUri: Uri, filePath: String?): ByteArray? {
                embeddedChecked = true
                return fakeJpeg
            }
        }
        val resolver = LocalAudioArtworkResolver(context, probe)

        val resolved = resolver.resolve(
            id = 202L,
            contentUri = Uri.parse("content://media/external/audio/media/202"),
            albumId = 999L,
            filePath = "/storage/emulated/0/Music/song.mp3",
        )

        assertTrue(albumArtChecked)
        assertTrue(embeddedChecked)
        assertEquals(File(coversDir, "local_202_thumb.jpg").absolutePath, resolved.localThumbPath)
        assertEquals(File(coversDir, "local_202_cover.jpg").absolutePath, resolved.localCoverPath)
        assertTrue(File(resolved.localThumbPath!!).length() > 0L)
        assertTrue(resolved.thumbnail.startsWith("file:"))
    }

    @Test
    fun `resolve falls back to albumart stream when loadThumbnail returns null`() {
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val probe = object : LocalArtworkProbe {
            override fun loadMediaStoreThumbnail(contentUri: Uri): Bitmap? = null
            override fun openAlbumArtBytes(albumArtUri: Uri): ByteArray? = fakePng
            override fun extractEmbeddedPicture(contentUri: Uri, filePath: String?): ByteArray? =
                error("embeddedPicture should not run if albumart stream succeeded")
        }
        val resolver = LocalAudioArtworkResolver(context, probe)

        val resolved = resolver.resolve(
            id = 303L,
            contentUri = Uri.parse("content://media/external/audio/media/303"),
            albumId = 77L,
        )

        assertNotNull(resolved.localThumbPath)
        assertNotNull(resolved.localCoverPath)
        assertTrue(File(resolved.localThumbPath!!).exists())
    }

    @Test
    fun `resolve returns empty thumbnail and null paths with negative cache when no artwork exists`() {
        var now = 1_000L
        var probeCount = 0
        val probe = object : LocalArtworkProbe {
            override fun loadMediaStoreThumbnail(contentUri: Uri): Bitmap? {
                probeCount++
                return null
            }

            override fun openAlbumArtBytes(albumArtUri: Uri): ByteArray? = null
            override fun extractEmbeddedPicture(contentUri: Uri, filePath: String?): ByteArray? = null
        }
        val resolver = LocalAudioArtworkResolver(
            context = context,
            probe = probe,
            nowMs = { now },
            negativeCacheTtlMs = 60_000L,
        )

        val first = resolver.resolve(
            id = 404L,
            contentUri = Uri.parse("content://media/external/audio/media/404"),
            albumId = 888L,
        )
        assertNull(first.localThumbPath)
        assertNull(first.localCoverPath)
        assertEquals("", first.thumbnail)
        assertTrue(resolver.isNegativelyCached(404L))
        assertEquals(1, probeCount)

        // Within TTL, negative cache avoids re-probing.
        val second = resolver.resolve(
            id = 404L,
            contentUri = Uri.parse("content://media/external/audio/media/404"),
            albumId = 888L,
        )
        assertEquals("", second.thumbnail)
        assertEquals(1, probeCount)

        // Clearing negative cache allows re-probing.
        resolver.clearNegativeCache()
        assertFalse(resolver.isNegativelyCached(404L))
        resolver.resolve(
            id = 404L,
            contentUri = Uri.parse("content://media/external/audio/media/404"),
            albumId = 888L,
        )
        assertEquals(2, probeCount)
    }
}

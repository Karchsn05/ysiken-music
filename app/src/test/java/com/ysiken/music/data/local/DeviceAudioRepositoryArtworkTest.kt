package com.ysiken.music.data.local

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeviceAudioRepositoryArtworkTest {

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
    fun `queryTracks returns immediately without blocking on artwork extraction and uses disk cache when present`() = runBlocking {
        // Pre-cache cover for track 1 on disk; leave track 2 uncached.
        coversDir.mkdirs()
        val cachedThumb = File(coversDir, "local_1_thumb.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val cachedCover = File(coversDir, "local_1_cover.jpg").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }

        val cursor = MatrixCursor(
            arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.Audio.Media.IS_MUSIC,
                MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.DATE_ADDED,
                @Suppress("DEPRECATION")
                MediaStore.Audio.Media.DATA,
            ),
        )
        cursor.addRow(arrayOf<Any?>(1L, "Cached Song", "Artist A", "Album A", 180_000L, "cached.mp3", 1, 10L, 100L, "/music/cached.mp3"))
        cursor.addRow(arrayOf<Any?>(2L, "Uncached Song", "Artist B", "Album B", 200_000L, "uncached.mp3", 1, 20L, 200L, "/music/uncached.mp3"))

        ShadowContentResolver.registerProviderInternal(
            MediaStore.AUTHORITY,
            object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor = cursor
                override fun getType(uri: Uri): String? = null
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
            },
        )

        val probeStarted = CountDownLatch(1)
        val allowProbeFinish = CountDownLatch(1)
        val probeCalls = AtomicInteger(0)
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val resolver = LocalAudioArtworkResolver(
            context = context,
            probe = object : LocalArtworkProbe {
                override fun loadMediaStoreThumbnail(contentUri: Uri): Bitmap? {
                    probeCalls.incrementAndGet()
                    probeStarted.countDown()
                    allowProbeFinish.await(5, TimeUnit.SECONDS)
                    return bitmap
                }

                override fun openAlbumArtBytes(albumArtUri: Uri): ByteArray? = null
                override fun extractEmbeddedPicture(contentUri: Uri, filePath: String?): ByteArray? = null
            },
        )
        val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = DeviceAudioRepository(
                context = context,
                artworkResolver = resolver,
                ioDispatcher = Dispatchers.IO,
                backgroundScope = bgScope,
            )

            // queryTracks() must return immediately while probe is still blocked!
            val songs = repo.queryTracks()
            assertEquals(2, songs.size)

            val first = songs.first { it.videoId == "device-audio:1" }
            assertEquals(cachedThumb.absolutePath, first.localThumbPath)
            assertEquals(cachedCover.absolutePath, first.localCoverPath)
            assertTrue(first.thumbnail.startsWith("file:"))

            val second = songs.first { it.videoId == "device-audio:2" }
            assertNull(second.localThumbPath)
            assertNull(second.localCoverPath)
            assertEquals("content://media/external/audio/albumart/20", second.thumbnail)

            // Background warmup should probe only the uncached track (id=2).
            assertTrue("Expected background warmup to start", probeStarted.await(3, TimeUnit.SECONDS))
            allowProbeFinish.countDown()

            // Wait briefly for background write to finish and verify disk cache populated for id=2.
            val deadline = System.currentTimeMillis() + 3_000L
            while (!File(coversDir, "local_2_thumb.jpg").exists() && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
            }
            assertTrue(File(coversDir, "local_2_thumb.jpg").length() > 0L)
            assertEquals(1, probeCalls.get())
        } finally {
            allowProbeFinish.countDown()
            bgScope.cancel()
        }
    }

    @Test
    fun `observeChanges preserves negativeCache across MediaStore ContentObserver ticks`() = runBlocking {
        val resolver = LocalAudioArtworkResolver(
            context = context,
            probe = object : LocalArtworkProbe {
                override fun loadMediaStoreThumbnail(contentUri: Uri): Bitmap? = null
                override fun openAlbumArtBytes(albumArtUri: Uri): ByteArray? = null
                override fun extractEmbeddedPicture(contentUri: Uri, filePath: String?): ByteArray? = null
            },
        )
        resolver.resolve(
            id = 555L,
            contentUri = Uri.parse("content://media/external/audio/media/555"),
            albumId = null,
        )
        assertTrue(resolver.isNegativelyCached(555L))

        val repo = DeviceAudioRepository(context = context, artworkResolver = resolver)
        val initial = repo.observeChanges().first()
        assertNotNull(initial)

        // Simulate MediaStore change notification
        context.contentResolver.notifyChange(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, null)
        assertTrue(
            "MediaStore ContentObserver tick must not wipe negativeCache",
            resolver.isNegativelyCached(555L),
        )
    }
}

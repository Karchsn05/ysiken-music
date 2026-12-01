package com.ysiken.music.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil.Coil
import coil.EventListener
import coil.ImageLoader
import coil.request.ErrorResult
import coil.request.ImageRequest
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.ysiken.music.domain.model.Song
import com.ysiken.music.ui.components.SongItem
import com.ysiken.music.ui.cover.brandLogoCoverPainter
import com.ysiken.music.ui.cover.coverModel
import com.ysiken.music.ui.cover.resolveSongCoverModel
import com.ysiken.music.ui.library.PlaylistCoverCell
import com.ysiken.music.ui.theme.YMusicTheme
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = RobolectricDeviceQualifiers.Pixel7, sdk = [34])
class SongItemCoverFallbackTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        Coil.reset()
    }

    private fun installAlwaysFailingCoilLoader(
        context: Context,
        errorCount: AtomicInteger = AtomicInteger(0),
    ): AtomicInteger {
        val failingClient = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                },
            )
            .build()
        val loader = ImageLoader.Builder(context)
            .okHttpClient(failingClient)
            .eventListener(
                object : EventListener {
                    override fun onError(request: ImageRequest, result: ErrorResult) {
                        errorCount.incrementAndGet()
                    }
                },
            )
            .build()
        Coil.setImageLoader(loader)
        return errorCount
    }

    @Test
    fun `resolveSongCoverModel excludes non-youtube prefixes and resolves single O1 model`() {
        val tempDir = kotlin.io.path.createTempDirectory("cover_test_").toFile()
        try {
            val validFile = File(tempDir, "valid.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val validFileUri = "file:///" + validFile.absolutePath.replace('\\', '/').trimStart('/')
            val missingLocalPath = "/nonexistent/cover_test/missing.jpg"

            // device-audio with no art must NOT construct ytimg URL
            assertNull(
                resolveSongCoverModel(
                    videoId = "device-audio:42",
                    localThumbPath = null,
                    thumbnail = "",
                ),
            )

            // vk:/archive:/shazam: with no local cover must NEVER construct ytimg URL,
            // and missing local paths are kept as O(1) model without synchronous stat()
            for (prefixId in listOf("vk:audio_123", "archive:item_9", "shazam:xyz")) {
                val noCoverModel = resolveSongCoverModel(
                    videoId = prefixId,
                    localThumbPath = null,
                    thumbnail = "",
                )
                assertNull("Expected null model for $prefixId with no cover but got $noCoverModel", noCoverModel)

                val localModel = resolveSongCoverModel(
                    videoId = prefixId,
                    localThumbPath = missingLocalPath,
                    thumbnail = "",
                )
                assertEquals(missingLocalPath, localModel)
            }

            // Local thumb path takes priority over remote thumbnail without allocating a candidate list
            assertEquals(
                missingLocalPath,
                resolveSongCoverModel(
                    videoId = "vk:with_remote",
                    localThumbPath = missingLocalPath,
                    thumbnail = "https://example.invalid/cover.jpg",
                ),
            )

            // Local file URI is preferred over remote thumbnail
            assertEquals(
                validFileUri,
                resolveSongCoverModel(
                    videoId = "dQw4w9WgXcQ",
                    localThumbPath = validFileUri,
                    thumbnail = "https://example.invalid/cover.jpg",
                ),
            )

            // Genuine YouTube ID with blank thumbnail resolves hqdefault.jpg
            assertEquals(
                "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                Song(videoId = "dQw4w9WgXcQ", title = "YT", artist = "A").coverModel(),
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `SongItem renders SongCover logo when device-audio has empty album art`() {
        val context = RuntimeEnvironment.getApplication()
        installAlwaysFailingCoilLoader(context)

        val emptyLocalSong = Song(
            videoId = "device-audio:101",
            title = "Local Track Empty Art",
            artist = "Local Artist",
            thumbnail = "",
        )

        composeRule.setContent {
            YMusicTheme {
                SongItem(
                    song = emptyLocalSong,
                    isDownloaded = false,
                    isDownloading = false,
                    downloadProgress = 0,
                    onClick = {},
                    onDownload = {},
                    onOptions = {},
                )
            }
        }
        composeRule.onNodeWithTag("song_cover_fallback", useUnmergedTree = true)
            .assertExists()
            .assertWidthIsAtLeast(40.dp)
            .assertHeightIsAtLeast(40.dp)
        composeRule.onNodeWithTag("app_brand_logo", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `SongItem renders SongCover logo for vk and archive songs without local cover`() {
        val context = RuntimeEnvironment.getApplication()
        installAlwaysFailingCoilLoader(context)

        val vkSong = Song(
            videoId = "vk:audio_555",
            title = "VK Hi-Fi Track",
            artist = "VK Artist",
            thumbnail = "",
            localThumbPath = null,
        )

        composeRule.setContent {
            YMusicTheme {
                SongItem(
                    song = vkSong,
                    isDownloaded = true,
                    isDownloading = false,
                    downloadProgress = 100,
                    onClick = {},
                    onDownload = {},
                    onOptions = {},
                )
            }
        }
        composeRule.onNodeWithTag("song_cover_fallback", useUnmergedTree = true)
            .assertExists()
            .assertWidthIsAtLeast(1.dp)
            .assertHeightIsAtLeast(1.dp)
        composeRule.onNodeWithTag("app_brand_logo", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `SongItem renders broken URI and missing local path with zero recomposition and no tree swap`() {
        val context = RuntimeEnvironment.getApplication()
        val coilErrors = installAlwaysFailingCoilLoader(context)

        val brokenUriLocalSong = Song(
            videoId = "device-audio:102",
            title = "Local Track Invalid Art URI",
            artist = "Local Artist",
            thumbnail = "content://media/external/audio/albumart/999999",
        )
        val missingLocalCoverSong = Song(
            videoId = "archive:missing_cover_track",
            title = "Missing File Track",
            artist = "Archive Artist",
            thumbnail = "",
            localThumbPath = "/non/existent/path/missing_thumb.jpg",
        )
        val remote404Song = Song(
            videoId = "dQw4w9WgXcQ",
            title = "Remote 404 Track",
            artist = "Remote Artist",
            thumbnail = "https://example.invalid/404.jpg",
        )

        val compositionCount = AtomicInteger(0)
        composeRule.setContent {
            YMusicTheme {
                SideEffect {
                    compositionCount.incrementAndGet()
                }
                SongItem(
                    song = brokenUriLocalSong,
                    isDownloaded = false,
                    isDownloading = false,
                    downloadProgress = 0,
                    onClick = {},
                    onDownload = {},
                    onOptions = {},
                )
                SongItem(
                    song = missingLocalCoverSong,
                    isDownloaded = true,
                    isDownloading = false,
                    downloadProgress = 100,
                    onClick = {},
                    onDownload = {},
                    onOptions = {},
                )
                SongItem(
                    song = remote404Song,
                    isDownloaded = false,
                    isDownloading = false,
                    downloadProgress = 0,
                    onClick = {},
                    onDownload = {},
                    onOptions = {},
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            coilErrors.get() >= 3
        }
        composeRule.waitForIdle()

        // Zero Compose tree mutation: SongCover is NOT swapped in when AsyncImage errors;
        // Coil's static error BrandLogoCoverPainter draws directly inside AsyncImage's Canvas.
        composeRule.onNodeWithTag("song_cover_fallback", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(
            "AsyncImage failure must NOT trigger parent recomposition (zero candidateIndex/loadFailed churn)",
            1,
            compositionCount.get(),
        )
    }

    @Test
    fun `brandLogoCoverPainter draws dark backdrop and brand mark with zero state`() {
        val painter = brandLogoCoverPainter(primaryColor = Color(0xFF991616), frameless = false)
        val bitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        val imageBitmap = bitmap.asImageBitmap()
        val canvas = Canvas(imageBitmap)
        val drawScope = CanvasDrawScope()
        drawScope.draw(
            density = Density(2f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = canvas,
            size = Size(120f, 120f),
        ) {
            with(painter) {
                draw(size)
            }
        }
        val cornerPixel = bitmap.getPixel(0, 0)
        val centerPixel = bitmap.getPixel(60, 60)
        val cornerAlpha = (cornerPixel ushr 24) and 0xFF
        assertEquals(255, cornerAlpha)
        assertNotEquals(cornerPixel, centerPixel)
        val pixels = IntArray(120 * 120)
        bitmap.getPixels(pixels, 0, 120, 0, 0, 120, 120)
        assertTrue(pixels.any { it != cornerPixel })
    }

    @Test
    fun `PlaylistCoverCell renders static fallback when model is null`() {
        val context = RuntimeEnvironment.getApplication()
        installAlwaysFailingCoilLoader(context)

        composeRule.setContent {
            YMusicTheme {
                PlaylistCoverCell(model = null)
            }
        }
        composeRule.onNodeWithTag("playlist_cover_fallback").assertExists()
    }

    @Test
    fun `PlaylistCoverCell avoids Compose tree swap and recomposition on 404`() {
        val context = RuntimeEnvironment.getApplication()
        val coilErrors = installAlwaysFailingCoilLoader(context)

        val compositionCount = AtomicInteger(0)
        composeRule.setContent {
            YMusicTheme {
                SideEffect {
                    compositionCount.incrementAndGet()
                }
                PlaylistCoverCell(model = "https://example.invalid/404.jpg")
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            coilErrors.get() >= 1
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("playlist_cover_fallback").assertDoesNotExist()
        assertEquals(1, compositionCount.get())
    }
}

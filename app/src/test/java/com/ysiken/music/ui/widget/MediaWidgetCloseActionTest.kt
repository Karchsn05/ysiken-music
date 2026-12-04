package com.ysiken.music.ui.widget

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import com.ysiken.music.MusicApp
import com.ysiken.music.R
import com.ysiken.music.core.player.PlaybackService
import com.ysiken.music.data.player.PlaybackPersistence
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MediaWidgetCloseActionTest {

    private fun findLayoutFile(): File {
        val candidates = listOf(
            File("src/main/res/layout/widget_media_compact.xml"),
            File("app/src/main/res/layout/widget_media_compact.xml"),
            File("../app/src/main/res/layout/widget_media_compact.xml"),
            com.ysiken.music.testutil.ProjectPaths.appFile(
                "src/main/res/layout/widget_media_compact.xml",
            ),
        )
        return candidates.firstOrNull { it.exists() && it.isFile }
            ?: error("Cannot locate widget_media_compact.xml")
    }

    @Test
    fun `widget layout uses ic_close and close contentDescription for btn_stop`() {
        val xml = findLayoutFile().readText()
        val btnStopBlock = xml.substringAfter("android:id=\"@+id/btn_stop\"")
            .substringBefore("/>")
        assertTrue(
            "btn_stop must use @drawable/ic_close",
            btnStopBlock.contains("@drawable/ic_close"),
        )
        assertFalse(
            "btn_stop must not use @drawable/ic_stop_filled",
            btnStopBlock.contains("@drawable/ic_stop_filled"),
        )
        assertTrue(
            "btn_stop must use @string/cd_close",
            btnStopBlock.contains("@string/cd_close"),
        )

        val context = RuntimeEnvironment.getApplication()
        val root = LayoutInflater.from(context).inflate(R.layout.widget_media_compact, null)
        val stopButton = root.findViewById<ImageButton>(R.id.btn_stop)
        assertNotNull(stopButton)
        assertEquals(context.getString(R.string.cd_close), stopButton.contentDescription)
    }

    @Test
    fun `widget keeps btn_stop visible on standard 4x1 width when track is active`() {
        assertTrue(shouldShowWidgetCloseButton(250f))
        assertTrue(shouldShowWidgetCloseButton(220f))
        assertFalse(shouldShowWidgetCloseButton(219f))
        assertFalse(shouldShowWidgetCloseButton(120f))

        val context = RuntimeEnvironment.getApplication()
        val activeState = WidgetPlaybackState(
            hasTrack = true,
            title = "Test Song",
            artist = "Test Artist",
            isPlaying = true,
            positionMs = 15_000L,
            durationMs = 180_000L,
        )

        val parent4x1 = FrameLayout(context)
        val rv4x1 = MediaWidgetBridge.buildCompactViewsForTest(
            context = context,
            widthDp = 250f,
            heightDp = 90f,
            state = activeState,
        )
        val applied4x1 = rv4x1.apply(context, parent4x1)
        assertEquals(View.VISIBLE, applied4x1.findViewById<View>(R.id.btn_stop).visibility)
        assertEquals(View.VISIBLE, applied4x1.findViewById<View>(R.id.widget_content_row).visibility)
        assertEquals(View.GONE, applied4x1.findViewById<View>(R.id.widget_empty_logo).visibility)

        val parentNarrow = FrameLayout(context)
        val rvNarrow = MediaWidgetBridge.buildCompactViewsForTest(
            context = context,
            widthDp = 120f,
            heightDp = 90f,
            state = activeState,
        )
        val appliedNarrow = rvNarrow.apply(context, parentNarrow)
        assertEquals(View.GONE, appliedNarrow.findViewById<View>(R.id.btn_stop).visibility)
    }

    @Test
    fun `ACTION_STOP when service is stopped clears widget and persistence without startForegroundService`() {
        val app = RuntimeEnvironment.getApplication()
        val shadowApp = Shadows.shadowOf(app)
        // Drain any prior service intents
        while (shadowApp.nextStartedService != null) { /* drain */ }

        assertFalse(PlaybackService.isRunning)

        val persistence = PlaybackPersistence(app)
        persistence.save(
            PlaybackPersistence.PersistedPlayback(
                tracks = listOf(
                    PlaybackPersistence.PersistedTrack(
                        videoId = "abc123",
                        title = "Persisted Track",
                        artist = "Persisted Artist",
                        durationSec = 200L,
                        thumbnail = "https://example.invalid/t.jpg",
                    ),
                ),
                index = 0,
                positionMs = 25_000L,
                savedAt = 1_700_000_000_000L,
            ),
        )
        assertNotNull(persistence.load())

        MediaWidgetBridge.pushState(
            app,
            WidgetPlaybackState(
                hasTrack = true,
                title = "Active Widget Track",
                artist = "Active Artist",
                isPlaying = true,
                positionMs = 10_000L,
                durationMs = 120_000L,
            ),
        )
        assertTrue(MediaWidgetBridge.currentStateForTest().hasTrack)

        val provider = MediaWidgetProvider()
        provider.onReceive(
            app,
            Intent(app, MediaWidgetProvider::class.java).apply {
                action = MediaWidgetProvider.ACTION_STOP
            },
        )

        // Must never launch PlaybackService as FGS on ACTION_STOP when service is stopped (API 37 FGS WIU)
        assertNull(
            "ACTION_STOP must never call startForegroundService/startService when service is stopped",
            shadowApp.nextStartedService,
        )

        // Persisted playback and widget state must both be cleared
        assertNull(persistence.load())
        val clearedState = MediaWidgetBridge.currentStateForTest()
        assertFalse(clearedState.hasTrack)
        assertFalse(clearedState.isPlaying)

        val prefs = app.getSharedPreferences("media_widget_state", Context.MODE_PRIVATE)
        assertFalse(prefs.getBoolean("has_track", true))

        // Rendered empty widget state must show logo and hide content row
        val emptyViews = MediaWidgetBridge.buildCompactViewsForTest(
            context = app,
            widthDp = 250f,
            heightDp = 90f,
            state = clearedState,
        ).apply(app, FrameLayout(app))
        assertEquals(View.GONE, emptyViews.findViewById<View>(R.id.widget_content_row).visibility)
        assertEquals(View.VISIBLE, emptyViews.findViewById<View>(R.id.widget_empty_logo).visibility)
    }

    @Test
    fun `content uri artwork decoder falls back from openInputStream to loadThumbnail then embeddedPicture`() {
        val context = RuntimeEnvironment.getApplication()
        val uri = Uri.parse("content://media/external/audio/media/999")
        val thumbBmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val embeddedBmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)

        val fromLoadThumb = MediaWidgetBridge.decodeContentUriBitmap(
            context = context,
            uri = uri,
            openStream = { null },
            loadPlatformThumbnail = { thumbBmp },
            extractEmbedded = { embeddedBmp },
        )
        assertSame(thumbBmp, fromLoadThumb)

        val fromEmbedded = MediaWidgetBridge.decodeContentUriBitmap(
            context = context,
            uri = uri,
            openStream = { null },
            loadPlatformThumbnail = { null },
            extractEmbedded = { embeddedBmp },
        )
        assertSame(embeddedBmp, fromEmbedded)

        val allFailed = MediaWidgetBridge.decodeContentUriBitmap(
            context = context,
            uri = uri,
            openStream = { null },
            loadPlatformThumbnail = { null },
            extractEmbedded = { null },
        )
        assertNull(allFailed)
    }

    @Test
    @Config(application = MusicApp::class, sdk = [34])
    fun `cold ACTION_STOP with MusicApp clears persistence and widget with zero bindService or startService calls`() {
        val app = RuntimeEnvironment.getApplication()
        assertTrue(app is MusicApp)
        val shadowApp = Shadows.shadowOf(app)
        while (shadowApp.nextStartedService != null) { /* drain */ }
        val initialBoundCount = shadowApp.boundServiceConnections.size
        val initialUnboundCount = shadowApp.unboundServiceConnections.size

        assertFalse(PlaybackService.isRunning)

        val persistence = PlaybackPersistence(app)
        persistence.save(
            PlaybackPersistence.PersistedPlayback(
                tracks = listOf(
                    PlaybackPersistence.PersistedTrack(
                        videoId = "cold_stop_1",
                        title = "Cold Track",
                        artist = "Cold Artist",
                        durationSec = 210L,
                        thumbnail = "https://example.invalid/cold.jpg",
                    ),
                ),
                index = 0,
                positionMs = 45_000L,
                savedAt = 1_700_000_000_000L,
            ),
        )
        assertNotNull(persistence.load())

        MediaWidgetBridge.pushState(
            app,
            WidgetPlaybackState(
                hasTrack = true,
                title = "Cold Track",
                artist = "Cold Artist",
                isPlaying = false,
                positionMs = 45_000L,
                durationMs = 210_000L,
            ),
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(MediaWidgetBridge.currentStateForTest().hasTrack)

        MediaWidgetProvider().onReceive(
            app,
            Intent(app, MediaWidgetProvider::class.java).apply {
                action = MediaWidgetProvider.ACTION_STOP
            },
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertNull(
            "Cold ACTION_STOP must never call startService/startForegroundService on PlaybackService",
            shadowApp.nextStartedService,
        )
        assertEquals(
            "Cold ACTION_STOP must not bindService to PlaybackService",
            initialBoundCount,
            shadowApp.boundServiceConnections.size,
        )
        assertEquals(
            "Cold ACTION_STOP must not trigger transient bind/unbind on PlaybackService",
            initialUnboundCount,
            shadowApp.unboundServiceConnections.size,
        )

        assertNull(PlaybackPersistence(app).load())
        assertFalse(MediaWidgetBridge.currentStateForTest().hasTrack)
        val prefs = app.getSharedPreferences("media_widget_state", Context.MODE_PRIVATE)
        assertFalse(prefs.getBoolean("has_track", true))
    }

    @Test
    fun `compact 4x1 widget keeps btn_stop visible without horizontal clipping from 220dp to 320dp`() {
        val context = RuntimeEnvironment.getApplication()
        val density = context.resources.displayMetrics.density
        val activeState = WidgetPlaybackState(
            hasTrack = true,
            title = "Very Long Track Title That Should Ellipsize Cleanly",
            artist = "Very Long Artist Name",
            isPlaying = true,
            positionMs = 30_000L,
            durationMs = 180_000L,
        )

        val widthsDp = listOf(220f, 230f, 240f, 250f, 320f)
        for (widthDp in widthsDp) {
            val widthPx = (widthDp * density).roundToInt()
            val heightPx = (90f * density).roundToInt()
            val parent = FrameLayout(context)
            val rv = MediaWidgetBridge.buildCompactViewsForTest(
                context = context,
                widthDp = widthDp,
                heightDp = 90f,
                state = activeState,
            )
            val applied = rv.apply(context, parent)
            applied.measure(
                View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
            )
            applied.layout(0, 0, widthPx, heightPx)

            val contentRow = applied.findViewById<View>(R.id.widget_content_row)
            val textControls = applied.findViewById<View>(R.id.widget_text_controls)
            val controlsContainer = applied.findViewById<View>(R.id.widget_controls_container)
            val btnStop = applied.findViewById<View>(R.id.btn_stop)

            assertEquals(
                "btn_stop must be VISIBLE at widthDp=$widthDp",
                View.VISIBLE,
                btnStop.visibility,
            )
            assertTrue(
                "btn_stop must have positive measured width at widthDp=$widthDp",
                btnStop.width > 0,
            )

            val stopRightInTextControls = controlsContainer.left + btnStop.right
            val overflowPx = stopRightInTextControls - textControls.width
            assertTrue(
                "btn_stop overflows textControls at widthDp=$widthDp: stopRight=$stopRightInTextControls, textControlsWidth=${textControls.width}, overflowPx=$overflowPx",
                overflowPx <= 0,
            )

            val stopRightInRoot = contentRow.left + textControls.left + stopRightInTextControls
            val maxAllowedRight = widthPx - contentRow.paddingEnd
            assertTrue(
                "btn_stop exceeds root bounds at widthDp=$widthDp: stopRightInRoot=$stopRightInRoot, maxAllowedRight=$maxAllowedRight, rootWidth=$widthPx",
                stopRightInRoot <= maxAllowedRight && stopRightInRoot <= widthPx,
            )
        }
    }
}

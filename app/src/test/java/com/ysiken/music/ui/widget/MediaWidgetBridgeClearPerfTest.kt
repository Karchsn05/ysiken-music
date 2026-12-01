package com.ysiken.music.ui.widget

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Context
import android.os.Looper
import com.ysiken.music.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MediaWidgetBridgeClearPerfTest {

    @After
    fun tearDown() {
        MediaWidgetBridge.onFullRenderThreadCheckForTest = null
    }

    @Test
    fun `MediaWidgetBridge clear resets state immediately and renders off Main thread`() {
        val app = RuntimeEnvironment.getApplication()
        val manager = AppWidgetManager.getInstance(app)
        Shadows.shadowOf(manager).createWidget(
            MediaWidgetProvider::class.java,
            R.layout.widget_media_compact,
        )

        MediaWidgetBridge.pushState(
            app,
            WidgetPlaybackState(
                hasTrack = true,
                title = "Playing Track",
                artist = "Playing Artist",
                isPlaying = true,
                positionMs = 15_000L,
                durationMs = 180_000L,
            ),
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(MediaWidgetBridge.currentStateForTest().hasTrack)

        val latch = CountDownLatch(1)
        val ranOnMainThread = AtomicBoolean(true)
        MediaWidgetBridge.onFullRenderThreadCheckForTest = { isMainThread ->
            ranOnMainThread.set(isMainThread)
            latch.countDown()
        }

        MediaWidgetBridge.clear(app)

        // State and SharedPreferences must be cleared synchronously without waiting for background render
        assertFalse(MediaWidgetBridge.currentStateForTest().hasTrack)
        assertFalse(MediaWidgetBridge.currentStateForTest().isPlaying)
        assertEquals("", MediaWidgetBridge.currentStateForTest().title)
        val prefs = app.getSharedPreferences("media_widget_state", Context.MODE_PRIVATE)
        assertFalse(prefs.getBoolean("has_track", true))

        // Pump main looper so Dispatchers.Main.immediate -> withContext(Dispatchers.Default) executes
        val deadlineMs = System.currentTimeMillis() + 3_000L
        while (latch.count > 0 && System.currentTimeMillis() < deadlineMs) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            latch.await(20, TimeUnit.MILLISECONDS)
        }

        assertEquals("Expected applyFullRenderNow to execute", 0L, latch.count)
        assertFalse(
            "MediaWidgetBridge.clear() must offload applyFullRenderNow to Dispatchers.Default, not Main thread",
            ranOnMainThread.get(),
        )
    }
}

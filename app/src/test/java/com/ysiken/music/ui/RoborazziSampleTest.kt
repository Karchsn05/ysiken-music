package com.ysiken.music.ui

import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = RobolectricDeviceQualifiers.Pixel7)
@ConscryptMode(ConscryptMode.Mode.OFF)
class RoborazziSampleTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun samplePreviewSnapshot() {
        composeTestRule.setContent {
            Text("Ysiken Music Snapshot Engine Active")
        }
        composeTestRule.onRoot().captureRoboImage("build/outputs/roborazzi/sample_preview.png")
    }
}

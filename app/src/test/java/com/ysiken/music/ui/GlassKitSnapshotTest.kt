package com.ysiken.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.ysiken.music.ui.components.GlassCard
import com.ysiken.music.ui.components.GlassCircleButton
import com.ysiken.music.ui.components.GlassHeaderCapsule
import com.ysiken.music.ui.components.GlassPill
import com.ysiken.music.ui.components.LiquidMultiChoiceRow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = RobolectricDeviceQualifiers.Pixel7)
@ConscryptMode(ConscryptMode.Mode.OFF)
class GlassKitSnapshotTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun glassKitComponentsSnapshot() {
        composeTestRule.setContent {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF0F0F12))
                    .padding(24.dp)
            ) {
                Column {
                    GlassHeaderCapsule(
                        backdrop = null,
                        title = "Kitaplık"
                    )

                    Spacer(Modifier.height(16.dp))

                    GlassCard(backdrop = null) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "Şarkı Başlığı",
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White
                            )
                            Text(
                                text = "Sanatçı Adı • 3:45",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.7f)
                            )
                        }
                    }

                    Spacer(Modifier.height(16.dp))

                    Row {
                        GlassPill(
                            backdrop = null,
                            selected = true,
                            onClick = {}
                        ) {
                            Text("Şarkılar", color = Color.White)
                        }

                        Spacer(Modifier.width(8.dp))

                        GlassPill(
                            backdrop = null,
                            selected = false,
                            onClick = {}
                        ) {
                            Text("Albümler", color = Color.White)
                        }

                        Spacer(Modifier.width(16.dp))

                        GlassCircleButton(
                            backdrop = null,
                            onClick = {},
                            icon = Icons.Default.PlayArrow,
                            contentDescription = "Oynat"
                        )
                    }

                    Spacer(Modifier.height(16.dp))

                    LiquidMultiChoiceRow(
                        items = listOf("Tümü", "İndirilenler", "Favoriler"),
                        selectedItem = "Tümü",
                        onItemSelected = {},
                        itemLabel = { it }
                    )
                }
            }
        }
        composeTestRule.onRoot().captureRoboImage("build/outputs/roborazzi/glass_kit_components.png")
    }
}

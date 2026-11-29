package com.ysiken.music.ui.eq

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.backdrop.Backdrop
import com.ysiken.music.core.player.audio.EqBands
import com.ysiken.music.core.player.audio.EqGainCalculator
import com.ysiken.music.core.player.audio.EqPreset
import com.ysiken.music.core.player.audio.EqPresetIds
import com.ysiken.music.core.player.audio.EqPresets
import com.ysiken.music.core.player.audio.EqSettings
import com.ysiken.music.ui.components.GlassCard
import com.ysiken.music.ui.components.GlassCircleButton
import com.ysiken.music.ui.components.GlassHeaderCapsule
import com.ysiken.music.ui.components.GlassPill
import com.ysiken.music.ui.components.GlassTokens
import com.ysiken.music.ui.components.SettingsItemRow
import com.ysiken.music.ui.components.SettingsItemSwitchRow
import com.ysiken.music.ui.components.SettingsSectionHeader
import com.ysiken.music.ui.theme.LocalAppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.round

@Composable
fun EqScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    glassTint: Color = Color.Unspecified,
    backdrop: Backdrop? = null,
    viewModel: EqViewModel = hiltViewModel(),
) {
    val eqSettings by viewModel.eq.collectAsStateWithLifecycle()

    EqContent(
        eq = eqSettings,
        onBack = onBack,
        onEnabledChange = viewModel::setEnabled,
        onPresetSelect = viewModel::selectPreset,
        onBandGainChange = viewModel::setBandGain,
        onPreampChange = viewModel::setPreamp,
        onReset = viewModel::reset,
        modifier = modifier,
        glassTint = glassTint,
        backdrop = backdrop,
    )
}

@Composable
fun EqContent(
    eq: EqSettings,
    onBack: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onPresetSelect: (String) -> Unit,
    onBandGainChange: (Int, Float) -> Unit,
    onPreampChange: (Float) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    glassTint: Color = Color.Unspecified,
    backdrop: Backdrop? = null,
) {
    val appTheme = LocalAppTheme.current
    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val headerSpacing = with(density) { headerHeightPx.toDp() } + GlassTokens.HeaderOffset

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(appTheme.backgroundBrush),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(top = headerSpacing, bottom = GlassTokens.BottomListPad),
        ) {
            // Master Switch
            SettingsItemSwitchRow(
                title = "Ekolayzer",
                subtitle = if (eq.enabled) "10-bant stüdyo işlemcisi aktif" else "Devre dışı (Doğrudan geçiş)",
                checked = eq.enabled,
                onCheckedChange = onEnabledChange,
            )

            Spacer(Modifier.height(12.dp))

            // Presets Selector (Horizontal)
            SettingsSectionHeader("Hazır Profiller")
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = GlassTokens.PadScreenH),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    items = EqPresets.ALL_PRESETS,
                    key = { it.id },
                    contentType = { "preset" },
                ) { preset: EqPreset ->
                    val isSelected = eq.presetId == preset.id
                    GlassPill(
                        backdrop = backdrop,
                        selected = isSelected,
                        tint = glassTint,
                        onClick = { if (eq.enabled) onPresetSelect(preset.id) },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = preset.label,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                fontSize = 13.sp,
                            ),
                        )
                    }
                }

                if (eq.presetId == EqPresetIds.CUSTOM) {
                    item(key = "custom", contentType = "preset") {
                        GlassPill(
                            backdrop = backdrop,
                            selected = true,
                            tint = glassTint,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = "Özel",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                ),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Frequency Response Curve Card
            SettingsSectionHeader("Frekans Tepkisi (20 Hz - 20 kHz)")
            Box(modifier = Modifier.padding(horizontal = GlassTokens.PadScreenH)) {
                GlassCard(
                    backdrop = backdrop,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                        EqResponseCurve(
                            bandGainsDb = eq.bandGainsDb,
                            enabled = eq.enabled,
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // 10 Band Faders (Horizontal scroll)
            SettingsSectionHeader("Frekans Bantları (±12 dB)")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = GlassTokens.PadScreenH),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (i in 0 until EqBands.COUNT) {
                    val label = EqBands.LABELS[i]
                    val gain = eq.bandGainsDb.getOrElse(i) { 0f }
                    EqBandFader(
                        label = label,
                        gainDb = gain,
                        onGainChange = { newGain -> onBandGainChange(i, newGain) },
                        enabled = eq.enabled,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            // Preamp & Headroom Control
            SettingsSectionHeader("Ön Yükseltici & Tavan Payı")
            Box(modifier = Modifier.padding(horizontal = GlassTokens.PadScreenH)) {
                GlassCard(
                    backdrop = backdrop,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Ön Yükseltici (Preamp)",
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                                color = Color.White,
                            )
                            val preampText = remember(eq.preampDb) {
                                String.format(java.util.Locale.US, "%.1f dB", eq.preampDb)
                            }
                            Text(
                                text = preampText,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                color = if (eq.enabled && eq.preampDb != 0f) appTheme.primaryAccent else Color.White.copy(alpha = 0.7f),
                            )
                        }

                        Slider(
                            value = eq.preampDb,
                            onValueChange = { raw ->
                                val stepped = (round(raw * 2f) / 2f).coerceIn(EqBands.MIN_PREAMP_DB, 0f)
                                onPreampChange(stepped)
                            },
                            valueRange = EqBands.MIN_PREAMP_DB..0f,
                            steps = 24,
                            enabled = eq.enabled,
                            colors = SliderDefaults.colors(
                                thumbColor = appTheme.primaryAccent,
                                activeTrackColor = appTheme.primaryAccent,
                                inactiveTrackColor = Color.White.copy(alpha = 0.15f),
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        // Auto Headroom info
                        val autoHeadroom by produceState(0f, eq.bandGainsDb) {
                            value = withContext(Dispatchers.Default) {
                                EqGainCalculator.autoHeadroomDb(eq.bandGainsDb, 48_000)
                            }
                        }
                        val headroomText = if (autoHeadroom < 0f) {
                            String.format(java.util.Locale.US, "Otomatik Headroom: %.1f dB (Seste kırpılma/distorsiyon engellendi)", autoHeadroom)
                        } else {
                            "Otomatik Headroom: 0.0 dB (Düz hat)"
                        }
                        Text(
                            text = headroomText,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = Color.White.copy(alpha = 0.55f),
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Reset Row
            SettingsItemRow(
                title = "Varsayılana Sıfırla",
                subtitle = "Tüm bantları ve ön yükselticiyi 0 dB (Flat) seviyesine getirir",
                icon = Icons.Filled.RestartAlt,
                onClick = onReset,
            )

            Spacer(Modifier.height(80.dp))
        }

        // Fixed Glass Top Bar (overlay pattern)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { headerHeightPx = it.height }
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassCircleButton(
                    backdrop = backdrop,
                    onClick = onBack,
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Geri",
                    tint = glassTint,
                )
                Spacer(Modifier.width(10.dp))
                GlassHeaderCapsule(
                    backdrop = backdrop,
                    title = "Ekolayzer",
                    tint = glassTint,
                )
            }
        }
    }
}

package com.ysiken.music.ui.components

import androidx.compose.runtime.compositionLocalOf

val LocalOfflineMode = compositionLocalOf { false }
val LocalPlayableOfflineIds = compositionLocalOf<Set<String>> { emptySet() }
val LocalPerformanceTier = compositionLocalOf { com.ysiken.music.core.util.DevicePerformanceManager.tierState.value }
val LocalIsLowSpec = compositionLocalOf { com.ysiken.music.core.util.DevicePerformanceManager.isLowSpecDevice }

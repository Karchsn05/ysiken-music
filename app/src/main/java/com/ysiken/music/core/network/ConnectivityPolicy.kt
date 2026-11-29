package com.ysiken.music.core.network

import com.ysiken.music.data.settings.ConnectivityMode
import com.ysiken.music.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

enum class EffectiveNetworkState {
    ONLINE,
    METERED_DATA_SAVER,
    OFFLINE_AUTO,
    OFFLINE_FORCED,
}

internal fun computeEffectiveNetworkState(
    isOnline: Boolean,
    isMetered: Boolean,
    mode: ConnectivityMode,
    legacyOfflineMode: Boolean = false,
): EffectiveNetworkState = when {
    mode == ConnectivityMode.ALWAYS_OFFLINE || legacyOfflineMode -> EffectiveNetworkState.OFFLINE_FORCED
    !isOnline -> EffectiveNetworkState.OFFLINE_AUTO
    mode == ConnectivityMode.DATA_SAVER && isMetered -> EffectiveNetworkState.METERED_DATA_SAVER
    else -> EffectiveNetworkState.ONLINE
}

internal fun computeAllowBackgroundDownload(
    isOnline: Boolean,
    isMetered: Boolean,
    mode: ConnectivityMode,
    legacyOfflineMode: Boolean = false,
    wifiOnlyDownloads: Boolean = false,
): Boolean {
    if (!isOnline || legacyOfflineMode || mode == ConnectivityMode.ALWAYS_OFFLINE) return false
    if (mode == ConnectivityMode.DATA_SAVER && isMetered) return false
    if (wifiOnlyDownloads && isMetered) return false
    return true
}

@Singleton
class ConnectivityPolicy @Inject constructor(
    private val networkMonitor: NetworkMonitor,
    private val settingsRepository: SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val state: StateFlow<EffectiveNetworkState> = combine(
        networkMonitor.isOnline,
        networkMonitor.isMetered,
        settingsRepository.settings,
    ) { isOnline, isMetered, settings ->
        computeEffectiveNetworkState(
            isOnline = isOnline,
            isMetered = isMetered,
            mode = settings.connectivityMode,
            legacyOfflineMode = settings.offlineMode,
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = currentState(),
    )

    val isEffectiveOffline: StateFlow<Boolean> = state
        .map { it == EffectiveNetworkState.OFFLINE_FORCED || it == EffectiveNetworkState.OFFLINE_AUTO }
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = isOfflineNow(),
        )

    val allowBackgroundDownload: StateFlow<Boolean> = combine(
        networkMonitor.isOnline,
        networkMonitor.isMetered,
        settingsRepository.settings,
    ) { isOnline, isMetered, settings ->
        computeAllowBackgroundDownload(
            isOnline = isOnline,
            isMetered = isMetered,
            mode = settings.connectivityMode,
            legacyOfflineMode = settings.offlineMode,
            wifiOnlyDownloads = settings.wifiOnlyDownloads,
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = allowBackgroundDownloadNow(),
    )

    fun currentState(): EffectiveNetworkState {
        val settings = settingsRepository.settings.value
        return computeEffectiveNetworkState(
            isOnline = networkMonitor.isOnline.value,
            isMetered = networkMonitor.isMetered.value,
            mode = settings.connectivityMode,
            legacyOfflineMode = settings.offlineMode,
        )
    }

    fun isOfflineNow(): Boolean {
        val s = currentState()
        return s == EffectiveNetworkState.OFFLINE_FORCED || s == EffectiveNetworkState.OFFLINE_AUTO
    }

    fun allowBackgroundDownloadNow(): Boolean {
        val settings = settingsRepository.settings.value
        return computeAllowBackgroundDownload(
            isOnline = networkMonitor.isOnline.value,
            isMetered = networkMonitor.isMetered.value,
            mode = settings.connectivityMode,
            legacyOfflineMode = settings.offlineMode,
            wifiOnlyDownloads = settings.wifiOnlyDownloads,
        )
    }
}

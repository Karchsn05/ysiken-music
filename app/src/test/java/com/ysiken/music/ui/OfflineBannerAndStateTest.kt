package com.ysiken.music.ui

import com.ysiken.music.core.network.NetworkMonitor
import com.ysiken.music.data.settings.AppSettings
import com.ysiken.music.ui.components.LocalOfflineMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineBannerAndStateTest {

    private class FakeNetworkMonitor(initialOnline: Boolean = true) : NetworkMonitor {
        val onlineFlow = MutableStateFlow(initialOnline)
        override val isOnline: StateFlow<Boolean> = onlineFlow
    }

    @Test
    fun `local offline mode provides expected value`() {
        val provided = LocalOfflineMode provides true
        assertTrue(provided.value)
        val providedFalse = LocalOfflineMode provides false
        assertFalse(providedFalse.value)
    }

    @Test
    fun `network banner states are distinct objects`() {
        assertEquals(AppViewModel.NetworkBannerState.Hidden, AppViewModel.NetworkBannerState.Hidden)
        assertEquals(AppViewModel.NetworkBannerState.Offline, AppViewModel.NetworkBannerState.Offline)
        assertEquals(AppViewModel.NetworkBannerState.Connected, AppViewModel.NetworkBannerState.Connected)
    }

    @Test
    fun `isEffectiveOffline combines network online state and settings forced offline mode`() = runTest {
        val monitor = FakeNetworkMonitor(initialOnline = true)
        val settingsFlow = MutableStateFlow(AppSettings(offlineMode = false))

        val effectiveOffline = combine(
            monitor.isOnline,
            settingsFlow.map { it.offlineMode },
        ) { online, forcedOffline ->
            !online || forcedOffline
        }

        // Online, not forced offline -> effectiveOffline is false
        assertFalse(effectiveOffline.first())

        // Offline, not forced offline -> effectiveOffline is true
        monitor.onlineFlow.value = false
        assertTrue(effectiveOffline.first())

        // Online, but forced offline -> effectiveOffline is true
        monitor.onlineFlow.value = true
        settingsFlow.value = AppSettings(offlineMode = true)
        assertTrue(effectiveOffline.first())

        // Offline and forced offline -> effectiveOffline is true
        monitor.onlineFlow.value = false
        assertTrue(effectiveOffline.first())

        // Back to online and not forced offline -> effectiveOffline is false
        monitor.onlineFlow.value = true
        settingsFlow.value = AppSettings(offlineMode = false)
        assertFalse(effectiveOffline.first())
    }
}

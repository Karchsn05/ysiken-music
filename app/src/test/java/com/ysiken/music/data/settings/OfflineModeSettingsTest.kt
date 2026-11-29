package com.ysiken.music.data.settings

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineModeSettingsTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearPreferences() {
        context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun `offline toggle updates the shared setting immediately and restores connectivity mode`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val repository = SettingsRepository(context, scope)
            repository.setConnectivityMode(ConnectivityMode.DATA_SAVER)

            repository.setOfflineMode(true)
            assertTrue(repository.settings.value.offlineMode)
            assertEquals(ConnectivityMode.ALWAYS_OFFLINE, repository.settings.value.connectivityMode)

            repository.setOfflineMode(false)
            assertFalse(repository.settings.value.offlineMode)
            assertEquals(ConnectivityMode.DATA_SAVER, repository.settings.value.connectivityMode)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `selecting always offline keeps legacy setting used by the quick settings tile in sync`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val repository = SettingsRepository(context, scope)
            repository.setConnectivityMode(ConnectivityMode.ALWAYS_OFFLINE)

            assertTrue(repository.settings.value.offlineMode)
            repository.setOfflineMode(false)
            assertFalse(repository.settings.value.offlineMode)
            assertEquals(ConnectivityMode.AUTO, repository.settings.value.connectivityMode)
        } finally {
            scope.cancel()
        }
    }
}

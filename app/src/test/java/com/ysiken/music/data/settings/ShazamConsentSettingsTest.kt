package com.ysiken.music.data.settings

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Shazam ağ rızası (`shazam_consent`) sözleşmesi:
 * - Varsayılan KAPALI (taze kurulumda rıza yok).
 * - [SettingsRepository.setShazamConsent] state'i günceller ve prefs'e yazar;
 *   yeni repository örneği aynı değeri okur.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShazamConsentSettingsTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearPreferences() {
        context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private fun repository(): SettingsRepository = SettingsRepository(
        context = context,
        appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    )

    @Test
    fun `shazam consent defaults to off on a fresh install`() {
        assertFalse(repository().settings.value.shazamConsent)
        assertFalse(AppSettings().shazamConsent)
    }

    @Test
    fun `shazam consent grant persists under shazam_consent key`() {
        val repository = repository()
        repository.setShazamConsent(true)

        assertTrue(repository.settings.value.shazamConsent)
        assertTrue(repository().settings.value.shazamConsent)
        assertEquals(
            true,
            context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
                .getBoolean("shazam_consent", false),
        )
    }

    @Test
    fun `shazam consent can be revoked and stays off`() {
        val repository = repository()
        repository.setShazamConsent(true)
        repository.setShazamConsent(false)

        assertFalse(repository.settings.value.shazamConsent)
        assertFalse(repository().settings.value.shazamConsent)
    }
}

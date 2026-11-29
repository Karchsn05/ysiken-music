package com.ysiken.music.data.settings

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * perf-audit P1-5 — VK cold-start yükünün IO'ya ertelenmesi.
 *
 * `SettingsRepository` Hilt tarafından ana thread'de kurulur. Keystore
 * AES-GCM çözme/migrasyonu ve WebView `CookieManager.getInstance()` artık
 * constructor'da DEĞİL, verilen ApplicationScope üzerinde koşar. Bu testler:
 *  - constructor'ın hazırlığı beklemediğini (StandardTestDispatcher),
 *  - `awaitVkToken()` ile beklenebildiğini,
 *  - fail-closed plaintext silme sözleşmesinin korunduğunu,
 *  - kullanıcı oturum işleminin (login/logout) geç gelen hazırlık tarafından
 *    EZİLMEDİĞİNİ doğrular.
 *
 * Robolectric'te AndroidKeyStore yok → güvenli yazma belirleyici biçimde
 * başarısız olur; bu, fail-closed doktrinini test etmek için kullanılır.
 */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VkAsyncInitializationTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    private fun settingsPrefs() =
        context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)

    private fun securePrefs() =
        context.getSharedPreferences("ysiken_vk_secure", Context.MODE_PRIVATE)

    @Before
    fun clearPreferences() {
        settingsPrefs().edit().clear().commit()
        securePrefs().edit().clear().commit()
    }

    @Test
    fun `constructor defers secure migration until the application scope runs`() = runTest {
        val legacy = "remixsid=deferred_cookie"
        settingsPrefs().edit()
            .putBoolean("vk_connected", true)
            .putString("vk_token", legacy)
            .commit()

        val repository = SettingsRepository(
            context,
            CoroutineScope(StandardTestDispatcher(testScheduler)),
        )

        // Constructor ana thread'de Keystore'e GİRMEDİ: hazırlık henüz koşmadı.
        assertFalse(repository.vkReady.value)
        assertNull(repository.settings.value.vkToken)

        testScheduler.advanceUntilIdle()

        assertTrue(repository.vkReady.value)
        // Fail-closed: güvenli yazma başarısız olsa da token oturum-içi korunur,
        // plaintext diskte kalmaz.
        assertEquals(legacy, repository.settings.value.vkToken)
        assertNull(settingsPrefs().getString("vk_token", null))
    }

    @Test
    fun `awaitVkToken suspends until the deferred migration completes`() = runTest {
        val legacy = "remixsid=awaited_cookie"
        settingsPrefs().edit()
            .putBoolean("vk_connected", true)
            .putString("vk_token", legacy)
            .commit()

        val repository = SettingsRepository(
            context,
            CoroutineScope(StandardTestDispatcher(testScheduler)),
        )

        val token = repository.awaitVkToken()

        assertEquals(legacy, token)
        assertTrue(repository.vkReady.value)
        assertNull(settingsPrefs().getString("vk_token", null))
    }

    @Test
    fun `logout before deferred init completes is not undone by the stale token load`() = runTest {
        settingsPrefs().edit()
            .putBoolean("vk_connected", true)
            .putString("vk_token", "remixsid=stale_cookie")
            .commit()

        val repository = SettingsRepository(
            context,
            CoroutineScope(StandardTestDispatcher(testScheduler)),
        )
        repository.logoutVk()

        testScheduler.advanceUntilIdle()

        assertTrue(repository.vkReady.value)
        assertFalse(repository.settings.value.vkConnected)
        assertNull(repository.settings.value.vkToken)
        assertNull(settingsPrefs().getString("vk_token", null))
        assertNull(securePrefs().getString("vk_token_v1", null))
    }

    @Test
    fun `saveVkSession before deferred init completes wins over the stale token load`() = runTest {
        settingsPrefs().edit()
            .putBoolean("vk_connected", true)
            .putString("vk_token", "remixsid=stale_cookie")
            .commit()

        val repository = SettingsRepository(
            context,
            CoroutineScope(StandardTestDispatcher(testScheduler)),
        )
        val fresh = "remixsid=fresh_cookie"
        repository.saveVkSession("user", fresh)

        testScheduler.advanceUntilIdle()

        assertTrue(repository.vkReady.value)
        assertTrue(repository.settings.value.vkConnected)
        assertEquals(fresh, repository.settings.value.vkToken)
        assertNull(settingsPrefs().getString("vk_token", null))
    }

    @Test
    fun `fresh install becomes ready with no token`() = runTest {
        val repository = SettingsRepository(
            context,
            CoroutineScope(StandardTestDispatcher(testScheduler)),
        )

        testScheduler.advanceUntilIdle()

        assertTrue(repository.vkReady.value)
        assertNull(repository.settings.value.vkToken)
        assertNull(repository.awaitVkToken())
    }
}

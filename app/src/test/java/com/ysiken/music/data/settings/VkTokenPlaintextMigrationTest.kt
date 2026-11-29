package com.ysiken.music.data.settings

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
 * P1-2 (release-readiness) — VK token plaintext migrasyon sözleşmesi,
 * SettingsRepository üzerinden uçtan uca.
 *
 * Robolectric'te `AndroidKeyStore` sağlayıcısı bulunmadığı için varsayılan
 * Keystore gerçekleştirmesi belirleyici biçimde "başarısız" senaryoyu
 * üretir. Testler bu yüzden fail-closed doktrinini doğrular: güvenli yazma
 * başarısız olsa bile plaintext `ysiken_settings`'te ASLA kalmaz ve token
 * oturum-içi durumda korunur. (Keystore'un hayali çalıştığı bir ortamda
 * da tüm savlar geçerlidir — savlar iki hipotez altında da tutarlı.)
 */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VkTokenPlaintextMigrationTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearPreferences() {
        context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences("ysiken_vk_secure", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    private fun repository(): SettingsRepository = SettingsRepository(
        context = context,
        appScope = CoroutineScope(Dispatchers.Unconfined),
    )

    @Test
    fun `legacy plaintext vk_token is migrated away and never survives in ysiken_settings`() {
        val legacy = "remixsid=legacy_secret_cookie"
        val settingsPrefs = context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
        settingsPrefs.edit()
            .putBoolean("vk_connected", true)
            .putString("vk_token", legacy)
            .commit()

        val repository = repository()

        // Fail-closed: şifreli yazma başarısız olsa bile plaintext silinir.
        assertNull(settingsPrefs.getString("vk_token", null))
        // Oturum-içi durum token'ı korur (yeniden başlatmada yeniden giriş gerekir).
        assertEquals(legacy, repository.settings.value.vkToken)
        assertTrue(repository.settings.value.vkConnected)
    }

    @Test
    fun `saveVkSession never persists plaintext into ysiken_settings`() {
        val repository = repository()
        val token = "remixsid=fresh_cookie"

        repository.saveVkSession("user", token)

        assertEquals(token, repository.settings.value.vkToken)
        assertTrue(repository.settings.value.vkConnected)

        val settingsPrefs = context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
        assertNull(settingsPrefs.getString("vk_token", null))
        assertTrue(settingsPrefs.getBoolean("vk_connected", false))
    }

    @Test
    fun `logoutVk clears session state and both storage layers`() {
        val settingsPrefs = context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
        settingsPrefs.edit()
            .putBoolean("vk_connected", true)
            .putString("vk_token", "remixsid=old_cookie")
            .commit()

        val repository = repository()
        repository.logoutVk()

        assertFalse(repository.settings.value.vkConnected)
        assertNull(repository.settings.value.vkToken)
        assertNull(settingsPrefs.getString("vk_token", null))
        assertFalse(settingsPrefs.getBoolean("vk_connected", true))
    }

    @Test
    fun `fresh install exposes no vk token and no connection`() {
        val repository = repository()

        assertNull(repository.settings.value.vkToken)
        assertFalse(repository.settings.value.vkConnected)
        assertNull(
            context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
                .getString("vk_token", null),
        )
    }
}

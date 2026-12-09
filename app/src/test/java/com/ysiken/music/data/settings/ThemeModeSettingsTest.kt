package com.ysiken.music.data.settings

import android.content.Context
import com.ysiken.music.domain.model.ThemeModeId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Tema modu kalıcı kimliği (`theme_mode`) kanonikleşme sözleşmesi:
 * - Taze kurulumda varsayılan `RED`.
 * - Eski/alias kimlikler ([ThemeModeId] eşlemesi) kanonik kimliğe çözülür
 *   (ör. `RETRO_SYNTHWAVE` → `FUCHSIA`).
 * - Bilinmeyen kimlikler `RED`'e düşer.
 *
 * Veri katmanı UI enum'una (`AppThemeMode`) bağımlı değildir; kanonikleşme
 * domain tipinden ([ThemeModeId.canonicalId]) yapılır.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThemeModeSettingsTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearPreferences() {
        context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private fun seedThemeMode(value: String) {
        context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
            .edit()
            .putString("theme_mode", value)
            .commit()
    }

    private fun repository(): SettingsRepository = SettingsRepository(
        context = context,
        appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    )

    @Test
    fun `theme mode defaults to RED on a fresh install`() {
        assertEquals(ThemeModeId.DEFAULT.id, repository().settings.value.themeMode)
        assertEquals("RED", repository().settings.value.themeMode)
    }

    @Test
    fun `alias theme mode is canonicalized on read`() {
        seedThemeMode("RETRO_SYNTHWAVE")

        assertEquals("FUCHSIA", repository().settings.value.themeMode)
    }

    @Test
    fun `canonical theme mode is preserved on read`() {
        seedThemeMode("FUCHSIA")

        assertEquals("FUCHSIA", repository().settings.value.themeMode)
    }

    @Test
    fun `unknown theme mode falls back to RED on read`() {
        seedThemeMode("UNKNOWN_THEME")

        assertEquals("RED", repository().settings.value.themeMode)
    }
}

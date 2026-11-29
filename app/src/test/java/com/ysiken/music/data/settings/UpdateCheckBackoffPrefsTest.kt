package com.ysiken.music.data.settings

import android.content.Context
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
 * Güncelleme denetimi failure-backoff çapası:
 * - `lastUpdateCheckTime` yalnız BAŞARILI denetimi temsil eder.
 * - `lastUpdateAttemptTime` her denemeyi temsil eder ve prefs'te kalıcıdır.
 * Yeni anahtar eski kurulumlarda yoksa varsayılan 0 okunur (migration gerekmez).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateCheckBackoffPrefsTest {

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
    fun `attempt timestamp defaults to zero on a fresh install`() {
        val settings = repository().settings.value

        assertEquals(0L, settings.lastUpdateAttemptTime)
        assertEquals(0L, settings.lastUpdateCheckTime)
    }

    @Test
    fun `attempt timestamp is persisted for the next repository instance`() {
        val at = 1_790_000_000_000L
        repository().setLastUpdateAttemptTime(at)

        val reloaded = repository().settings.value

        assertEquals(at, reloaded.lastUpdateAttemptTime)
        assertEquals(
            at,
            context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
                .getLong("last_update_attempt_time", -1L),
        )
    }

    @Test
    fun `attempt and successful check timestamps are independent`() {
        val repository = repository()
        repository.setLastUpdateAttemptTime(100L)
        repository.setLastUpdateCheckTime(200L)

        val reloaded = repository().settings.value

        assertEquals(100L, reloaded.lastUpdateAttemptTime)
        assertEquals(200L, reloaded.lastUpdateCheckTime)
    }

    @Test
    fun `updating the success timestamp does not move the attempt timestamp`() {
        val repository = repository()
        repository.setLastUpdateAttemptTime(100L)

        repository.setLastUpdateCheckTime(200L)

        assertEquals(100L, repository.settings.value.lastUpdateAttemptTime)
    }
}

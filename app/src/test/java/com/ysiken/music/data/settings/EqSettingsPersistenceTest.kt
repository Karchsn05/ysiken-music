package com.ysiken.music.data.settings

import android.content.Context
import com.ysiken.music.core.player.audio.EqSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EqSettingsPersistenceTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearPreferences() {
        context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun `debounced EQ writes persist the newest value`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repository = SettingsRepository(context, scope)
            repository.updateEq(transform = {
                it.copy(bandGainsDb = it.bandGainsDb.toMutableList().also { it[0] = 2f })
            })
            repository.updateEq(transform = {
                it.copy(bandGainsDb = it.bandGainsDb.toMutableList().also { it[0] = 5f })
            })

            delay(400)

            assertEquals(5f, SettingsRepository(context, scope).settings.value.eq.bandGainsDb[0])
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `flush persists a pending EQ edit immediately`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val repository = SettingsRepository(context, scope)
            repository.updateEq(transform = { it.copy(preampDb = -4f) })
            repository.flushEq()

            assertEquals(
                EqSettings().copy(preampDb = -4f),
                SettingsRepository(context, scope).settings.value.eq,
            )
        } finally {
            scope.cancel()
        }
    }
}

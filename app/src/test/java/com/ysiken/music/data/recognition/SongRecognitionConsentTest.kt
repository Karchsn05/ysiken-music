package com.ysiken.music.data.recognition

import android.content.Context
import com.ysiken.music.core.network.InnertubeClient
import com.ysiken.music.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Shazam rıza kapısı sözleşmesi:
 * - Rıza yokken `recognize(...)` ağ istemcisine HİÇ gitmeden rıza hatasıyla
 *   döner; gönderim noktası (`tryRecognizeBytes`) da aynı kapıyı uygular.
 * - Rıza varken kapı açılır ve gönderim yolu istemciyi çağırır.
 *
 * Gerçek `ShazamRecognitionClient` final olduğu için test, manager'ın
 * `shazamRecognizerOverride` dikişiyle sayan sahte bir gönderim kullanır.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SongRecognitionConsentTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    private lateinit var settings: SettingsRepository
    private lateinit var manager: SongRecognitionManager
    private var shazamCalls = 0

    @Before
    fun setUp() {
        context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
        settings = SettingsRepository(
            context,
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )
        val innertubeClient = InnertubeClient()
        manager = SongRecognitionManager(
            context,
            innertubeClient,
            ShazamRecognitionClient(innertubeClient),
            settings,
        )
        shazamCalls = 0
        manager.shazamRecognizerOverride = { _, _ ->
            shazamCalls += 1
            Result.success(RecognizedTrack(title = "Song", artist = "Artist"))
        }
    }

    @Test
    fun `recognize without consent never reaches the shazam client`() = runBlocking {
        assertConsentIsOff()

        val result = manager.recognize()

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull()
        assertTrue(error is SongRecognitionException)
        assertEquals(Errors.CONSENT_REQUIRED, (error as SongRecognitionException).userMessage)
        assertEquals(0, shazamCalls)
    }

    @Test
    fun `send point without consent refuses before any network call`() = runBlocking {
        try {
            manager.tryRecognizeBytes(pcmBytes())
            fail("Rıza yokken gönderim noktası SongRecognitionException fırlatmalı")
        } catch (e: SongRecognitionException) {
            assertEquals(Errors.CONSENT_REQUIRED, e.userMessage)
        }
        assertEquals(0, shazamCalls)
    }

    @Test
    fun `consent grant opens the send path to the shazam client`() = runBlocking {
        settings.setShazamConsent(true)
        assertNull(manager.shazamConsentGateError())

        val track = manager.tryRecognizeBytes(pcmBytes())

        assertNotNull(track)
        assertEquals("Song", track!!.title)
        assertEquals("Artist", track.artist)
        assertEquals(1, shazamCalls)
    }

    private fun assertConsentIsOff() {
        assertFalse(settings.settings.value.shazamConsent)
        assertNotNull(manager.shazamConsentGateError())
    }

    /** 16 kHz mono 16-bit PCM zarfı: gönderim yolunun parmak izi üretimine yetecek dolu örnek. */
    private fun pcmBytes(): ByteArray {
        val samples = ShortArray(16_000) { index ->
            ((index * 37) % 20_000 - 10_000).toShort()
        }
        val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        buffer.asShortBuffer().put(samples)
        return buffer.array()
    }
}

package com.ysiken.music.data.recognition

import com.ysiken.music.core.database.RecognitionHistoryDao
import com.ysiken.music.core.database.RecognitionHistoryEntity
import com.ysiken.music.domain.repository.MusicRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import okio.Timeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.lang.reflect.Proxy
import kotlin.math.PI
import kotlin.math.sin

class RecognitionPipelineTest {

    @Test
    fun `resampler output is independent of audio read chunk boundaries`() {
        val input = ShortArray(44_100) { index ->
            (sin(2.0 * PI * 440.0 * index / 44_100.0) * 12_000).toInt().toShort()
        }

        fun convert(chunkSize: Int): ByteArray {
            val resampler = StatefulMono16kResampler(44_100, 1)
            val output = ByteArrayOutputStream()
            var offset = 0
            while (offset < input.size) {
                val count = minOf(chunkSize, input.size - offset)
                resampler.process(input.copyOfRange(offset, offset + count), count, output, Int.MAX_VALUE)
                offset += count
            }
            return output.toByteArray()
        }

        assertTrue(convert(4_410).isNotEmpty())
        assertTrue(convert(1_337).contentEquals(convert(4_410)))
    }

    @Test
    fun `playback capture timeout retries microphone unless cancelled`() {
        assertTrue(shouldRetryWithMicrophone(playbackCaptureUsed = true, cancelled = false))
        assertFalse(shouldRetryWithMicrophone(playbackCaptureUsed = false, cancelled = false))
        assertFalse(shouldRetryWithMicrophone(playbackCaptureUsed = true, cancelled = true))
    }

    @Test
    fun `cancel releases active recorder exactly once and rejects late installation`() {
        val released = mutableListOf<String>()
        val resource = ActiveCaptureResource<String> { released.add(it) }
        assertTrue(resource.install("recorder"))

        resource.cancel()
        resource.release("recorder")

        assertFalse(resource.install("late recorder"))
        assertEquals(listOf("recorder", "late recorder"), released)
    }

    @Test
    fun `cancelling recognition cancels its OkHttp request`() = runBlocking {
        val call = PendingCall()
        val request = launch { call.awaitResponse() }
        delay(10L)
        request.cancel()
        request.join()

        assertTrue(call.cancelled)
    }

    @Test
    fun `result position adds response latency to Shazam match offset`() {
        assertEquals(12_345L, matchOffsetMillis(12.345))
        assertEquals(0L, matchOffsetMillis(-1.0))
        assertEquals(8_250L, matchPositionAtResult(matchOffsetMs = 7_000L, elapsedSinceCaptureMs = 1_250L))
        assertEquals(7_000L, matchPositionAtResult(matchOffsetMs = 7_000L, elapsedSinceCaptureMs = -20L))
    }

    @Test
    fun `history keeps fallback key available before YTM resolution`() {
        val track = RecognizedTrack("  Song  ", " Artist ")
        assertNotNull(RecognitionHistoryRepository.fallbackKey(track))
        assertEquals("shazam:song|artist", RecognitionHistoryRepository.fallbackKey(track))
        assertEquals(
            "shazam:song|artist",
            recognizedTargetId(null, track),
        )
        assertEquals("resolved-id", recognizedTargetId("resolved-id", track))
    }

    @Test
    fun `history resolution merges fallback and existing playable rows`() = runBlocking {
        val dao = InMemoryRecognitionHistoryDao()
        val repository = RecognitionHistoryRepository(dao, unusedMusicRepository())
        val track = RecognizedTrack("Song", "Artist")
        repository.record(track, null)
        repository.record(RecognizedTrack("Other", "Artist"), "playable-id")

        repository.resolveHistoryEntry(track, "playable-id")

        assertEquals(1, dao.rows.size)
        assertEquals("Song", dao.rows.single().title)
        assertEquals("playable-id", dao.rows.single().videoId)
    }

    @Test
    fun `history write completes when caller is cancelled mid insert`() = runBlocking {
        val dao = InMemoryRecognitionHistoryDao(insertDelayMs = 40L)
        val repository = RecognitionHistoryRepository(dao, unusedMusicRepository())
        val write = launch { repository.record(RecognizedTrack("Song", "Artist"), null) }
        delay(10L)
        write.cancel()
        write.join()

        assertEquals(1, dao.rows.size)
    }

    private fun unusedMusicRepository(): MusicRepository =
        Proxy.newProxyInstance(
            MusicRepository::class.java.classLoader,
            arrayOf(MusicRepository::class.java),
        ) { _, _, _ -> error("MusicRepository should not be used in this test") } as MusicRepository

    private class PendingCall : Call {
        private var callback: Callback? = null
        var cancelled = false
            private set

        override fun request(): Request = Request.Builder().url("https://localhost/").build()

        override fun execute(): Response = error("Synchronous execution is not expected")

        override fun enqueue(responseCallback: Callback) {
            callback = responseCallback
        }

        override fun cancel() {
            cancelled = true
            callback?.onFailure(this, IOException("cancelled"))
        }

        override fun isExecuted(): Boolean = false

        override fun isCanceled(): Boolean = cancelled

        override fun timeout(): Timeout = Timeout.NONE

        override fun clone(): Call = PendingCall()
    }

    private class InMemoryRecognitionHistoryDao(
        private val insertDelayMs: Long = 0L,
    ) : RecognitionHistoryDao {
        val rows = mutableListOf<RecognitionHistoryEntity>()
        private var nextId = 1L

        override suspend fun insert(entry: RecognitionHistoryEntity): Long {
            if (insertDelayMs > 0) delay(insertDelayMs)
            val saved = entry.copy(autoId = nextId++)
            rows += saved
            return saved.autoId
        }

        override suspend fun byVideoId(videoId: String): RecognitionHistoryEntity? =
            rows.firstOrNull { it.videoId == videoId }

        override suspend fun touch(
            autoId: Long,
            title: String,
            artist: String,
            thumbnail: String?,
            recognizedAt: Long,
        ) {
            update(autoId) { it.copy(title = title, artist = artist, thumbnail = thumbnail, recognizedAt = recognizedAt) }
        }

        override suspend fun rekeyAndTouch(
            autoId: Long,
            videoId: String,
            title: String,
            artist: String,
            thumbnail: String?,
            recognizedAt: Long,
        ) {
            update(autoId) {
                it.copy(
                    videoId = videoId,
                    title = title,
                    artist = artist,
                    thumbnail = thumbnail,
                    recognizedAt = recognizedAt,
                )
            }
        }

        override fun all(): Flow<List<RecognitionHistoryEntity>> = flowOf(rows.toList())

        override fun count(): Flow<Int> = flowOf(rows.size)

        override suspend fun removeById(autoId: Long) {
            rows.removeAll { it.autoId == autoId }
        }

        override suspend fun clearAll() {
            rows.clear()
        }

        private fun update(autoId: Long, change: (RecognitionHistoryEntity) -> RecognitionHistoryEntity) {
            val index = rows.indexOfFirst { it.autoId == autoId }
            if (index >= 0) rows[index] = change(rows[index])
        }
    }
}

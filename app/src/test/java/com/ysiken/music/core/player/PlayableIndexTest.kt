package com.ysiken.music.core.player

import android.content.ContextWrapper
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadataMutations
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.domain.repository.LibraryRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.nio.file.Files
import kotlin.concurrent.thread

/**
 * D2 — [PlayableIndex] tek-yazıcı kontratı:
 * `_playableIds` yalnız combine korutini tarafından `_downloadedIds + _cachedIds`
 * birleşimi olarak yazılır; ilk snapshot kapıları (`downloadsReady`/`cacheReady`)
 * açılmadan erken `emptySet()` ile tamamlanmaz.
 *
 * Cache tarafı, gerçek [CacheManager]/SimpleCache'e tam-önbellek span'leri yazılarak
 * deterministik biçimde sürülür (final sınıf mock'lanmaz); indirme tarafı sahte
 * [LibraryRepository] akışıyla sürülür.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayableIndexTest {

    private class Fixture(
        val root: File,
        val filesDir: File,
        val cacheManager: CacheManager,
        val job: Job,
        val scope: CoroutineScope,
    ) {
        fun close() {
            job.cancel()
            runCatching { cacheManager.cache.release() }
            root.deleteRecursively()
        }
    }

    private fun newFixture(prefix: String): Fixture {
        val root = Files.createTempDirectory(prefix).toFile()
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val filesDir = File(root, "files").apply { mkdirs() }
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getCacheDir(): File = cacheDir
            override fun getFilesDir(): File = cacheDir
        }
        val job = SupervisorJob()
        return Fixture(
            root = root,
            filesDir = filesDir,
            cacheManager = CacheManager(context),
            job = job,
            scope = CoroutineScope(job + Dispatchers.IO),
        )
    }

    private fun libraryRepository(downloads: Flow<List<SongEntity>>): LibraryRepository =
        Proxy.newProxyInstance(
            LibraryRepository::class.java.classLoader,
            arrayOf(LibraryRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "downloadedFilesIncludingHidden" -> downloads
                else -> null
            }
        } as LibraryRepository

    private fun songEntity(
        videoId: String,
        file: File?,
        downloaded: Boolean = true,
        hidden: Boolean = false,
    ): SongEntity = SongEntity(
        videoId = videoId,
        title = "title-$videoId",
        artist = "artist",
        durationSec = 180L,
        thumbnail = "",
        downloaded = downloaded,
        filePath = file?.absolutePath,
        hidden = hidden,
    )

    private fun writtenFile(dir: File, name: String, bytes: Int = 16): File =
        File(dir, name).apply { writeBytes(ByteArray(bytes) { 1 }) }

    /** Wave3AudioContractsTest'teki kanıtlı SimpleCache yazma deseninin aynısı. */
    private fun writeSpan(cache: Cache, key: String, position: Long, bytes: ByteArray) {
        val length = bytes.size.toLong()
        val holeSpan = cache.startReadWrite(key, position, length)
        try {
            val part = cache.startFile(key, position, length)
            part.writeBytes(bytes)
            cache.commitFile(part, length)
        } finally {
            cache.releaseHoleSpan(holeSpan)
        }
    }

    private fun writeFullyCached(cacheManager: CacheManager, videoId: String) {
        val cache = cacheManager.cache
        val key = PlaybackCacheKeys.audio(videoId, "high")
        val totalLength = 2048L
        writeSpan(cache, key, 0L, ByteArray(1024) { 1 })
        cache.applyContentMetadataMutations(
            key,
            ContentMetadataMutations.setContentLength(ContentMetadataMutations(), totalLength),
        )
        writeSpan(cache, key, 1024L, ByteArray(1024) { 2 })
        assertTrue(
            "Precondition: $videoId SimpleCache'te tam önbellekli olmalı",
            videoId in cacheManager.fullyCachedVideoIds(),
        )
    }

    /**
     * Uyku+poll döngüsü yerine akışa abonelikle bekler: combine korutini
     * son downloaded+cached birleşimini _playableIds'e yazdığında döner.
     * Beklenen küme her emisyonda taze okunur (revision debounce'u _cachedIds'i
     * yeniden yazarsa yeni birleşime uyum sağlar). Timeout'ta false döner.
     */
    private fun awaitPlayableConverges(
        index: PlayableIndex,
        downloaded: MutableStateFlow<Set<String>>,
        cached: MutableStateFlow<Set<String>>,
    ): Boolean = runBlocking {
        withTimeoutOrNull(5_000L) {
            index.playableIds.first { it == downloaded.value + cached.value }
        }
    } != null

    @Suppress("UNCHECKED_CAST")
    private fun idsFlow(index: PlayableIndex, fieldName: String): MutableStateFlow<Set<String>> {
        val field = PlayableIndex::class.java.getDeclaredField(fieldName).apply { isAccessible = true }
        return field.get(index) as MutableStateFlow<Set<String>>
    }

    @Test
    fun `initial snapshot is union of downloaded and cached and is repeatable`() {
        val fx = newFixture("ysiken_playable_union_")
        try {
            writeFullyCached(fx.cacheManager, "c1")
            val d1File = writtenFile(fx.filesDir, "d1.m4a")
            val downloads = MutableStateFlow(listOf(songEntity("d1", d1File)))
            val index = PlayableIndex(libraryRepository(downloads), fx.cacheManager, fx.scope)

            // Deterministik senkron: combine'ın birleşimi _playableIds'e yazmasını beklemeden
            // awaitInitialSnapshot / .value assert'lerine girme (flaky erken snapshot).
            runBlocking {
                withTimeout(5_000L) { index.downloadedIds.first { "d1" in it } }
                withTimeout(5_000L) { index.cachedIds.first { it == setOf("c1") } }
                withTimeout(5_000L) { index.playableIds.first { it == setOf("d1", "c1") } }
            }
            val first = runBlocking { withTimeout(5_000L) { index.awaitInitialSnapshot() } }
            assertEquals(setOf("d1", "c1"), first)
            // Erken-snapshot koruması: _playableIds.value, complete'ten ÖNCE yazıldığı için
            // await döndüğünde playableIds de aynı birleşimi göstermeli.
            assertEquals(first, index.playableIds.value)
            assertEquals(setOf("d1"), index.downloadedIds.value)
            assertEquals(setOf("c1"), index.cachedIds.value)

            val second = runBlocking { withTimeout(5_000L) { index.awaitInitialSnapshot() } }
            assertEquals(first, second)
        } finally {
            fx.close()
        }
    }

    @Test
    fun `initial snapshot does not complete before downloads are ready`() {
        val fx = newFixture("ysiken_playable_gate_")
        try {
            val gate = CompletableDeferred<Unit>()
            val d1File = writtenFile(fx.filesDir, "d1.m4a")
            val downloads: Flow<List<SongEntity>> = flow {
                gate.await()
                emit(listOf(songEntity("d1", d1File)))
            }
            val index = PlayableIndex(libraryRepository(downloads), fx.cacheManager, fx.scope)

            val snapshot = runBlocking {
                val deferred = async { index.awaitInitialSnapshot() }
                // Cache hazır olsa bile indirme kapısı kapalıyken boş küme tamamlanmamalı.
                delay(200L)
                assertFalse(
                    "awaitInitialSnapshot downloadsReady olmadan tamamlanmamalı",
                    deferred.isCompleted,
                )
                gate.complete(Unit)
                withTimeout(5_000L) { deferred.await() }
            }
            assertEquals(setOf("d1"), snapshot)
        } finally {
            fx.close()
        }
    }

    @Test
    fun `library flow failure returns empty snapshot within five seconds`() {
        val fx = newFixture("ysiken_playable_error_")
        try {
            val downloads: Flow<List<SongEntity>> = flow {
                throw IOException("simulated database failure")
            }
            val index = PlayableIndex(libraryRepository(downloads), fx.cacheManager, fx.scope)

            val snapshot = runBlocking { withTimeout(5_000L) { index.awaitInitialSnapshot() } }
            assertEquals(emptySet<String>(), snapshot)
            assertEquals(emptySet<String>(), index.downloadedIds.value)
            assertEquals(emptySet<String>(), index.playableIds.value)
        } finally {
            fx.close()
        }
    }

    @Test
    fun `concurrent downloaded and cached writes converge playableIds to their union`() {
        val fx = newFixture("ysiken_playable_concurrent_")
        try {
            writeFullyCached(fx.cacheManager, "c0")
            val d0File = writtenFile(fx.filesDir, "d0.m4a")
            val downloads = MutableStateFlow(listOf(songEntity("d0", d0File)))
            val index = PlayableIndex(libraryRepository(downloads), fx.cacheManager, fx.scope)
            runBlocking { withTimeout(5_000L) { index.awaitInitialSnapshot() } }

            // CacheManager final olduğu için arka plandaki StateFlow'lar yansıtmayla
            // doğrudan sürülür; kontrat tam olarak bu iki akışın eşzamanlı yazımıdır.
            val downloadedFlow = idsFlow(index, "_downloadedIds")
            val cachedFlow = idsFlow(index, "_cachedIds")
            val writers = mutableListOf<Thread>()
            repeat(4) { t ->
                writers += thread(name = "downloaded-writer-$t") {
                    repeat(200) { i -> downloadedFlow.value = setOf("d$t-$i") }
                }
                writers += thread(name = "cached-writer-$t") {
                    repeat(200) { i -> cachedFlow.value = setOf("c$t-$i") }
                }
            }
            writers.forEach { it.join() }

            assertTrue(
                "playableIds eşzamanlı yazımlar sonrasında downloaded+cached'e yakınsamalı",
                awaitPlayableConverges(index, downloadedFlow, cachedFlow),
            )
            // Revision debounce'u _cachedIds'i aynı gerçek küme ile yeniden yazarsa bile
            // combine son değeri yakalamalı; taze okumalarla ikinci kez doğrula.
            assertTrue(awaitPlayableConverges(index, downloadedFlow, cachedFlow))
        } finally {
            fx.close()
        }
    }

    @Test
    fun `cache update does not overwrite downloaded ids`() {
        val fx = newFixture("ysiken_playable_cache_update_")
        try {
            writeFullyCached(fx.cacheManager, "c1")
            val d1File = writtenFile(fx.filesDir, "d1.m4a")
            val downloads = MutableStateFlow(listOf(songEntity("d1", d1File)))
            val index = PlayableIndex(libraryRepository(downloads), fx.cacheManager, fx.scope)
            // Deterministik senkron (flaky düzeltmesi): indirme akışı _downloadedIds'e
            // "d1"i yaymadan ve combine birleşimi _playableIds'e yazmadan assert etme.
            // Aksi halde awaitInitialSnapshot yalnız [c1] yakalayıp expected:<[d1, c1]> fail eder.
            runBlocking {
                withTimeout(5_000L) { index.downloadedIds.first { "d1" in it } }
                withTimeout(5_000L) { index.playableIds.first { it == setOf("d1", "c1") } }
            }
            val initial = runBlocking { withTimeout(5_000L) { index.awaitInitialSnapshot() } }
            assertEquals(setOf("d1", "c1"), initial)

            // notifyStreamClosed cache tarafını günceller ve revision'ı artırır;
            // debounce sonrası revision collect'i _cachedIds'i yeniden yazar.
            index.notifyStreamClosed("c1")
            runBlocking { delay(1_600L) }
            // 1_600ms debounce (1_000ms) penceresini kapsar; .value assert'leri yine de
            // akışların yakınsamasını deterministik beklemeden okunmaz.
            runBlocking {
                withTimeout(5_000L) { index.downloadedIds.first { it == setOf("d1") } }
                withTimeout(5_000L) { index.cachedIds.first { it == setOf("c1") } }
                withTimeout(5_000L) { index.playableIds.first { it == setOf("d1", "c1") } }
            }

            assertEquals(setOf("d1"), index.downloadedIds.value)
            assertEquals(setOf("c1"), index.cachedIds.value)
            assertEquals(setOf("d1", "c1"), index.playableIds.value)
            assertTrue(index.isPlayable("d1"))
        } finally {
            fx.close()
        }
    }

    @Test
    fun `localFileOf returns only existing non-empty files`() {
        val fx = newFixture("ysiken_playable_localfile_")
        try {
            val goodFile = writtenFile(fx.filesDir, "good.m4a")
            val hiddenFile = writtenFile(fx.filesDir, "hidden.m4a")
            val emptyFile = writtenFile(fx.filesDir, "empty.m4a", bytes = 0)
            val notDownloadedFile = writtenFile(fx.filesDir, "not-downloaded.m4a")
            val missingFile = File(fx.filesDir, "missing.m4a")
            val downloads = MutableStateFlow(
                listOf(
                    songEntity("good", goodFile),
                    songEntity("hidden", hiddenFile, hidden = true),
                    songEntity("empty", emptyFile),
                    songEntity("missing", missingFile),
                    songEntity("not-downloaded", notDownloadedFile, downloaded = false),
                ),
            )
            val index = PlayableIndex(libraryRepository(downloads), fx.cacheManager, fx.scope)
            runBlocking { withTimeout(5_000L) { index.awaitInitialSnapshot() } }
            // localFiles, _downloadedIds yazılmadan ÖNCE atandığı için indirme akışının
            // "good"u yayması tüm satırların işlendiğini (hidden dahil) deterministik kanıtlar.
            runBlocking { withTimeout(5_000L) { index.downloadedIds.first { "good" in it } } }

            assertEquals(goodFile, index.localFileOf("good"))
            assertEquals(hiddenFile, index.localFileOf("hidden"))
            assertNull(index.localFileOf("empty"))
            assertNull(index.localFileOf("missing"))
            assertNull(index.localFileOf("not-downloaded"))
            assertNull(index.localFileOf("unknown"))
            assertNull(index.localFileOf(""))

            assertTrue(index.isPlayable("good"))
            assertTrue(index.isPlayable("hidden"))
            assertFalse(index.isPlayable("empty"))
            assertFalse(index.isPlayable("missing"))
            assertFalse(index.isPlayable(""))

            assertTrue(goodFile.delete())
            assertNull(index.localFileOf("good"))
        } finally {
            fx.close()
        }
    }
}

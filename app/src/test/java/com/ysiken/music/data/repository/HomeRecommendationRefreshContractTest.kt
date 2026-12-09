package com.ysiken.music.data.repository

import com.ysiken.music.core.database.LibraryDao
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.domain.model.Song
import com.ysiken.music.testutil.ProjectPaths
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Kontratlar:
 * 1) Bayat uretim (generation) ile gelen tekil raf yenilemesi uygulanmaz ve
 *    oneri sogutma havuzu (`recentRecommendedIds`) kirlenmez.
 * 2) Guncel uretimle gelen yenileme uygulanir ve havuza yalniz o durumda yazilir.
 * 3) Disaridan `loadFeedSnapshot()` cagrisi, mutex serbestken kilitlenmeden doner.
 * 4) Kaynak duzeni: `refreshShelf` icindeki her `recordRecentRecommended(updated...)`
 *    cagrisi, ilgili `applyShelfRefresh(...)` cagrisindan SONRA ve `if (applied)`
 *    korumasi altindadir; mutex tutan `getHomeRecommendations` govdesi asla
 *    `loadFeedSnapshot()` (yeniden girilemez sarmalayici) cagirmaz, yalniz
 *    `loadFeedSnapshotLocked()` kullanir.
 *
 * Davranis testleri, repository'yi agir bagimliliklari olmadan kurmak icin
 * `Unsafe.allocateInstance` + yansima ile yalniz ilgili alanlari doldurur;
 * `LibraryDao` bir `Proxy` fakesidir (HomeScreenUiPerfContractTest ile ayni desen).
 */
class HomeRecommendationRefreshContractTest {

    private class Harness(
        val repository: HomeRecommendationRepository,
        val generation: AtomicLong,
        val recentRecommendedIds: MutableSet<String>,
    )

    private fun setField(target: Any, name: String, value: Any?) {
        val field = HomeRecommendationRepository::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    private fun allocateRepository(): HomeRecommendationRepository {
        val unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null)
        val allocate = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
        return allocate.invoke(unsafe, HomeRecommendationRepository::class.java)
            as HomeRecommendationRepository
    }

    private fun defaultReturnValue(returnType: Class<*>): Any? = when {
        returnType == Boolean::class.javaPrimitiveType -> false
        returnType == Int::class.javaPrimitiveType -> 0
        returnType == Long::class.javaPrimitiveType -> 0L
        returnType == Float::class.javaPrimitiveType -> 0f
        returnType == Double::class.javaPrimitiveType -> 0.0
        returnType == List::class.java -> emptyList<Any>()
        returnType == Set::class.java -> emptySet<Any>()
        returnType == Map::class.java -> emptyMap<Any, Any>()
        else -> null
    }

    private fun newHarness(bumpGenerationOnFrequentPlays: Boolean): Harness {
        val generation = AtomicLong(0L)
        val pool = ConcurrentHashMap.newKeySet<String>()
        val bumped = AtomicBoolean(false)
        val frequentEntities = (1..5).map { i ->
            SongEntity(
                videoId = "fq_new_$i",
                title = "Fresh Frequent $i",
                artist = "Artist $i",
                durationSec = 180L,
                thumbnail = "",
            )
        }
        val libraryDao = Proxy.newProxyInstance(
            LibraryDao::class.java.classLoader,
            arrayOf(LibraryDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getAllLibraryVideoIds" -> emptyList<String>()
                "frequentPlays" -> {
                    // Eszamanli bir tam yenileme / snapshot yuklemesi, uretimi
                    // anlik goruntu ile uygulama arasinda artirmis gibi davran:
                    // loadFeedSnapshotLocked tam olarak bunu yapar.
                    if (bumpGenerationOnFrequentPlays && bumped.compareAndSet(false, true)) {
                        generation.incrementAndGet()
                    }
                    frequentEntities
                }
                else -> defaultReturnValue(method.returnType)
            }
        } as LibraryDao

        val repository = allocateRepository()
        setField(repository, "innertube", null)
        setField(repository, "libraryDao", libraryDao)
        setField(repository, "followedArtistDao", null)
        setField(repository, "musicRepository", null)
        setField(repository, "feedbackRepository", FeedbackRepository.forTesting())
        setField(repository, "connectivityPolicy", null)
        setField(repository, "playableIndex", null)
        setField(repository, "context", null)
        setField(repository, "refreshMutex", Mutex())
        setField(repository, "feedGeneration", generation)
        setField(
            repository, "radioCache",
            BoundedTtlCache<String, List<Song>>(
                HomeRecommendationRepository.RADIO_CACHE_MAX_ENTRIES,
                24 * 60 * 60 * 1000L,
            ),
        )
        setField(repository, "radioGate", Semaphore(2))
        setField(
            repository, "artistTracksCache",
            BoundedTtlCache<String, List<Song>>(
                HomeRecommendationRepository.ARTIST_TRACKS_CACHE_MAX_ENTRIES,
                12 * 60 * 60 * 1000L,
            ),
        )
        setField(repository, "artistGate", Semaphore(2))
        setField(
            repository, "cachedFeed",
            listOf(
                HomeShelf(
                    id = "frequent_plays",
                    title = "Sik Dinlenenler",
                    songs = listOf(
                        Song(videoId = "fq_old_1", title = "Old Frequent", artist = "Old Artist"),
                    ),
                ),
            ),
        )
        setField(repository, "lastFetchTime", 0L)
        setField(repository, "snapshotJson", Json { ignoreUnknownKeys = true; encodeDefaults = true })
        setField(repository, "refreshCounter", AtomicLong(0L))
        setField(repository, "recentSeedIds", BoundedAgeSet(24))
        setField(repository, "recentRecommendedIds", pool)
        setField(repository, "recentRecommendedOrder", ConcurrentLinkedQueue<String>())
        setField(repository, "activeShelfSeeds", ConcurrentHashMap<String, String>())
        return Harness(repository, generation, pool)
    }

    @Test
    fun `stale generation refreshShelf does not pollute recentRecommendedIds`() {
        val harness = newHarness(bumpGenerationOnFrequentPlays = true)

        val result = runBlocking {
            withTimeout(5_000) { harness.repository.refreshShelf("frequent_plays") }
        }

        assertNull("bayat sonuc uygulanmamali", result)
        assertTrue(
            "bayat sonuc oneri havuzunu kirletmemeli, havuz: ${harness.recentRecommendedIds}",
            harness.recentRecommendedIds.isEmpty(),
        )
    }

    @Test
    fun `current generation refreshShelf applies and records recentRecommendedIds`() {
        val harness = newHarness(bumpGenerationOnFrequentPlays = false)

        val result = runBlocking {
            withTimeout(5_000) { harness.repository.refreshShelf("frequent_plays") }
        }

        assertNotNull("guncel sonuc uygulanmali", result)
        assertEquals("frequent_plays", result!!.id)
        assertEquals(
            setOf("fq_new_1", "fq_new_2", "fq_new_3", "fq_new_4", "fq_new_5"),
            harness.recentRecommendedIds.toSet(),
        )
        assertEquals(
            harness.recentRecommendedIds.toSet(),
            result.songs.map { it.videoId }.toSet(),
        )
    }

    @Test
    fun `external loadFeedSnapshot returns without deadlock`() {
        val harness = newHarness(bumpGenerationOnFrequentPlays = false)
        val missing = File.createTempFile("home_snap_missing_", ".json").apply { delete() }
        harness.repository.snapshotFileOverride = missing
        try {
            val first = runBlocking {
                withTimeout(5_000) { harness.repository.loadFeedSnapshot() }
            }
            assertNull("yok olan snapshot null donmeli", first)
            // Mutex serbest birakilmis olmali: ikinci dis cagri da kilitlenmemeli.
            val second = runBlocking {
                withTimeout(5_000) { harness.repository.loadFeedSnapshot() }
            }
            assertNull(second)
        } finally {
            missing.delete()
        }
    }

    private fun extractBetween(source: String, startMarker: String, endMarker: String): String {
        val start = source.indexOf(startMarker)
        val end = source.indexOf(endMarker, startIndex = if (start >= 0) start else 0)
        assertTrue("baslangic bulunamadi: $startMarker", start >= 0)
        assertTrue("bitis bulunamadi: $endMarker", end > start)
        return source.substring(start, end)
    }

    private fun indicesOf(haystack: String, needle: String): List<Int> {
        val result = mutableListOf<Int>()
        var from = 0
        while (true) {
            val index = haystack.indexOf(needle, from)
            if (index < 0) break
            result += index
            from = index + needle.length
        }
        return result
    }

    @Test
    fun `source refreshShelf records only after successful apply and locked paths avoid wrapper`() {
        val sourceFile = ProjectPaths.appFile(
            "src/main/java/com/ysiken/music/data/repository/HomeRecommendationRepository.kt",
        )
        assertTrue("kaynak bulunamadi: $sourceFile", sourceFile.isFile)
        val source = sourceFile.readText()

        // Sarmalayici: dis cagri noktasi tek tanimli kapidan gecmeli.
        val wrapper = extractBetween(
            source,
            "suspend fun loadFeedSnapshot(): List<HomeShelf>? = refreshMutex.withLock {",
            "private suspend fun loadFeedSnapshotLocked()",
        )
        assertTrue("wrapper Locked govdeyi cagirmali", wrapper.contains("loadFeedSnapshotLocked()"))
        assertEquals(
            "loadFeedSnapshot() tanimi disinda cagri olmamali",
            1,
            indicesOf(source, "loadFeedSnapshot()").size,
        )

        // Mutex tutan tam yenileme govdesi yalniz Locked varyanti kullanmali.
        val fullRefreshBody = extractBetween(
            source,
            "suspend fun getHomeRecommendations(force: Boolean",
            "suspend fun refreshShelf(shelfId: String)",
        )
        assertTrue(
            "getHomeRecommendations loadFeedSnapshot() cagirmamali (cift kilit)",
            !fullRefreshBody.contains("loadFeedSnapshot()"),
        )
        assertEquals(2, indicesOf(fullRefreshBody, "loadFeedSnapshotLocked()").size)

        // refreshShelf: 7 dalin tamami once uygular, sonra (basariliysa) havuza yazar.
        val refreshBody = extractBetween(
            source,
            "suspend fun refreshShelf(shelfId: String)",
            "private suspend fun applyShelfRefresh",
        )
        val applies = indicesOf(refreshBody, "applyShelfRefresh(shelfId, generation, updated)")
        val records = indicesOf(refreshBody, "recordRecentRecommended(updated.songs.map")
        if (applies.size != 7 || records.size != 7) {
            fail("beklenen 7 uygulama / 7 kayit, bulunan: ${applies.size} / ${records.size}")
        }
        applies.zip(records).forEachIndexed { index, (applyIndex, recordIndex) ->
            assertTrue(
                "dal $index: kayit uygulamadan once olmamali",
                recordIndex > applyIndex,
            )
            val between = refreshBody.substring(applyIndex, recordIndex)
            assertTrue(
                "dal $index: kayit if (applied) korumasi altinda olmali",
                between.contains("if (applied)"),
            )
        }
    }
}

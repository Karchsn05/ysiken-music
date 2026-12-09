package com.ysiken.music.data.repository

import android.content.Context
import com.ysiken.music.core.common.toSong
import com.ysiken.music.core.database.ArtistAffinity
import com.ysiken.music.core.database.FollowedArtistDao
import com.ysiken.music.core.database.LibraryDao
import com.ysiken.music.core.network.ConnectivityPolicy
import com.ysiken.music.core.network.Innertube
import com.ysiken.music.core.player.PlayableIndex
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.MusicRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import kotlin.collections.MutableMap
import javax.inject.Singleton
import androidx.compose.runtime.Immutable
import kotlin.random.Random

/** Ana sayfa rafı: kimlik + başlık + şarkılar. */
@Serializable
@Immutable
data class HomeShelf(
    val id: String,
    val title: String,
    val songs: List<Song>,
)

@Serializable
private data class HomeFeedSnapshotPayload(
    val savedAt: Long = 0L,
    val shelves: List<HomeShelf> = emptyList(),
)

/** Tohum slotu: bir rafın üretilmesi için gerekenler. */
@Immutable
data class SeedSlot(
    val id: String,
    val title: String,
    val videoIds: List<String>,   // birincil + yedek tohumlar (sıralı)
    val anchorVideoIds: List<String> = emptyList(), // Çapa şarkılar (kütüphaneden tanıdık referanslar)
)

internal fun coldStartHomeShelves(
    followedArtists: HomeShelf?,
    trend: HomeShelf?,
    popularHits: HomeShelf? = null,
    newReleases: HomeShelf? = null,
): List<HomeShelf> = listOfNotNull(followedArtists, trend, popularHits, newReleases)

/**
 * Gecikme bütçesi (latency budget) yardımcısı.
 *
 * [TimeoutCancellationException], [CancellationException]'ın alt sınıfıdır; ayrı
 * yakalanmazsa çağıran coroutine'i (ör. HomeViewModel.feedJob) sessizce iptal eder
 * ve yükleme durumu asla sıfırlanmaz → Keşfet'te sonsuz küre. Burada zaman aşımı
 * [fallback] ile karşılanır; GERÇEK iptaller (ekran kapanışı, yeni yenileme) ise
 * yutulmadan yeniden fırlatılır.
 */
internal suspend fun <T> fetchWithLatencyBudget(
    timeoutMs: Long,
    fallback: T,
    block: suspend () -> T,
): T {
    return try {
        withTimeout(timeoutMs) { block() }
    } catch (_: TimeoutCancellationException) {
        fallback
    } catch (c: CancellationException) {
        throw c
    } catch (_: Throwable) {
        fallback
    }
}

/**
 * Sınırlı kapasiteli + TTL'li LRU önbellek: en yaşlı giriş kapasite aşımında tahliye
 * edilir, süresi dolan giriş okumada düşürülür. Tüm erişim `synchronized`.
 */
internal class BoundedTtlCache<K : Any, V : Any>(
    private val maxSize: Int,
    private val ttlMs: Long,
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    private data class Entry<V>(val value: V, val storedAtMs: Long)

    private val effectiveMaxSize: Int = maxSize.coerceAtLeast(1)

    private val entries = object : LinkedHashMap<K, Entry<V>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Entry<V>>?): Boolean =
            size > effectiveMaxSize
    }

    @Synchronized
    fun get(key: K): V? {
        val entry = entries[key] ?: return null
        if (now() - entry.storedAtMs >= ttlMs) {
            entries.remove(key)
            return null
        }
        return entry.value
    }

    @Synchronized
    fun put(key: K, value: V) {
        entries[key] = Entry(value, now())
    }

    @Synchronized
    fun remove(key: K) {
        entries.remove(key)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size
}

/**
 * Sınırlı kapasiteli, yaş-sıralı küme: en yeni öğeler tutulur; duplicate `add`
 * öğeyi kuyruğa (en yeni) taşır ve `false` döner. Tüm erişim `synchronized`.
 *
 * NOT: `kotlin.collections.AbstractSet` salt-okunurdur; mutable küme için
 * `AbstractMutableSet` gerekir.
 */
internal class BoundedAgeSet(
    private val maxSize: Int,
) : AbstractMutableSet<String>() {
    private val effectiveMaxSize: Int = maxSize.coerceAtLeast(1)
    private val backing = LinkedHashSet<String>()

    override val size: Int
        get() = synchronized(this) { backing.size }

    @Synchronized
    override fun add(element: String): Boolean {
        if (!backing.add(element)) {
            backing.remove(element)
            backing.add(element)
            return false
        }
        while (backing.size > effectiveMaxSize) {
            val eldest = backing.first()
            backing.remove(eldest)
        }
        return true
    }

    @Synchronized
    override fun remove(element: String): Boolean = backing.remove(element)

    @Synchronized
    override fun contains(element: String): Boolean = element in backing

    @Synchronized
    override fun clear() {
        backing.clear()
    }

    override fun iterator(): MutableIterator<String> = synchronized(this) { ArrayList(backing).iterator() }
}

/** Tekil raf güncellemesinin uygulanabilirlik kararı (üretim (generation) eşitliği). */
internal fun shouldApplyShelfRefresh(expectedGeneration: Long, currentGeneration: Long): Boolean =
    expectedGeneration == currentGeneration

/**
 * Ana sayfa kişiselleştirilmiş öneri motoru (Faz 3 & Devir 43).
 *
 *  - refreshMutex: single-flight (thundering herd yok)
 *  - seed bazlı kalıcı radio cache (24h; başarısızlık önbelleğe yazılmaz)
 *  - Semaphore(2) eşzamanlılık + withTimeout(4s) gecikme izolasyonu
 *  - CancellationException yeniden fırlatılır (iptal yutulmaz)
 *  - Çapa şarkılar (Anchor Songs): kütüphaneden 1-2 tanıdık referans parça rafın başına yerleşir
 *  - Negatif sinyal filtreleme: Kara liste ve yüksek atlama cezası alan şarkılar/sanatçılar elenir
 *  - Günün zaman dilimi (Dayparting Context): Sabah/Öğle/Akşam/Gece modları
 *  - Takip edilen sanatçılardan güncel çıkanlar rafı
 *  - Tekil raf tazeleme (refreshShelf)
 */
@Singleton
class HomeRecommendationRepository @Inject constructor(
    private val innertube: Innertube,
    private val libraryDao: LibraryDao,
    private val followedArtistDao: FollowedArtistDao,
    private val musicRepository: MusicRepository,
    private val feedbackRepository: FeedbackRepository,
    private val connectivityPolicy: ConnectivityPolicy?,
    private val playableIndex: PlayableIndex?,
    @ApplicationContext private val context: Context?,
) {
    constructor(
        innertube: Innertube,
        libraryDao: LibraryDao,
        followedArtistDao: FollowedArtistDao,
        musicRepository: MusicRepository,
        feedbackRepository: FeedbackRepository,
        connectivityPolicy: ConnectivityPolicy? = null,
        playableIndex: PlayableIndex? = null,
    ) : this(
        innertube = innertube,
        libraryDao = libraryDao,
        followedArtistDao = followedArtistDao,
        musicRepository = musicRepository,
        feedbackRepository = feedbackRepository,
        connectivityPolicy = connectivityPolicy,
        playableIndex = playableIndex,
        context = null,
    )

    private val refreshMutex = Mutex()
    // cachedFeed/lastFetchTime YALNIZ refreshMutex altında erişilir.
    // feedGeneration: loadFeedSnapshot ve refreshShelf anlık görüntüsünde artar;
    // tekil raf güncellemesi ancak üretim hâlâ aynıysa uygulanır.
    private val feedGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val radioCache = BoundedTtlCache<String, List<Song>>(RADIO_CACHE_MAX_ENTRIES, RADIO_CACHE_TTL_MS)
    private val radioGate = Semaphore(2)
    // Görev F: takip edilen sanatçı sayfası taramaları — radyo kapısından AYRI
    // kapı (aynı desen: eşzamanlılık 2), kendi TTL önbelleğiyle.
    private val artistTracksCache =
        BoundedTtlCache<String, List<Song>>(ARTIST_TRACKS_CACHE_MAX_ENTRIES, ARTIST_TRACKS_TTL_MS)
    private val artistGate = Semaphore(2)

    private var cachedFeed: List<HomeShelf>? = null
    private var lastFetchTime = 0L

    @Volatile
    var lastSnapshotSavedAtMs: Long? = null
        private set

    internal var snapshotFileOverride: File? = null
    private val snapshotJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    // Her yenilemede artan atomik sayaç: aynı saat diliminde yapılan ardışık
    // yenilemelerin farklı diversitySeed üretmesini garanti eder.
    private val refreshCounter = java.util.concurrent.atomic.AtomicLong(0L)

    // Tohum soğutması: son yenilemelerde kullanılan tohumlar bir daha seçilmez
    // (havuz izin veriyorsa) → pull-to-refresh her seferinde farklı müzik getirir.
    // Sınırlı (24): en yeniler tutulur; duplicate add tazeler.
    private val recentSeedIds = BoundedAgeSet(24)
    // Son önerilen şarkıların soğutma havuzu (bounded ~200 ID)
    private val recentRecommendedIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val recentRecommendedOrder = java.util.concurrent.ConcurrentLinkedQueue<String>()
    // Her aktif rafın şu an kullandığı birincil tohum id'si
    private val activeShelfSeeds = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun recordRecentSeed(seedId: String) {
        recentSeedIds.add(seedId)
    }

    private fun recordRecentRecommended(videoIds: Iterable<String>) {
        for (id in videoIds) {
            if (id.isNotBlank() && recentRecommendedIds.add(id)) {
                recentRecommendedOrder.add(id)
            }
        }
        while (recentRecommendedIds.size > MAX_RECENT_RECOMMENDED_IDS) {
            val oldest = recentRecommendedOrder.poll() ?: break
            recentRecommendedIds.remove(oldest)
        }
    }

    private fun snapshotFile(): File? =
        snapshotFileOverride ?: context?.filesDir?.let { File(it, SNAPSHOT_FILE_NAME) }

    suspend fun saveFeedSnapshot(shelves: List<HomeShelf>) = withContext(Dispatchers.IO) {
        if (shelves.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        lastSnapshotSavedAtMs = now
        val file = snapshotFile() ?: return@withContext
        runCatching {
            file.parentFile?.mkdirs()
            val payload = HomeFeedSnapshotPayload(savedAt = now, shelves = shelves)
            file.writeText(snapshotJson.encodeToString(payload), Charsets.UTF_8)
        }
    }

    private suspend fun readFeedSnapshotFromDisk(): List<HomeShelf>? = withContext(Dispatchers.IO) {
        val file = snapshotFile() ?: return@withContext null
        if (!file.exists() || !file.isFile) return@withContext null
        runCatching {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) return@runCatching null
            val payload = runCatching {
                snapshotJson.decodeFromString<HomeFeedSnapshotPayload>(raw)
            }.getOrElse {
                val shelves = snapshotJson.decodeFromString<List<HomeShelf>>(raw)
                HomeFeedSnapshotPayload(savedAt = file.lastModified(), shelves = shelves)
            }
            if (payload.savedAt > 0L) {
                lastSnapshotSavedAtMs = payload.savedAt
            } else if (lastSnapshotSavedAtMs == null) {
                lastSnapshotSavedAtMs = file.lastModified().takeIf { it > 0L }
            }
            payload.shelves.mapNotNull { shelf ->
                val filtered = shelf.songs.filterNot {
                    feedbackRepository.isBlacklisted(it.videoId, it.artist)
                }
                if (filtered.isNotEmpty()) shelf.copy(songs = filtered) else null
            }.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    suspend fun loadFeedSnapshot(): List<HomeShelf>? = refreshMutex.withLock {
        loadFeedSnapshotLocked()
    }

    /** Mutex sahipliğinde çalışır; çağıran kilidi tutuyor olmalıdır (yeniden giriş YOK). */
    private suspend fun loadFeedSnapshotLocked(): List<HomeShelf>? {
        feedGeneration.incrementAndGet()
        val loaded = readFeedSnapshotFromDisk()
        if (loaded != null) {
            cachedFeed = loaded
            recordRecentRecommended(loaded.flatMap { shelf -> shelf.songs.map { it.videoId } })
        }
        return loaded
    }

    /**
     * C.13 — Çevrimdışı Keşfet Düzeni:
     * Ağ yokken yerel kaynaklardan (İndirilenler, SimpleCache Önbelleği, Sık Dinlenenler,
     * Unuttuğun İndirmeler, Sanatçı İndirme Rafları ve Disk Snapshot) zengin raflar kurar.
     */
    suspend fun buildOfflineHomeShelves(): List<HomeShelf> = withContext(Dispatchers.IO) {
        val shelves = mutableListOf<HomeShelf>()
        val snapshot = readFeedSnapshotFromDisk()

        val allDownloadedEntities = runCatching { libraryDao.downloadedSongsOnce() }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrDefault(emptyList())
            .filter { !it.hidden }
        val allDownloadedSongs = allDownloadedEntities
            .map { it.toSong() }
            .filterNot { feedbackRepository.isBlacklisted(it.videoId, it.artist) }

        // 1. "offline_downloads" — "İndirilenler"
        val downloadedTop = allDownloadedSongs.take(20)
        if (downloadedTop.isNotEmpty()) {
            shelves.add(HomeShelf(id = "offline_downloads", title = context?.getString(com.ysiken.music.R.string.shelf_downloads) ?: "İndirilenler", songs = downloadedTop))
        }

        // 2. "offline_cached" — "Önbellekte Hazır"
        val downloadedIdSet = playableIndex?.downloadedIds?.value
            ?.takeIf { it.isNotEmpty() }
            ?: allDownloadedEntities.map { it.videoId }.toSet()
        val cachedOnlyIds = (playableIndex?.cachedIds?.value.orEmpty() - downloadedIdSet).toList()
        if (cachedOnlyIds.isNotEmpty()) {
            val cachedSongs = runCatching { libraryDao.getSongsByIds(cachedOnlyIds.take(40)) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                .getOrDefault(emptyList())
                .filter { !it.hidden }
                .map { it.toSong() }
                .filterNot { feedbackRepository.isBlacklisted(it.videoId, it.artist) }
                .take(20)
            if (cachedSongs.isNotEmpty()) {
                shelves.add(HomeShelf(id = "offline_cached", title = context?.getString(com.ysiken.music.R.string.shelf_cache_ready) ?: "Önbellekte Hazır", songs = cachedSongs))
            }
        }

        // 3. "frequent_plays" — "Sık Dinlediklerin (Çevrimdışı)"
        val frequentOffline = frequentShelf()
            ?.songs
            ?.filter { playableIndex?.isPlayable(it.videoId) != false }
            .orEmpty()
        if (frequentOffline.isNotEmpty()) {
            shelves.add(
                HomeShelf(
                    id = "frequent_plays",
                    title = context?.getString(com.ysiken.music.R.string.shelf_frequent_offline) ?: "Sık Dinlediklerin (Çevrimdışı)",
                    songs = frequentOffline,
                ),
            )
        }

        // 4. "offline_forgotten" — "Unuttuğun İndirmeler"
        val forgottenCutoff = System.currentTimeMillis() - OFFLINE_FORGOTTEN_MS
        val forgottenDownloads = runCatching {
            libraryDao.forgottenDownloadedSongs(forgottenCutoff, 15)
        }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrDefault(emptyList())
            .map { it.toSong() }
            .filterNot { feedbackRepository.isBlacklisted(it.videoId, it.artist) }
        if (forgottenDownloads.isNotEmpty()) {
            shelves.add(
                HomeShelf(
                    id = "offline_forgotten",
                    title = context?.getString(com.ysiken.music.R.string.shelf_forgotten_downloads) ?: "Unuttuğun İndirmeler",
                    songs = forgottenDownloads,
                ),
            )
        }

        // 5. Sanatçı bazlı indirme rafları (en çok parçası olan ilk 2 sanatçı, en az 3 parça)
        allDownloadedSongs
            .filter { it.artist.isNotBlank() }
            .groupBy { it.artist.trim() }
            .entries
            .filter { it.value.size >= 3 }
            .sortedByDescending { it.value.size }
            .take(2)
            .forEach { (artist, artistSongs) ->
                shelves.add(
                    HomeShelf(
                        id = "offline_artist_$artist",
                        title = "$artist · Çevrimdışı",
                        songs = artistSongs.take(15),
                    ),
                )
            }

        // 6. Disk snapshot varsa ve yukarıdaki raflar azsa snapshot'taki rafları da sona ekle
        // Çevrimdışı modda snapshot raflarındaki çalınamayan şarkıları filtrele; boş kalan rafları ekleme
        if (!snapshot.isNullOrEmpty() && shelves.size < 4) {
            val existingShelfIds = shelves.map { it.id }.toHashSet()
            for (snapShelf in snapshot) {
                if (snapShelf.id !in existingShelfIds) {
                    val playableSongs = if (playableIndex != null) {
                        snapShelf.songs.filter { playableIndex.isPlayable(it.videoId) }
                    } else {
                        snapShelf.songs
                    }
                    if (playableSongs.isNotEmpty()) {
                        shelves.add(snapShelf.copy(songs = playableSongs))
                    }
                }
            }
        }

        shelves
    }

    suspend fun getHomeRecommendations(force: Boolean = false): List<HomeShelf> = refreshMutex.withLock {
        // B3: Çevrimdışı açılışta ağa hiç çıkma ve cachedFeed/lastFetchTime'ı ASLA çevrimdışı sonuçla ezme!
        if (connectivityPolicy?.isOfflineNow() == true) {
            return@withLock buildOfflineHomeShelves()
        }

        val now = System.currentTimeMillis()
        if (!force && cachedFeed != null && now - lastFetchTime < TTL_MS) return@withLock cachedFeed!!

        if (force) {
            radioCache.clear()
        }
        val refreshEpoch = refreshCounter.incrementAndGet()
        cachedFeed?.forEach { shelf ->
            recordRecentRecommended(shelf.songs.map { it.videoId })
        }

        val slots = planSeeds()
        if (slots.isEmpty()) {
            val excludeCold = (recentRecommendedIds + recentSeedIds).toSet()
            val shouldShuffleCold = force || refreshEpoch > 1L
            val followed = followedArtistsShelf(excludeCold)
            val (trend, popular, newRel) = supervisorScope {
                val t = async { trendShelf(exclude = excludeCold, shuffle = shouldShuffleCold) }
                val p = async { popularHitsShelf(exclude = excludeCold, shuffle = shouldShuffleCold) }
                val n = async { newReleasesShelf(exclude = excludeCold, shuffle = shouldShuffleCold) }
                Triple(t.await(), p.await(), n.await())
            }
            val cold = coldStartHomeShelves(followed, trend, popular, newRel)
            if (cold.isNotEmpty()) {
                cachedFeed = cold
                lastFetchTime = System.currentTimeMillis()
                recordRecentRecommended(cold.flatMap { it.songs }.map { it.videoId })
                saveFeedSnapshot(cold)
                return@withLock cold
            }
            return@withLock loadFeedSnapshotLocked() ?: cold
        }

        val hadRemoteSeedSlots = slots.any { it.id != "forgotten" && it.videoIds.isNotEmpty() }
        var remoteShelfCount = 0

        val librarySeen = libraryDao.getAllLibraryVideoIds().toSet()
        val seen = (librarySeen + recentRecommendedIds + recentSeedIds).toMutableSet()
        val artistCount = mutableMapOf<String, Int>()

        val shelves = mutableListOf<HomeShelf>()
        supervisorScope {
            val jobs = slots.map { slot ->
                async(Dispatchers.IO) {
                    if (slot.id == "forgotten") {
                        emptyList()
                    } else {
                        // Yedek tohumlar sıralı denenir: fetchRadio hata/veri yokluğunda
                        // boş liste döndürdüğünden, "isNotEmpty" şartı olmadan ilk
                        // tohumda takılı kalırdı (takeIf ile yedeklere geçilir).
                        slot.videoIds.firstNotNullOfOrNull { seed ->
                            fetchRadio(seed).takeIf { it.isNotEmpty() }
                        } ?: emptyList()
                    }
                }
            }
            // Deterministik montaj: slot sırasıyla bekle, tek yerde birleştir
            slots.forEachIndexed { index, slot ->
                if (slot.id == "forgotten") {
                    val forgottenAll = withContext(Dispatchers.IO) {
                        libraryDao.getForgottenFavorites(System.currentTimeMillis() - FORGOTTEN_MS)
                    }
                        .map { it.toSong() }
                        .filterNot { feedbackRepository.isBlacklisted(it.videoId, it.artist) }
                    val forgottenFresh = forgottenAll.filter { it.videoId !in recentRecommendedIds }
                    val forgottenSongs = if (forgottenFresh.size >= MIN_SHELF) {
                        forgottenFresh.shuffled(Random(refreshEpoch xor System.currentTimeMillis()))
                    } else {
                        forgottenAll.shuffled(Random(refreshEpoch xor System.currentTimeMillis()))
                    }
                    if (forgottenSongs.size >= MIN_SHELF) {
                        val pickedForgotten = forgottenSongs.take(12)
                        shelves.add(HomeShelf("forgotten", "Unuttuğun Favoriler", pickedForgotten))
                        pickedForgotten.forEach { seen.add(it.videoId) }
                    }
                    return@forEachIndexed
                }

                val songs = try {
                    jobs[index].await()
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    emptyList()
                }
                if (songs.isEmpty()) return@forEachIndexed

                val anchorSongs = if (slot.anchorVideoIds.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        libraryDao.getSongsByIds(slot.anchorVideoIds).map { it.toSong() }
                    }
                } else emptyList()

                val currentHour = System.currentTimeMillis() / (60 * 60 * 1000L)
                val diversitySeed = (currentHour * 31L + refreshEpoch) xor slot.id.hashCode().toLong()
                val isExcludedFn: (Song) -> Boolean = {
                    feedbackRepository.isBlacklisted(it.videoId, it.artist) ||
                        feedbackRepository.isHighSkipRatio(it.videoId, it.artist)
                }
                var shelf = ShelfAssembler.assemble(
                    slot = slot,
                    radio = songs,
                    seen = seen,
                    artistCount = artistCount,
                    allowAnchorCount = if (slot.anchorVideoIds.isNotEmpty()) 1 else 0,
                    anchors = anchorSongs,
                    isExcluded = isExcludedFn,
                    seed = diversitySeed,
                )
                if (shelf == null || shelf.songs.size < MIN_SHELF) {
                    val currentFeedIds = shelves.flatMapTo(HashSet()) { s -> s.songs.map { it.videoId } }
                    val fallbackSeen = (librarySeen + currentFeedIds).toMutableSet()
                    shelf = ShelfAssembler.assemble(
                        slot = slot,
                        radio = songs,
                        seen = fallbackSeen,
                        artistCount = artistCount,
                        allowAnchorCount = if (slot.anchorVideoIds.isNotEmpty()) 1 else 0,
                        anchors = anchorSongs,
                        isExcluded = isExcludedFn,
                        seed = diversitySeed,
                    )
                    shelf?.songs?.forEach { seen.add(it.videoId) }
                }
                if (shelf != null && shelf.songs.size >= MIN_SHELF) {
                    shelves.add(shelf)
                    remoteShelfCount++
                    slot.videoIds.firstOrNull()?.let { seed ->
                        activeShelfSeeds[shelf.id] = seed
                    }
                }
            }
        }

        // Takip Edilenlerden Yeni Çıkanlar (Followed Artists)
        followedArtistsShelf(seen)?.let { followed ->
            val insertAt = minOf(2, shelves.size)
            shelves.add(insertAt, followed)
            remoteShelfCount++
        }

        if (shelves.isEmpty()) {
            trendShelf(exclude = recentRecommendedIds, shuffle = force || refreshEpoch > 1L)?.let {
                shelves.add(it)
                remoteShelfCount++
            }
        }

        // Sık Dinlenenler (hafta + ay): Room'da tutulan playCount/lastPlayedAt
        // üzerinden YEREL raf — ağ yok. Akıllı/rastgele sıra: en çok dinlenen
        // hep en önde durmasın diye saatlik tohumlu karıştırma.
        frequentShelf()?.let { frequent ->
            val insertAt = minOf(1, shelves.size)
            shelves.add(insertAt, frequent)
        }

        // B3: Online modda tüm uzak fetchRadio çağrıları başarısız olduysa (yalnızca yerel
        // frequent_plays veya forgotten kaldıysa), cachedFeed ve lastFetchTime'ı güncelleme;
        // varsa diskteki son başarılı snapshot'ı döndür.
        if (hadRemoteSeedSlots && remoteShelfCount == 0) {
            return@withLock loadFeedSnapshotLocked()?.takeIf { it.isNotEmpty() } ?: shelves
        }

        cachedFeed = shelves
        lastFetchTime = System.currentTimeMillis()
        if (shelves.isNotEmpty()) {
            recordRecentRecommended(shelves.flatMap { it.songs }.map { it.videoId })
            saveFeedSnapshot(shelves)
        }
        shelves
    }

    /**
     * Tekil raf yenileme (Per-Shelf Refresh).
     * Tüm sayfayı yüklemeden yalnız ilgili rafın tohumunu tazeleyip montajlar.
     *
     * A) Seen kümesine kütüphanenin yanı sıra o anda bu rafta ve diğer raflarda
     *    bulunan tüm şarkılar eklenir (tekrar eden parça gelmez).
     * B) İlgili raf için akıllı tohum rotasyonu (planRotatedSeedForShelf) yapılarak
     *    deterministik aynı şarkıların gelmesi engellenir.
     * C) frequent_plays ve followed_artists özel raflarında taze/öteki içerikler seçilir.
     */
    suspend fun refreshShelf(shelfId: String): HomeShelf? {
        val refreshEpoch = refreshCounter.incrementAndGet()
        // Anlık görüntü + üretim mutex altında alınır; ağ/yerel iş mutex DIŞINDA
        // yapılır, sonuç üretim hâlâ aynıysa mutex altında uygulanır.
        val (currentFeed, generation) = refreshMutex.withLock {
            val gen = feedGeneration.incrementAndGet()
            cachedFeed.orEmpty() to gen
        }
        val currentShelf = currentFeed.firstOrNull { it.id == shelfId }
        val currentShelfSongIds = currentShelf?.songs?.map { it.videoId }?.toSet().orEmpty()

        val librarySeen = libraryDao.getAllLibraryVideoIds().toSet()
        val seen = (librarySeen + recentRecommendedIds + recentSeedIds).toMutableSet()
        // 1) O anda bu rafta olan mevcut şarkıları ekle (tekrar gelmesin)
        seen.addAll(currentShelfSongIds)
        // 2) Diğer aktif raflardaki şarkıları ekle (raflar arası dedup)
        currentFeed.filter { it.id != shelfId }.flatMap { it.songs }.forEach { seen.add(it.videoId) }

        val artistCount = mutableMapOf<String, Int>()

        if (shelfId == "followed_artists") {
            val currentArtists = currentShelf?.songs?.map { it.artist }?.toSet().orEmpty()
            val updated = followedArtistsShelf(seen, currentArtists, currentShelfSongIds)
            if (updated != null) {
                val applied = applyShelfRefresh(shelfId, generation, updated)
                if (applied) {
                    recordRecentRecommended(updated.songs.map { it.videoId })
                }
                return if (applied) updated else null
            }
            return updated
        }
        if (shelfId == "frequent_plays") {
            val updated = frequentShelf(currentShelfSongIds)
            if (updated != null) {
                val applied = applyShelfRefresh(shelfId, generation, updated)
                if (applied) {
                    recordRecentRecommended(updated.songs.map { it.videoId })
                }
                return if (applied) updated else null
            }
            return updated
        }
        if (shelfId == "forgotten") {
            val forgottenAll = withContext(Dispatchers.IO) {
                libraryDao.getForgottenFavorites(System.currentTimeMillis() - FORGOTTEN_MS)
            }
                .map { it.toSong() }
                .filterNot { feedbackRepository.isBlacklisted(it.videoId, it.artist) }
            val (unseen, alreadySeen) = forgottenAll.partition { it.videoId !in currentShelfSongIds }
            val forgottenSongs = unseen.shuffled() + alreadySeen.shuffled()
            val updated = if (forgottenSongs.size >= MIN_SHELF) {
                HomeShelf("forgotten", "Unuttuğun Favoriler", forgottenSongs.take(12))
            } else null
            if (updated != null) {
                val applied = applyShelfRefresh(shelfId, generation, updated)
                if (applied) {
                    recordRecentRecommended(updated.songs.map { it.videoId })
                }
                return if (applied) updated else null
            }
            return updated
        }
        if (shelfId == "trend") {
            val updated = trendShelf(exclude = currentShelfSongIds + recentRecommendedIds, shuffle = true)
            if (updated != null) {
                val applied = applyShelfRefresh(shelfId, generation, updated)
                if (applied) {
                    recordRecentRecommended(updated.songs.map { it.videoId })
                }
                return if (applied) updated else null
            }
            return updated
        }
        if (shelfId == "popular_hits") {
            val updated = popularHitsShelf(exclude = currentShelfSongIds + recentRecommendedIds, shuffle = true)
            if (updated != null) {
                val applied = applyShelfRefresh(shelfId, generation, updated)
                if (applied) {
                    recordRecentRecommended(updated.songs.map { it.videoId })
                }
                return if (applied) updated else null
            }
            return updated
        }
        if (shelfId == "new_releases") {
            val updated = newReleasesShelf(exclude = currentShelfSongIds + recentRecommendedIds, shuffle = true)
            if (updated != null) {
                val applied = applyShelfRefresh(shelfId, generation, updated)
                if (applied) {
                    recordRecentRecommended(updated.songs.map { it.videoId })
                }
                return if (applied) updated else null
            }
            return updated
        }

        // Tohum rotasyonu: İlgili slot için FARKLI bir tohum seç
        val oldSeed = activeShelfSeeds[shelfId] ?: currentShelf?.songs?.firstOrNull()?.videoId
        val activeSeeds = activeShelfSeeds.values.toSet()

        val slot = planRotatedSeedForShelf(shelfId, currentShelf, oldSeed, activeSeeds) ?: return null

        val songs = slot.videoIds.firstNotNullOfOrNull { seed ->
            radioCache.remove(seed)
            fetchRadio(seed).takeIf { it.isNotEmpty() }
        } ?: emptyList()

        if (songs.isEmpty()) return null
        val anchorSongs = if (slot.anchorVideoIds.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                libraryDao.getSongsByIds(slot.anchorVideoIds).map { it.toSong() }
            }
        } else emptyList()

        val refreshSeed = (System.currentTimeMillis() + refreshEpoch * 31L) xor slot.id.hashCode().toLong()
        val isExcludedFn: (Song) -> Boolean = {
            feedbackRepository.isBlacklisted(it.videoId, it.artist) ||
                feedbackRepository.isHighSkipRatio(it.videoId, it.artist)
        }
        var updated = ShelfAssembler.assemble(
            slot = slot,
            radio = songs,
            seen = seen,
            artistCount = artistCount,
            allowAnchorCount = if (slot.anchorVideoIds.isNotEmpty()) 1 else 0,
            anchors = anchorSongs,
            isExcluded = isExcludedFn,
            seed = refreshSeed,
        )

        // Eğer raflar arası dedup çok katı gelip 4 şarkının altına indiyse,
        // sadece mevcut rafın şarkılarını hariç tutarak bir şans daha ver (boş dönmemesi için)
        if (updated == null) {
            val fallbackSeen = (librarySeen + currentShelfSongIds).toMutableSet()
            updated = ShelfAssembler.assemble(
                slot = slot,
                radio = songs,
                seen = fallbackSeen,
                artistCount = artistCount,
                allowAnchorCount = if (slot.anchorVideoIds.isNotEmpty()) 1 else 0,
                anchors = anchorSongs,
                isExcluded = isExcludedFn,
                seed = refreshSeed,
            )
        }

        if (updated != null) {
            slot.videoIds.firstOrNull()?.let { newSeed ->
                activeShelfSeeds[shelfId] = newSeed
                recordRecentSeed(newSeed)
            }
            val applied = applyShelfRefresh(shelfId, generation, updated)
            if (applied) {
                recordRecentRecommended(updated.songs.map { it.videoId })
            }
            return if (applied) updated else null
        }

        return updated
    }

    /**
     * Raf güncellemesini yalnız üretim ([feedGeneration]) bekçisiyle aynıysa uygular:
     * arada tam yenileme/snapshot yüklemesi olduysa sonuç bayat sayılır ve yazılmaz.
     */
    private suspend fun applyShelfRefresh(shelfId: String, generation: Long, updated: HomeShelf): Boolean =
        refreshMutex.withLock {
            if (!shouldApplyShelfRefresh(generation, feedGeneration.get())) {
                false
            } else {
                updateCachedFeedLocked(shelfId, updated)
                true
            }
        }

    /** Yalnız [refreshMutex] altında çağrılır. */
    private fun updateCachedFeedLocked(shelfId: String, updated: HomeShelf) {
        cachedFeed?.let { current ->
            cachedFeed = current.map { if (it.id == shelfId) updated else it }
        }
    }

    /**
     * Bireysel raf yenileme için akıllı tohum rotasyonu.
     * Eski tohum ve diğer aktif rafların kullandığı tohumlar elenerek taze bir tohum atanır.
     */
    private suspend fun planRotatedSeedForShelf(
        shelfId: String,
        currentShelf: HomeShelf?,
        oldSeed: String?,
        activeSeeds: Set<String>,
    ): SeedSlot? {
        val likedPool = libraryDao.getRecentLikedSeedPool(50)
        val downloadedSongs = libraryDao.recentlyDownloaded(25)
        val topArtists = libraryDao.getTopArtistsWithBrowseId(10)

        val excludeSeeds = mutableSetOf<String>()
        if (oldSeed != null) excludeSeeds.add(oldSeed)
        excludeSeeds.addAll(activeSeeds)

        fun pickFromLiked(): com.ysiken.music.core.database.SongEntity? {
            return likedPool.firstOrNull { it.videoId !in excludeSeeds && it.videoId !in recentSeedIds }
                ?: likedPool.firstOrNull { it.videoId !in excludeSeeds }
                ?: likedPool.firstOrNull { it.videoId != oldSeed }
                ?: likedPool.shuffled().firstOrNull()
        }

        return when {
            shelfId == "quick_picks" -> {
                val seed = pickFromLiked()
                seed?.let {
                    SeedSlot("quick_picks", "Hızlı Seçimler", listOf(it.videoId), listOf(it.videoId))
                }
            }

            shelfId == "because" -> {
                val seed = pickFromLiked()
                seed?.let {
                    val title = "Çünkü ${it.title.take(24)} Dinledin"
                    SeedSlot("because", title, listOf(it.videoId), listOf(it.videoId))
                }
            }

            shelfId in listOf("morning_vibe", "afternoon_energy", "evening_groove", "night_deep") -> {
                val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                val (_, daypartTitle) = when (hour) {
                    in 6..10 -> "morning_vibe" to "Güne Başlarken"
                    in 11..17 -> "afternoon_energy" to "Günün Ritmi"
                    in 18..23 -> "evening_groove" to "Akşam Dinletisi"
                    else -> "night_deep" to "Gece Seansı"
                }
                val seed = pickFromLiked()
                seed?.let {
                    SeedSlot(shelfId, currentShelf?.title ?: daypartTitle, listOf(it.videoId), listOf(it.videoId))
                }
            }

            shelfId == "similar_downloaded" -> {
                val candidate = downloadedSongs.firstOrNull { it.videoId !in excludeSeeds && it.videoId !in recentSeedIds }
                    ?: downloadedSongs.firstOrNull { it.videoId !in excludeSeeds }
                    ?: downloadedSongs.firstOrNull { it.videoId != oldSeed }
                    ?: libraryDao.getTopDownloadedSeed()
                candidate?.let {
                    SeedSlot("similar_downloaded", "İndirdiklerine Benzer", listOf(it.videoId), listOf(it.videoId))
                }
            }

            shelfId == "artist_mix" -> {
                val currentArtistName = currentShelf?.title?.removeSuffix(" Mix'i")?.trim()
                val candidateArtist = topArtists.firstOrNull { it.artist != currentArtistName && it.artistBrowseId.isNotBlank() }
                    ?: topArtists.shuffled().firstOrNull()

                candidateArtist?.let { artist ->
                    val songId = libraryDao.getTopSongOfArtist(artist.artistBrowseId)
                    if (songId != null) {
                        SeedSlot("artist_mix", "${artist.artist} Mix'i", listOf(songId), listOf(songId))
                    } else null
                }
            }

            shelfId == "playlist" -> {
                val playlistRow = libraryDao.getRandomPlaylist()
                playlistRow?.let { row ->
                    val songId = libraryDao.getRandomSongFromPlaylist(row.playlistId)
                    if (songId != null) {
                        SeedSlot("playlist", "\"${row.playlistName}\" Havasında", listOf(songId), listOf(songId))
                    } else null
                }
            }

            else -> {
                val slots = planSeeds()
                slots.firstOrNull { it.id == shelfId } ?: slots.firstOrNull()
            }
        }
    }

    /** Haftanın + ayın sık dinlenenleri: 7 gün ve 30 gün pencereleri birleştirilir,
     *  tekrarsız, rastgele sırayla. */
    private suspend fun frequentShelf(currentShelfSongIds: Set<String> = emptySet()): HomeShelf? {
        val now = System.currentTimeMillis()
        val weekly = withContext(Dispatchers.IO) {
            libraryDao.frequentPlays(now - 7L * 24 * 60 * 60 * 1000, 20)
        }
        val monthly = withContext(Dispatchers.IO) {
            libraryDao.frequentPlays(now - 30L * 24 * 60 * 60 * 1000, 30)
        }
        val merged = (weekly.map { it.videoId to it } + monthly.map { it.videoId to it })
            .toMap()
            .values
            .map { it.toSong() }
            .filterNot { feedbackRepository.isBlacklisted(it.videoId, it.artist) }
        if (merged.isEmpty()) return null

        val picked = if (currentShelfSongIds.isNotEmpty()) {
            val (unseen, alreadySeen) = merged.partition { it.videoId !in currentShelfSongIds }
            (unseen.shuffled() + alreadySeen.shuffled()).take(10)
        } else {
            merged.shuffled(Random(now / (60L * 60 * 1000))).take(10)
        }
        if (picked.size < MIN_SHELF) return null
        return HomeShelf(id = "frequent_plays", title = context?.getString(com.ysiken.music.R.string.shelf_frequent) ?: "Sık Dinlenenler", songs = picked)
    }

    /** Görev F — "Takip Ettiklerin": Room'daki takip edilen sanatçıların güncel parçaları. */
    private suspend fun followedArtistsShelf(
        exclude: Set<String>,
        currentShelfArtistNames: Set<String> = emptySet(),
        currentShelfSongIds: Set<String> = emptySet(),
    ): HomeShelf? {
        val allFollowed = withContext(Dispatchers.IO) { followedArtistDao.followedOnce(15) }
        if (allFollowed.isEmpty()) return null

        val shouldDiversify = currentShelfArtistNames.isNotEmpty() || currentShelfSongIds.isNotEmpty() || refreshCounter.get() > 1L
        val targetArtists = if (currentShelfArtistNames.isNotEmpty()) {
            val (otherArtists, currentArtists) = allFollowed.partition { it.name !in currentShelfArtistNames }
            otherArtists.shuffled() + currentArtists.shuffled()
        } else if (shouldDiversify) {
            allFollowed.shuffled()
        } else {
            allFollowed
        }

        val artistsToFetch = targetArtists.take(FOLLOWED_ARTIST_QUOTA + 2)

        val perArtist: List<List<Song>> = supervisorScope {
            val jobs = artistsToFetch.map { artist ->
                async(Dispatchers.IO) { fetchArtistTracks(artist.artistId) }
            }
            jobs.map { job ->
                try {
                    job.await()
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    emptyList()
                }
            }
        }

        fun pickTracks(exclusionSet: Set<String>): MutableList<Song> {
            val result = mutableListOf<Song>()
            for (tracks in perArtist) {
                if (result.size >= FOLLOWED_SHELF_SIZE) break
                val candidateTracks = if (shouldDiversify) tracks.shuffled() else tracks
                for (song in candidateTracks) {
                    if (result.size >= FOLLOWED_SHELF_SIZE) break
                    if (song.videoId in exclusionSet) continue
                    if (feedbackRepository.isBlacklisted(song.videoId, song.artist)) continue
                    if (result.any { it.videoId == song.videoId }) continue
                    result.add(song)
                }
            }
            return result
        }

        var picked = pickTracks(exclude)
        if (picked.size < MIN_SHELF && currentShelfSongIds.isNotEmpty()) {
            picked = pickTracks(currentShelfSongIds)
        }
        if (picked.size < MIN_SHELF && exclude.isNotEmpty()) {
            picked = pickTracks(emptySet())
        }
        if (picked.size < MIN_SHELF) return null
        return HomeShelf(id = "followed_artists", title = context?.getString(com.ysiken.music.R.string.shelf_followed) ?: "Takip Ettiklerin", songs = picked)
    }

    private suspend fun fetchArtistTracks(artistId: String): List<Song> {
        val cached = artistTracksCache.get(artistId)
        if (cached != null) {
            return cached
        }
        // NOT: Gecikme bütçesi SEMAFOR DIŞINDA tutulur; sanatçı kapısında beklerken
        // geçen süre de bütçeden düşer, böylece raf yüklemesi 4 sn ile sınırlı kalır.
        return fetchWithLatencyBudget(REMOTE_LATENCY_BUDGET_MS, emptyList()) {
            artistGate.withPermit {
                withContext(Dispatchers.IO) {
                    val detail = musicRepository.browse(artistId).getOrNull()
                        as? com.ysiken.music.domain.model.BrowseResult.ArtistDetail
                    val songs = detail?.songs
                        ?.filter { it.durationSec == 0L || it.durationSec in 30..900 }
                        .orEmpty()
                    if (songs.isNotEmpty()) {
                        artistTracksCache.put(artistId, songs)
                    }
                    songs
                }
            }
        }
    }

    private suspend fun fetchRadio(videoId: String): List<Song> {
        val cached = radioCache.get(videoId)
        if (cached != null) {
            return cached
        }
        // NOT: Gecikme bütçesi SEMAFOR DIŞINDA tutulur; radyo kapısında beklerken
        // geçen süre de bütçeden düşer, böylece raf yüklemesi 4 sn ile sınırlı kalır.
        return fetchWithLatencyBudget(REMOTE_LATENCY_BUDGET_MS, emptyList()) {
            radioGate.withPermit {
                withContext(Dispatchers.IO) {
                    val songs = innertube.radio(videoId).songs
                    if (songs.isNotEmpty()) {
                        radioCache.put(videoId, songs)
                    }
                    songs
                }
            }
        }
    }

    /** Kütüphane sinyallerinden tohum slotlarını kurar (deterministik çeşitlilik + dayparting). */
    private suspend fun planSeeds(): List<SeedSlot> {
        val likedPool = libraryDao.getRecentLikedSeedPool(30)
        val downloadedSeed = libraryDao.getTopDownloadedSeed()
        val playlistRow = libraryDao.getRandomPlaylist()
        val forgotten = libraryDao.getForgottenFavorites(System.currentTimeMillis() - FORGOTTEN_MS)
        val topArtists = libraryDao.getTopArtistsWithBrowseId(5)

        val slots = mutableListOf<SeedSlot>()
        val used = mutableSetOf<String>()

        fun takeFrom(pool: List<String>): String? =
            (pool.firstOrNull { it !in used && it !in recentSeedIds }
                ?: pool.firstOrNull { it !in used })?.also { used.add(it) }

        // Günün zaman dilimi ağırlıklandırması (Dayparting context)
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val (daypartId, daypartTitle) = when (hour) {
            in 6..10 -> "morning_vibe" to "Güne Başlarken"
            in 11..17 -> "afternoon_energy" to "Günün Ritmi"
            in 18..23 -> "evening_groove" to "Akşam Dinletisi"
            else -> "night_deep" to "Gece Seansı"
        }
        takeFrom(likedPool.map { it.videoId }.shuffled())?.let { seed ->
            slots.add(SeedSlot(daypartId, daypartTitle, listOf(seed), listOf(seed)))
        }

        // 1) Hızlı Seçimler: güncel favori (çapa tohumlu)
        takeFrom(likedPool.map { it.videoId }.shuffled())
            ?.let { slots.add(SeedSlot("quick_picks", "Hızlı Seçimler", listOf(it), listOf(it))) }

        // 2) Çünkü X Dinledin: farklı bir beğeni tohumu (çapa tohumlu)
        takeFrom(likedPool.map { it.videoId }.shuffled())?.let { seed ->
            val seedSong = likedPool.firstOrNull { it.videoId == seed }
            slots.add(
                SeedSlot(
                    "because",
                    seedSong?.let { "Çünkü ${it.title.take(24)} Dinledin" } ?: "Çünkü Dinledin",
                    listOf(seed),
                    listOf(seed),
                ),
            )
        }

        // 3) İndirdiklerine Benzer
        downloadedSeed?.videoId?.let { seed ->
            if (used.add(seed)) {
                slots.add(SeedSlot("similar_downloaded", "İndirdiklerine Benzer", listOf(seed), listOf(seed)))
            }
        }

        // 4) Liste Havası: önce liste, sonra şarkı
        playlistRow?.let { row ->
            val songId = libraryDao.getRandomSongFromPlaylist(row.playlistId)
            if (songId != null && used.add(songId)) {
                slots.add(SeedSlot("playlist", "\"${row.playlistName}\" Havasında", listOf(songId), listOf(songId)))
            }
        }

        // 5) Sanatçı Mix'i: en çok dinlenen sanatçının en çok dinlenen parçası
        topArtists.shuffled().firstOrNull()?.let { artist ->
            libraryDao.getTopSongOfArtist(artist.artistBrowseId)?.let { songId ->
                if (used.add(songId)) {
                    slots.add(SeedSlot("artist_mix", "${artist.artist} Mix'i", listOf(songId), listOf(songId)))
                }
            }
        }

        // 6) Unuttuğun Favoriler: radyosuz, yerel raf
        if (forgotten.isNotEmpty()) {
            slots.add(
                SeedSlot(
                    id = "forgotten",
                    title = context?.getString(com.ysiken.music.R.string.shelf_forgotten_favorites) ?: "Unuttuğun Favoriler",
                    videoIds = emptyList(),
                    anchorVideoIds = forgotten.map { it.videoId },
                ),
            )
        }

        slots.forEach { slot -> slot.videoIds.forEach { id -> recordRecentSeed(id) } }
        return slots
    }

    /** Kütüphane boşken (soğuk başlangıç) veya tekil yenilemede trend akışı. */
    private suspend fun trendShelf(
        exclude: Set<String> = emptySet(),
        shuffle: Boolean = false,
    ): HomeShelf? = withContext(Dispatchers.IO) {
        // WP-09 (sınıf 1): trend rafı opsiyonel kalır; CE yutulup null raf dönülmez.
        val result = runCatching { innertube.browse("FEmusic_explore") }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrNull() ?: return@withContext null
        val detail = result as? com.ysiken.music.domain.model.BrowseResult.PlaylistDetail
            ?: return@withContext null
        val allCandidates = detail.songs
            .distinctBy { it.videoId }
            .filterNot { feedbackRepository.isBlacklisted(it.videoId, it.artist) }
        if (allCandidates.isEmpty()) return@withContext null
        val (fresh, seen) = allCandidates.partition { it.videoId !in exclude }
        val ordered = if (shuffle) {
            fresh.shuffled() + seen.shuffled()
        } else {
            fresh + seen
        }
        val songs = ordered.take(20)
        if (songs.isEmpty()) null else HomeShelf("trend", "Trend Müzikler", songs)
    }

    /** Kütüphane boşken (soğuk başlangıç) veya tekil yenilemede popüler hit parçalar akışı. */
    private suspend fun popularHitsShelf(
        exclude: Set<String> = emptySet(),
        shuffle: Boolean = false,
    ): HomeShelf? = withContext(Dispatchers.IO) {
        val result = runCatching { innertube.search("Hit Şarkılar") }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrNull()
        val allCandidates = result?.shelves?.flatMap { it.songs }.orEmpty()
            .filter { ShelfAssembler.hasUsableCover(it) }
            .distinctBy { it.videoId }
            .filterNot { feedbackRepository.isBlacklisted(it.videoId, it.artist) }
        if (allCandidates.isEmpty()) return@withContext null
        val (fresh, seen) = allCandidates.partition { it.videoId !in exclude }
        val ordered = if (shuffle) {
            fresh.shuffled() + seen.shuffled()
        } else {
            fresh + seen
        }
        val songs = ordered.take(20)
        if (songs.isEmpty()) null else HomeShelf("popular_hits", "Popüler Hit Parçalar", songs)
    }

    /** Kütüphane boşken (soğuk başlangıç) veya tekil yenilemede yeni çıkanlar ve keşifler akışı. */
    private suspend fun newReleasesShelf(
        exclude: Set<String> = emptySet(),
        shuffle: Boolean = false,
    ): HomeShelf? = withContext(Dispatchers.IO) {
        val result = runCatching { innertube.search("Yeni Çıkanlar") }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrNull()
        val allCandidates = result?.shelves?.flatMap { it.songs }.orEmpty()
            .filter { ShelfAssembler.hasUsableCover(it) }
            .distinctBy { it.videoId }
            .filterNot { feedbackRepository.isBlacklisted(it.videoId, it.artist) }
        if (allCandidates.isEmpty()) return@withContext null
        val (fresh, seen) = allCandidates.partition { it.videoId !in exclude }
        val ordered = if (shuffle) {
            fresh.shuffled() + seen.shuffled()
        } else {
            fresh + seen
        }
        val songs = ordered.take(20)
        if (songs.isEmpty()) null else HomeShelf("new_releases", "Yeni Çıkanlar & Keşifler", songs)
    }

    companion object {
        private const val TTL_MS = 3 * 60 * 60 * 1000L
        const val RADIO_CACHE_MAX_ENTRIES = 64
        const val ARTIST_TRACKS_CACHE_MAX_ENTRIES = 64
        private const val RADIO_CACHE_TTL_MS = 24 * 60 * 60 * 1000L
        private const val FORGOTTEN_MS = 90L * 24 * 60 * 60 * 1000
        private const val OFFLINE_FORGOTTEN_MS = 14L * 24 * 60 * 60 * 1000
        private const val MIN_SHELF = 4
        private const val MAX_RECENT_RECOMMENDED_IDS = 200
        private const val SNAPSHOT_FILE_NAME = "home_feed_snapshot.json"
        /** Uzak radyo/sanatçı istekleri için toplam gecikme bütçesi (ms). */
        private const val REMOTE_LATENCY_BUDGET_MS = 4_000L

        private const val FOLLOWED_ARTIST_QUOTA = 3
        private const val FOLLOWED_SHELF_SIZE = 10
        private const val ARTIST_TRACKS_TTL_MS = 12 * 60 * 60 * 1000L
    }
}

/**
 * Saf, deterministik raf montajı — test edilebilir.
 * Kural sırası: süre filtresi + negatif sinyal + kapak kontrolü (hasUsableCover)
 *   → çapa şarkılar (1. ve 3. pozisyon)
 *   → kütüphane/dedup
 *   → diversity shuffle (seeded) & artist interleaving (round-robin)
 *   → sanatçı limiti
 *   → keşif kotası (%20).
 */
object ShelfAssembler {

    fun hasUsableCover(song: Song): Boolean {
        if (song.thumbnail.isNotBlank()) return true
        return song.videoId.isNotBlank() && !song.videoId.startsWith("device-audio:")
    }

    internal fun interleaveByArtist(songs: List<Song>): List<Song> {
        if (songs.size <= 1) return songs
        val buckets = LinkedHashMap<String, MutableList<Song>>()
        for (s in songs) {
            val key = s.artist.ifBlank { s.videoId }
            buckets.getOrPut(key) { mutableListOf() }.add(s)
        }

        val result = mutableListOf<Song>()
        var lastArtist: String? = null

        while (buckets.isNotEmpty()) {
            val nextKey = buckets.keys.firstOrNull { it != lastArtist }
                ?: buckets.keys.first()

            val bucket = buckets.getValue(nextKey)
            val song = bucket.removeAt(0)
            result.add(song)
            lastArtist = if (song.artist.isNotBlank()) song.artist else null

            if (bucket.isEmpty()) {
                buckets.remove(nextKey)
            }
        }
        return result
    }

    fun assemble(
        slot: SeedSlot,
        radio: List<Song>,
        seen: MutableSet<String>,
        artistCount: MutableMap<String, Int>,
        shelfSize: Int = 10,
        artistCap: Int = 2,
        discoveryRatio: Float = 0.2f,
        allowAnchorCount: Int = 0,
        anchors: List<Song> = emptyList(),
        isExcluded: ((Song) -> Boolean)? = null,
        seed: Long? = null,
    ): HomeShelf? {
        // 1) Süre filtresi, kapak kontrolü (hasUsableCover) ve negatif sinyal kontrolü
        val candidates = radio.filter {
            (it.durationSec == 0L || it.durationSec in 30..900) &&
                hasUsableCover(it) &&
                (isExcluded == null || !isExcluded(it))
        }.map { song ->
            if (song.thumbnail.isBlank() && hasUsableCover(song)) {
                song.copy(thumbnail = "https://i.ytimg.com/vi/${song.videoId}/hqdefault.jpg")
            } else {
                song
            }
        }

        // 2) Kütüphane + önceki raflarda görülenler (kopya; yazma adımın sonunda)
        val fresh = candidates.filter { it.videoId !in seen }
            .distinctBy { it.videoId }

        // Çapa şarkılar: kullanıcının kütüphanesinden tanıdık referanslar (1. ve 3. pozisyonlara yerleşebilir)
        val usableAnchors = if (allowAnchorCount > 0) {
            anchors.filter {
                (it.durationSec == 0L || it.durationSec in 30..900) &&
                    hasUsableCover(it) &&
                    (isExcluded == null || !isExcluded(it))
            }.map { song ->
                if (song.thumbnail.isBlank() && hasUsableCover(song)) {
                    song.copy(thumbnail = "https://i.ytimg.com/vi/${song.videoId}/hqdefault.jpg")
                } else {
                    song
                }
            }.distinctBy { it.videoId }.take(allowAnchorCount)
        } else {
            emptyList()
        }

        if (fresh.isEmpty() && usableAnchors.isEmpty()) return null

        // Diversity shuffle (seeded) ve Artist Interleaving (round-robin)
        val freshCandidates = if (seed != null) {
            val rng = kotlin.random.Random(seed)
            val grouped = fresh.groupBy { it.artist }.entries.toList().shuffled(rng)
            val shuffledList = grouped.flatMap { (_, songs) -> songs.shuffled(rng) }
            interleaveByArtist(shuffledList)
        } else {
            interleaveByArtist(fresh)
        }

        // 3) %20 keşif kotası: familiarTarget tanıdık + sondan keşif
        val familiarTarget = (shelfSize * (1f - discoveryRatio)).toInt()
        val picked = mutableListOf<Song>()

        fun tryAdd(song: Song, forceConsecutive: Boolean = false): Boolean {
            if (picked.any { it.videoId == song.videoId }) return false
            if (!forceConsecutive && picked.isNotEmpty() && song.artist.isNotBlank() && picked.last().artist == song.artist) {
                return false
            }
            val c = artistCount.getOrDefault(song.artist, 0)
            if (c >= artistCap) return false
            artistCount[song.artist] = c + 1
            picked.add(song)
            return true
        }

        // 1. Çapa şarkı: 1. pozisyona (index 0) yerleşir
        val anchor1 = usableAnchors.getOrNull(0)
        if (anchor1 != null) {
            tryAdd(anchor1, forceConsecutive = true)
        }

        // Tanıdık parçalar ve 2. çapa (varsa 3. pozisyona - index 2)
        val anchor2 = usableAnchors.getOrNull(1)
        var freshIndex = 0
        while (freshIndex < freshCandidates.size && picked.size < familiarTarget) {
            if (anchor2 != null && picked.size == 2 && anchor2 !in picked) {
                tryAdd(anchor2, forceConsecutive = true)
            }
            tryAdd(freshCandidates[freshIndex])
            freshIndex++
        }

        // 2. çapa henüz eklenmediyse ve kontenjan varsa ekle
        if (anchor2 != null && picked.size < shelfSize && anchor2 !in picked) {
            tryAdd(anchor2, forceConsecutive = true)
        }

        // Keşif: radyo kuyruğunun uzak ucundan (%20)
        for (song in freshCandidates.asReversed()) {
            if (picked.size >= shelfSize) break
            if (song !in picked) tryAdd(song)
        }

        // Eksik kalırsa keşif kotasını doldurmadan tamamla
        for (song in freshCandidates) {
            if (picked.size >= shelfSize) break
            if (song !in picked) tryAdd(song)
        }

        // MIN_SHELF altına düşmemek için gerekirse ardışık kısıtını gevşeterek tamamla
        if (picked.size < MIN_SHELF) {
            for (song in freshCandidates) {
                if (picked.size >= shelfSize) break
                if (song !in picked) tryAdd(song, forceConsecutive = true)
            }
        }

        if (picked.size < MIN_SHELF) return null
        picked.forEach { seen.add(it.videoId) }
        return HomeShelf(id = slot.id, title = slot.title, songs = picked)
    }

    private const val MIN_SHELF = 4
}

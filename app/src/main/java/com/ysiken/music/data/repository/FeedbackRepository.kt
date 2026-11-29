package com.ysiken.music.data.repository

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FeedbackRepository private constructor(
    initialPrefs: SharedPreferences?,
    appContext: Context?,
    private val syncPersistence: Boolean,
    private val asyncPrefsProvider: (() -> SharedPreferences?)? = null,
) {
    internal constructor(
        prefs: SharedPreferences?,
        syncPersistence: Boolean = true,
        asyncPrefsProvider: (() -> SharedPreferences?)? = null,
    ) : this(
        initialPrefs = if (syncPersistence) prefs else null,
        appContext = null,
        syncPersistence = syncPersistence,
        asyncPrefsProvider = asyncPrefsProvider ?: if (syncPersistence) null else ({ prefs }),
    )

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        initialPrefs = null,
        appContext = context.applicationContext,
        syncPersistence = false,
        asyncPrefsProvider = null,
    )

    private val stateLock = Any()
    private val ioScope = CoroutineScope(Dispatchers.IO.limitedParallelism(1) + SupervisorJob())
    @Volatile
    private var prefs: SharedPreferences? = initialPrefs
    @Volatile
    private var isPrefsLoaded: Boolean = syncPersistence

    private val blacklistedVideoIds = ConcurrentHashMap.newKeySet<String>()
    private val blacklistedArtists = ConcurrentHashMap.newKeySet<String>()
    private val pendingRemovedSongs = HashSet<String>()
    private val pendingRemovedArtists = HashSet<String>()

    private val songSkips = ConcurrentHashMap<String, Int>()
    private val songPlays = ConcurrentHashMap<String, Int>()
    private val artistSkips = ConcurrentHashMap<String, Int>()
    private val artistPlays = ConcurrentHashMap<String, Int>()

    private val _blacklistedSongIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    val blacklistedSongIdsFlow: StateFlow<Set<String>> = _blacklistedSongIdsFlow.asStateFlow()

    private val _blacklistedArtistsFlow = MutableStateFlow<Set<String>>(emptySet())
    val blacklistedArtistsFlow: StateFlow<Set<String>> = _blacklistedArtistsFlow.asStateFlow()

    init {
        if (syncPersistence) {
            initialPrefs?.let { loadFromPrefs(it) }
            isPrefsLoaded = true
        } else {
            ioScope.launch {
                val loadedPrefs = asyncPrefsProvider?.invoke()
                    ?: appContext?.let { getPrefs(it) }
                prefs = loadedPrefs
                if (loadedPrefs != null) {
                    loadFromPrefs(loadedPrefs)
                } else {
                    synchronized(stateLock) {
                        pendingRemovedSongs.clear()
                        pendingRemovedArtists.clear()
                        isPrefsLoaded = true
                    }
                }
            }
        }
    }

    private fun loadFromPrefs(p: SharedPreferences) {
        val loadedVideos = p.getStringSet(KEY_BLACKLISTED_VIDEOS, emptySet())?.toSet().orEmpty()
        val loadedArtists = p.getStringSet(KEY_BLACKLISTED_ARTISTS, emptySet())?.toSet().orEmpty()
        val loadedSongSkips = HashMap<String, Int>()
        val loadedSongPlays = HashMap<String, Int>()
        val loadedArtistSkips = HashMap<String, Int>()
        val loadedArtistPlays = HashMap<String, Int>()
        loadCounts(p, KEY_SONG_SKIPS, loadedSongSkips)
        loadCounts(p, KEY_SONG_PLAYS, loadedSongPlays)
        loadCounts(p, KEY_ARTIST_SKIPS, loadedArtistSkips)
        loadCounts(p, KEY_ARTIST_PLAYS, loadedArtistPlays)

        synchronized(stateLock) {
            blacklistedVideoIds.addAll(loadedVideos.filterNot { it in pendingRemovedSongs })
            blacklistedVideoIds.removeAll(pendingRemovedSongs)
            pendingRemovedSongs.clear()

            blacklistedArtists.addAll(loadedArtists.filterNot { it in pendingRemovedArtists })
            blacklistedArtists.removeAll(pendingRemovedArtists)
            pendingRemovedArtists.clear()

            isPrefsLoaded = true
            _blacklistedSongIdsFlow.value = blacklistedVideoIds.toSet()
            _blacklistedArtistsFlow.value = blacklistedArtists.toSet()

            loadedSongSkips.forEach { (k, v) -> songSkips.merge(k, v, Int::plus) }
            loadedSongPlays.forEach { (k, v) -> songPlays.merge(k, v, Int::plus) }
            loadedArtistSkips.forEach { (k, v) -> artistSkips.merge(k, v, Int::plus) }
            loadedArtistPlays.forEach { (k, v) -> artistPlays.merge(k, v, Int::plus) }
        }
    }

    private fun loadCounts(p: SharedPreferences, prefKey: String, targetMap: MutableMap<String, Int>) {
        val raw = p.getString(prefKey, null) ?: return
        val isEncoded = raw.startsWith(ENCODED_COUNTS_PREFIX)
        val entries = if (isEncoded) raw.removePrefix(ENCODED_COUNTS_PREFIX) else raw
        entries.split(";").forEach { entry ->
            val separator = entry.lastIndexOf('=')
            if (separator > 0 && separator < entry.lastIndex) {
                val storedKey = entry.substring(0, separator)
                val key = if (isEncoded) {
                    runCatching {
                        String(Base64.decode(storedKey, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP), Charsets.UTF_8)
                    }.getOrNull()
                } else {
                    storedKey
                }
                val count = entry.substring(separator + 1).toIntOrNull()
                if (key != null && count != null) targetMap[key] = count
            }
        }
    }

    private fun serializeCounts(entries: List<Map.Entry<String, Int>>): String =
        ENCODED_COUNTS_PREFIX + entries
            .sortedByDescending { it.value }
            .take(200)
            .joinToString(";") {
                "${Base64.encodeToString(it.key.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)}=${it.value}"
            }

    private fun pruneMapSymmetric(
        skips: ConcurrentHashMap<String, Int>,
        plays: ConcurrentHashMap<String, Int>,
        maxEntries: Int = 200,
        threshold: Int = 300,
    ) {
        val allKeys = (skips.keys + plays.keys).toSet()
        if (allKeys.size <= threshold) return
        val ranked = allKeys.sortedByDescending { key ->
            (skips[key] ?: 0) + (plays[key] ?: 0)
        }
        val allowed = ranked.take(maxEntries).toSet()
        skips.keys.retainAll(allowed)
        plays.keys.retainAll(allowed)
    }

    private fun persistAsync(block: (SharedPreferences.Editor) -> Unit) {
        if (syncPersistence) {
            val p = prefs ?: return
            p.edit().apply(block).apply()
        } else {
            ioScope.launch {
                val p = prefs ?: return@launch
                runCatching { p.edit().apply(block).apply() }
            }
        }
    }

    private fun saveCountsBatch(
        first: Pair<String, List<Map.Entry<String, Int>>>?,
        second: Pair<String, List<Map.Entry<String, Int>>>? = null,
    ) {
        if (first == null && second == null) return
        if (syncPersistence) {
            val p = prefs ?: return
            val editor = p.edit()
            if (first != null) editor.putString(first.first, serializeCounts(first.second))
            if (second != null) editor.putString(second.first, serializeCounts(second.second))
            editor.apply()
        } else {
            ioScope.launch {
                val p = prefs ?: return@launch
                runCatching {
                    val editor = p.edit()
                    if (first != null) editor.putString(first.first, serializeCounts(first.second))
                    if (second != null) editor.putString(second.first, serializeCounts(second.second))
                    editor.apply()
                }
            }
        }
    }

    // --- Kara Liste İşlemleri ---

    fun blacklistSong(videoId: String) {
        if (videoId.isBlank()) return
        val snapshot = synchronized(stateLock) {
            pendingRemovedSongs.remove(videoId)
            blacklistedVideoIds.add(videoId)
            val setCopy = blacklistedVideoIds.toSet()
            _blacklistedSongIdsFlow.value = setCopy
            setCopy
        }
        persistAsync { it.putStringSet(KEY_BLACKLISTED_VIDEOS, synchronized(stateLock) { blacklistedVideoIds.toSet() }) }
        runCatching { android.util.Log.i("FeedbackRepository", "Şarkı kara listeye eklendi: $videoId") }
    }

    fun unblacklistSong(videoId: String) {
        val snapshot = synchronized(stateLock) {
            if (!isPrefsLoaded) pendingRemovedSongs.add(videoId)
            if (!blacklistedVideoIds.remove(videoId) && isPrefsLoaded) return
            val setCopy = blacklistedVideoIds.toSet()
            _blacklistedSongIdsFlow.value = setCopy
            setCopy
        }
        persistAsync { it.putStringSet(KEY_BLACKLISTED_VIDEOS, synchronized(stateLock) { blacklistedVideoIds.toSet() }) }
        runCatching { android.util.Log.i("FeedbackRepository", "Şarkı kara listeden çıkarıldı: $videoId") }
    }

    fun blacklistArtist(artist: String) {
        val clean = artist.trim()
        if (clean.isBlank()) return
        val snapshot = synchronized(stateLock) {
            pendingRemovedArtists.remove(clean)
            blacklistedArtists.add(clean)
            val setCopy = blacklistedArtists.toSet()
            _blacklistedArtistsFlow.value = setCopy
            setCopy
        }
        persistAsync { it.putStringSet(KEY_BLACKLISTED_ARTISTS, synchronized(stateLock) { blacklistedArtists.toSet() }) }
        runCatching { android.util.Log.i("FeedbackRepository", "Sanatçı kara listeye eklendi: $clean") }
    }

    fun unblacklistArtist(artist: String) {
        val clean = artist.trim()
        val snapshot = synchronized(stateLock) {
            if (!isPrefsLoaded) pendingRemovedArtists.add(clean)
            if (!blacklistedArtists.remove(clean) && isPrefsLoaded) return
            val setCopy = blacklistedArtists.toSet()
            _blacklistedArtistsFlow.value = setCopy
            setCopy
        }
        persistAsync { it.putStringSet(KEY_BLACKLISTED_ARTISTS, synchronized(stateLock) { blacklistedArtists.toSet() }) }
        runCatching { android.util.Log.i("FeedbackRepository", "Sanatçı kara listeden çıkarıldı: $clean") }
    }

    fun isSongBlacklisted(videoId: String): Boolean =
        videoId.isNotBlank() && blacklistedVideoIds.contains(videoId)

    fun isArtistBlacklisted(artist: String): Boolean =
        artist.isNotBlank() && blacklistedArtists.contains(artist.trim())

    fun isBlacklisted(videoId: String, artist: String): Boolean =
        isSongBlacklisted(videoId) || isArtistBlacklisted(artist)

    // --- Atlama (Skip) ve Ceza Mantığı ---

    fun recordSkip(videoId: String, artist: String) {
        val hasSong = videoId.isNotBlank()
        val cleanArtist = artist.trim()
        val hasArtist = cleanArtist.isNotBlank()
        if (!hasSong && !hasArtist) return

        val (songSnapshot, artistSnapshot) = synchronized(stateLock) {
            if (hasSong) {
                songSkips.merge(videoId, 1, Int::plus)
            }
            if (hasArtist) {
                artistSkips.merge(cleanArtist, 1, Int::plus)
            }
            if (songSkips.size > 300 || songPlays.size > 300) {
                pruneMapSymmetric(songSkips, songPlays)
            }
            if (artistSkips.size > 300 || artistPlays.size > 300) {
                pruneMapSymmetric(artistSkips, artistPlays)
            }
            (if (hasSong) songSkips.entries.map { java.util.AbstractMap.SimpleImmutableEntry(it.key, it.value) } else null) to
                (if (hasArtist) artistSkips.entries.map { java.util.AbstractMap.SimpleImmutableEntry(it.key, it.value) } else null)
        }
        saveCountsBatch(
            songSnapshot?.let { KEY_SONG_SKIPS to it },
            artistSnapshot?.let { KEY_ARTIST_SKIPS to it },
        )
        runCatching { android.util.Log.i("FeedbackRepository", "Atlama kaydedildi (<20s): $videoId ($artist)") }
    }

    fun recordPlay(videoId: String, artist: String) {
        val hasSong = videoId.isNotBlank()
        val cleanArtist = artist.trim()
        val hasArtist = cleanArtist.isNotBlank()
        if (!hasSong && !hasArtist) return

        val (songSnapshot, artistSnapshot) = synchronized(stateLock) {
            if (hasSong) {
                songPlays.merge(videoId, 1, Int::plus)
            }
            if (hasArtist) {
                artistPlays.merge(cleanArtist, 1, Int::plus)
            }
            if (songSkips.size > 300 || songPlays.size > 300) {
                pruneMapSymmetric(songSkips, songPlays)
            }
            if (artistSkips.size > 300 || artistPlays.size > 300) {
                pruneMapSymmetric(artistSkips, artistPlays)
            }
            (if (hasSong) songPlays.entries.map { java.util.AbstractMap.SimpleImmutableEntry(it.key, it.value) } else null) to
                (if (hasArtist) artistPlays.entries.map { java.util.AbstractMap.SimpleImmutableEntry(it.key, it.value) } else null)
        }
        saveCountsBatch(
            songSnapshot?.let { KEY_SONG_PLAYS to it },
            artistSnapshot?.let { KEY_ARTIST_PLAYS to it },
        )
    }

    /**
     * Şarkı veya sanatçının atlama oranı %60 ve üzerindeyse (en az 2 skip şarkı veya 4 skip sanatçı)
     * öneri motoru ve radyodan filtrelenir.
     */
    fun isHighSkipRatio(videoId: String, artist: String): Boolean {
        // Şarkı bazlı kontrol
        val sSkips = songSkips.getOrDefault(videoId, 0)
        val sPlays = songPlays.getOrDefault(videoId, 0)
        val sTotal = sSkips + sPlays
        if (sSkips >= 2 && (sSkips.toFloat() / sTotal) >= 0.60f) {
            return true
        }

        // Sanatçı bazlı kontrol
        val cleanArtist = artist.trim()
        if (cleanArtist.isNotBlank()) {
            val aSkips = artistSkips.getOrDefault(cleanArtist, 0)
            val aPlays = artistPlays.getOrDefault(cleanArtist, 0)
            val aTotal = aSkips + aPlays
            if (aSkips >= 4 && (aSkips.toFloat() / aTotal) >= 0.60f) {
                return true
            }
        }

        return false
    }

    companion object {
        private const val KEY_BLACKLISTED_VIDEOS = "blacklisted_video_ids"
        private const val KEY_BLACKLISTED_ARTISTS = "blacklisted_artists"
        private const val KEY_SONG_SKIPS = "song_skips"
        private const val KEY_SONG_PLAYS = "song_plays"
        private const val KEY_ARTIST_SKIPS = "artist_skips"
        private const val KEY_ARTIST_PLAYS = "artist_plays"
        private const val ENCODED_COUNTS_PREFIX = "v2:"

        private fun getPrefs(context: Context): SharedPreferences? = try {
            context.getSharedPreferences("ysiken_feedback", Context.MODE_PRIVATE)
        } catch (_: Throwable) {
            null
        }

        fun forTesting(prefs: SharedPreferences? = null): FeedbackRepository =
            FeedbackRepository(prefs)
    }
}

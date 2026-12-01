// FIX-4/3: Snapshot IO optimizasyonu ve ayrik pozisyon saklama
package com.ysiken.music.data.player

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists the player queue + position so playback survives process death:
 * onPlaybackResumption rebuilds the whole queue at the saved index/position.
 * SharedPreferences + JSON keeps this dependency-free (same pattern as AppSettings).
 */
@Singleton
class PlaybackPersistence @Inject constructor(
    @ApplicationContext context: Context,
) {
    @Serializable
    data class PersistedTrack(
        val videoId: String,
        val title: String,
        val artist: String,
        val durationSec: Long,
        val thumbnail: String,
        val source: String = "user",
    )

    @Serializable
    data class PersistedPlayback(
        val tracks: List<PersistedTrack>,
        val index: Int,
        val positionMs: Long,
        val savedAt: Long,
    )

    private val prefs = context.getSharedPreferences("ysiken_playback", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val stateLock = Any()

    @Volatile
    private var clearedInMemory = false
    @Volatile
    private var clearedAtSaveSeq = 0L

    fun save(snapshot: PersistedPlayback) {
        val encoded = runCatching {
            json.encodeToString(PersistedPlayback.serializer(), snapshot)
        }.getOrNull() ?: return
        synchronized(stateLock) {
            globalSaveSeq.incrementAndGet()
            clearedInMemory = false
            runCatching {
                prefs.edit()
                    .putString(KEY_QUEUE, encoded)
                    .putInt(KEY_INDEX, snapshot.index)
                    .putLong(KEY_POSITION, snapshot.positionMs)
                    .apply()
            }
        }
    }

    fun savePosition(index: Int, positionMs: Long) {
        synchronized(stateLock) {
            if (clearedInMemory && clearedAtSaveSeq == globalSaveSeq.get()) return
            clearedInMemory = false
            runCatching {
                prefs.edit()
                    .putInt(KEY_INDEX, index)
                    .putLong(KEY_POSITION, positionMs)
                    .apply()
            }
        }
    }

    fun hasPersistedSession(): Boolean {
        if (clearedInMemory) {
            if (clearedAtSaveSeq == globalSaveSeq.get()) return false
            synchronized(stateLock) {
                if (clearedAtSaveSeq == globalSaveSeq.get()) return false
                clearedInMemory = false
            }
        }
        return !prefs.getString(KEY_QUEUE, null).isNullOrEmpty()
    }

    fun load(): PersistedPlayback? {
        if (clearedInMemory) {
            if (clearedAtSaveSeq == globalSaveSeq.get()) return null
            synchronized(stateLock) {
                if (clearedAtSaveSeq == globalSaveSeq.get()) return null
                clearedInMemory = false
            }
        }
        return prefs.getString(KEY_QUEUE, null)?.let { raw ->
            runCatching {
                val base = json.decodeFromString(PersistedPlayback.serializer(), raw)
                val overrideIndex = prefs.getInt(KEY_INDEX, -1)
                val overridePos = prefs.getLong(KEY_POSITION, -1L)
                if (overrideIndex >= 0 && overridePos >= 0 && overrideIndex < base.tracks.size) {
                    base.copy(index = overrideIndex, positionMs = overridePos)
                } else {
                    base
                }
            }.getOrNull()
        }
    }

    fun clear() {
        synchronized(stateLock) {
            clearedAtSaveSeq = globalSaveSeq.get()
            clearedInMemory = true
            runCatching {
                prefs.edit()
                    .remove(KEY_QUEUE)
                    .remove(KEY_INDEX)
                    .remove(KEY_POSITION)
                    .apply()
            }
        }
    }

    private companion object {
        const val KEY_QUEUE = "queue_snapshot"
        const val KEY_INDEX = "queue_index"
        const val KEY_POSITION = "queue_position"
        val globalSaveSeq = AtomicLong(0L)
    }
}

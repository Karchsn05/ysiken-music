package com.ysiken.music.data.player

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * REV11 Görev A — YTM dinlenme sayısı için SÜREÇ-YENİDEN-Başlamada KALAN cache.
 * Tek anahtar altında JSON map videoId→(count, updatedAt) tutar; 500 girişi aşınca
 * updatedAt'i en eski olanlar düşülür (LRU). DataStore bağımlılığı projede YOK —
 * PlaybackPersistence ile AYNI SharedPreferences + kotlinx.serialization kalıbı
 * kullanıldı (yeni bağımlılık eklenmez, Room şemasına dokunulmaz).
 * Yalnız count>0 cache'lenir: 0 = "bilinmiyor" demektir, sonraki görümde yeniden denenir.
 */
@Singleton
class ViewCountCache @Inject constructor(
    @ApplicationContext context: Context,
) {
    @Serializable
    data class Entry(val count: Long, val updatedAt: Long)

    private val appContext = context.applicationContext
    @Volatile
    private var prefs: android.content.SharedPreferences? = null
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    // Süreç içi ayna; init'te IO thread üzerinden diskteki tek-anahtar JSON'dan doldurulur.
    private var cache: HashMap<String, Entry> = HashMap()

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
    private var persistJob: kotlinx.coroutines.Job? = null
    @Volatile private var isDirty = false

    init {
        scope.launch {
            runCatching {
                val sp = appContext.getSharedPreferences("ysiken_viewcounts", Context.MODE_PRIVATE)
                prefs = sp
                sp.getString(KEY_COUNTS, null)?.let { raw ->
                    val decoded = json.decodeFromString<Map<String, Entry>>(raw)
                    synchronized(lock) {
                        for ((k, v) in decoded) {
                            cache.putIfAbsent(k, v)
                        }
                    }
                }
            }
        }
    }

    /** Cache'li sayı; bilinmiyorsa null ( çağrı noktası istek atmaya karar verir). */
    fun get(videoId: String): Long? = synchronized(lock) {
        cache[videoId]?.takeIf { it.count > 0 }?.count
    }

    fun put(videoId: String, count: Long) {
        if (count <= 0 || videoId.isBlank()) return
        synchronized(lock) {
            val existing = cache[videoId]
            if (existing != null && existing.count == count) return
            cache[videoId] = Entry(count, System.currentTimeMillis())
            if (cache.size > CAP) {
                cache.entries
                    .sortedBy { it.value.updatedAt }
                    .take(cache.size - CAP)
                    .forEach { cache.remove(it.key) }
            }
            isDirty = true
        }
        schedulePersist()
    }

    private fun schedulePersist() {
        synchronized(lock) {
            if (persistJob?.isActive == true) return
            persistJob = scope.launch {
                kotlinx.coroutines.delay(2000)
                val snapshot = synchronized(lock) {
                    if (!isDirty) return@launch
                    isDirty = false
                    HashMap(cache)
                }
                runCatching {
                    val sp = prefs ?: appContext.getSharedPreferences("ysiken_viewcounts", Context.MODE_PRIVATE).also {
                        prefs = it
                    }
                    sp.edit()
                        .putString(KEY_COUNTS, json.encodeToString(snapshot))
                        .apply()
                }
            }
        }
    }

    private companion object {
        const val KEY_COUNTS = "view_counts"
        const val CAP = 500
    }
}

package com.ysiken.music.core.network.potoken

/**
 * Sınırlı PoToken önbelleği: LRU tahliyesi + TTL.
 *
 * Tüm erişim synchronized; en eski (en az yakın zamanda erişilen) girdi
 * `maxEntries` (en az 1) sınırını aşınca düşürülür. TTL'i dolan girdi
 * [get] sırasında düşürülür ve null döner.
 */
internal class BoundedPoTokenCache(
    maxEntries: Int = 64,
    private val ttlMs: Long = 6 * 60 * 60 * 1000L,
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    private val limit: Int = maxEntries.coerceAtLeast(1)

    private data class Entry(val token: String, val storedAtMs: Long)

    private val lock = Any()

    private val entries = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>): Boolean =
            size > limit
    }

    fun get(key: String): String? = synchronized(lock) {
        val entry = entries[key] ?: return@synchronized null
        if (isExpired(entry, now())) {
            entries.remove(key)
            null
        } else {
            entry.token
        }
    }

    fun put(key: String, token: String) {
        synchronized(lock) {
            entries[key] = Entry(token, now())
        }
    }

    fun size(): Int = synchronized(lock) {
        purgeExpired(now())
        entries.size
    }

    private fun isExpired(entry: Entry, currentMs: Long): Boolean =
        currentMs - entry.storedAtMs >= ttlMs

    private fun purgeExpired(currentMs: Long) {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            if (isExpired(iterator.next().value, currentMs)) iterator.remove()
        }
    }
}

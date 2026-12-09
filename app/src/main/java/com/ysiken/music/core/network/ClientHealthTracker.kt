package com.ysiken.music.core.network

/**
 * İstemci hatasının türü.
 *
 * [RED], playability reddini (HTTP yanıtı geldi ancak içerik oynatılabilir
 * bulunmadı); [TRANSPORT], yanıt alınamamasına yol açan taşıma hatasını
 * temsil eder. Tür, soğuma süresinin tabanını ve tavanını belirler.
 */
internal enum class ClientFailureKind {
    RED,
    TRANSPORT,
}

/**
 * İstemci başına sağlık puanı ve üstel soğuma takibi.
 *
 * Her istemci için 0..100 aralığında bir puan ve ardışık hata/başarı
 * serileri tutulur. Puan başlangıçta [INITIAL_SCORE]'dir; başarı +10,
 * hata -25 değiştirir. Hata soğuması `taban × 2^(ardışık hata − 1)` ile
 * hesaplanır ve türe göre tavanlanır: RED için taban 120 sn / tavan 10 dk,
 * TRANSPORT için taban 600 sn / tavan 30 dk. Başarı soğumayı temizler ve
 * ardışık hata sayacını sıfırlar.
 *
 * Tüm erişim tek bir kilit üzerinden `synchronized` yapılır; harita
 * [MAX_TRACKED_CLIENTS] ile sınırlıdır ve yeni istemci eklenirken en eski
 * `lastSeenMs` değerine sahip kayıt tahliye edilir.
 */
internal class ClientHealthTracker(
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    private data class ClientHealth(
        var score: Int = INITIAL_SCORE,
        var consecutiveFailures: Int = 0,
        var successStreak: Int = 0,
        var cooldownUntilMs: Long = 0L,
        var lastSeenMs: Long = 0L,
    )

    private val lock = Any()
    private val entries = LinkedHashMap<String, ClientHealth>()

    /** Başarıyı kaydeder: seri artar, ardışık hatalar sıfırlanır, puan +10 (tavan 100), soğuma temizlenir. */
    fun recordSuccess(client: ClientContext) = recordSuccess(client.clientName)

    fun recordSuccess(clientName: String) {
        synchronized(lock) {
            val currentNow = now()
            val entry = entryForLocked(clientName, currentNow)
            entry.successStreak += 1
            entry.consecutiveFailures = 0
            entry.score = (entry.score + SUCCESS_SCORE_DELTA).coerceAtMost(MAX_SCORE)
            entry.cooldownUntilMs = 0L
        }
    }

    /** Hatayı kaydeder: puan -25 (taban 0), üstel ve tavanlı soğuma uygulanır. */
    fun recordFailure(client: ClientContext, kind: ClientFailureKind) =
        recordFailure(client.clientName, kind)

    fun recordFailure(clientName: String, kind: ClientFailureKind) {
        synchronized(lock) {
            val currentNow = now()
            val entry = entryForLocked(clientName, currentNow)
            entry.consecutiveFailures += 1
            entry.successStreak = 0
            entry.score = (entry.score - FAILURE_SCORE_DELTA).coerceAtLeast(MIN_SCORE)
            entry.cooldownUntilMs = currentNow + cooldownFor(kind, entry.consecutiveFailures)
        }
    }

    fun isCooling(client: ClientContext): Boolean = isCooling(client.clientName)

    fun isCooling(clientName: String): Boolean {
        synchronized(lock) {
            val entry = entries[clientName] ?: return false
            return entry.cooldownUntilMs > now()
        }
    }

    fun remainingMs(client: ClientContext): Long = remainingMs(client.clientName)

    fun remainingMs(clientName: String): Long {
        synchronized(lock) {
            val entry = entries[clientName] ?: return 0L
            return (entry.cooldownUntilMs - now()).coerceAtLeast(0L)
        }
    }

    fun scoreOf(client: ClientContext): Int = scoreOf(client.clientName)

    fun scoreOf(clientName: String): Int {
        synchronized(lock) {
            return entries[clientName]?.score ?: INITIAL_SCORE
        }
    }

    fun consecutiveFailuresOf(client: ClientContext): Int =
        consecutiveFailuresOf(client.clientName)

    fun consecutiveFailuresOf(clientName: String): Int {
        synchronized(lock) {
            return entries[clientName]?.consecutiveFailures ?: 0
        }
    }

    fun successStreakOf(client: ClientContext): Int = successStreakOf(client.clientName)

    fun successStreakOf(clientName: String): Int {
        synchronized(lock) {
            return entries[clientName]?.successStreak ?: 0
        }
    }

    /**
     * İstemcileri sıralar.
     *
     * Tek bir `currentNow` anlık değeri kullanılır: soğumayanlar önce gelir
     * ve aralarında puan azalan sırada dizilir (eşitlikte orijinal sıra
     * korunur); soğuyanlar sonda, kendi göreli sıralarıyla yer alır.
     */
    fun ordered(clients: List<ClientContext>): List<ClientContext> {
        synchronized(lock) {
            val currentNow = now()

            fun isCoolingAtSnapshot(client: ClientContext): Boolean {
                val entry = entries[client.clientName] ?: return false
                return entry.cooldownUntilMs > currentNow
            }

            fun scoreAtSnapshot(client: ClientContext): Int =
                entries[client.clientName]?.score ?: INITIAL_SCORE

            val active = mutableListOf<ClientContext>()
            val cooling = mutableListOf<ClientContext>()
            for (client in clients) {
                if (isCoolingAtSnapshot(client)) cooling += client else active += client
            }

            val sortedActive = active.withIndex()
                .sortedWith(
                    compareByDescending<IndexedValue<ClientContext>> { scoreAtSnapshot(it.value) }
                        .thenBy { it.index }
                )
                .map { it.value }

            return sortedActive + cooling
        }
    }

    /** Puanların kopyasını döndürür (test/gözlem için); iç harita paylaşılmaz. */
    fun snapshot(): Map<String, Int> {
        synchronized(lock) {
            return entries.mapValues { (_, entry) -> entry.score }
        }
    }

    private fun cooldownFor(kind: ClientFailureKind, consecutiveFailures: Int): Long {
        val (baseMs, maxMs) = when (kind) {
            ClientFailureKind.RED -> RED_BASE_COOLDOWN_MS to RED_MAX_COOLDOWN_MS
            ClientFailureKind.TRANSPORT -> TRANSPORT_BASE_COOLDOWN_MS to TRANSPORT_MAX_COOLDOWN_MS
        }
        var cooldownMs = baseMs
        repeat((consecutiveFailures - 1).coerceAtLeast(0)) {
            if (cooldownMs >= maxMs) return maxMs
            cooldownMs = minOf(maxMs, cooldownMs * 2)
        }
        return cooldownMs
    }

    private fun entryForLocked(clientName: String, currentNow: Long): ClientHealth {
        val existing = entries[clientName]
        if (existing != null) {
            existing.lastSeenMs = currentNow
            return existing
        }
        while (entries.size >= MAX_TRACKED_CLIENTS) {
            val oldestKey = entries.minByOrNull { it.value.lastSeenMs }?.key ?: break
            entries.remove(oldestKey)
        }
        val created = ClientHealth(lastSeenMs = currentNow)
        entries[clientName] = created
        return created
    }

    companion object {
        /** İzlenen istemci sayısı üst sınırı; aşımında en eski `lastSeenMs` tahliye edilir. */
        const val MAX_TRACKED_CLIENTS = 32

        const val INITIAL_SCORE = 50
        const val MIN_SCORE = 0
        const val MAX_SCORE = 100

        const val SUCCESS_SCORE_DELTA = 10
        const val FAILURE_SCORE_DELTA = 25

        /** RED tabanı: `Innertube.RED_COOLDOWN_MS` (120 sn) ile aynı değer. */
        const val RED_BASE_COOLDOWN_MS = 120_000L
        const val RED_MAX_COOLDOWN_MS = 600_000L

        /** TRANSPORT tabanı: `Innertube.TRANSPORT_COOLDOWN_MS` (600 sn) ile aynı değer. */
        const val TRANSPORT_BASE_COOLDOWN_MS = 600_000L
        const val TRANSPORT_MAX_COOLDOWN_MS = 1_800_000L
    }
}

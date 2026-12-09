package com.ysiken.music.core.common

/** Saf (Android'siz) söz senkron motoru: pozisyon→satır eşlemesi tek yerde. */
object LyricsSyncController {
    /** Varsayılan senkron ofseti (servisler ve UI aynı değeri kullanır). */
    const val DEFAULT_OFFSET_MS: Long = 250L

    /** positionMs'e göre aktif satır indeksi (ikili arama; satır yoksa -1). */
    fun lineIndexAt(lineTimesMs: List<Long>, positionMs: Long): Int {
        if (lineTimesMs.isEmpty()) return -1
        var lo = 0
        var hi = lineTimesMs.lastIndex
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (lineTimesMs[mid] <= positionMs) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }

    /** Etkin pozisyon = pozisyon + kullanıcı ofseti + ileri bakış (lookahead). */
    fun effectivePosition(positionMs: Long, offsetMs: Long, lookaheadMs: Long = 0L): Long {
        return positionMs + offsetMs + lookaheadMs
    }

    /** Tik tabanlı ekstrapolasyon: son bilinen pozisyon + aradan geçen süre. */
    fun extrapolate(basePositionMs: Long, baseAtUptimeMs: Long, nowUptimeMs: Long): Long {
        val elapsedMs = maxOf(0L, nowUptimeMs - baseAtUptimeMs)
        return basePositionMs + elapsedMs
    }

    /** Aktif satırdan sonraki satıra kalan süre; sonraki satır yoksa null. */
    fun nextLineRemainingMs(lineTimesMs: List<Long>, activeIndex: Int, effectivePositionMs: Long): Long? {
        val nextIndex = if (activeIndex < 0) 0 else activeIndex + 1
        if (nextIndex !in lineTimesMs.indices) return null
        return lineTimesMs[nextIndex] - effectivePositionMs
    }

    /** Akıllı uyku süresi: min(capMs, kalan-8ms) ama en az minMs (kalan<=0 ise minMs). */
    fun idleDelayMs(remainingMs: Long, capMs: Long = 100L, minMs: Long = 8L): Long {
        if (remainingMs <= 0L) return minMs
        return minOf(capMs, remainingMs - 8L).coerceAtLeast(minMs)
    }
}

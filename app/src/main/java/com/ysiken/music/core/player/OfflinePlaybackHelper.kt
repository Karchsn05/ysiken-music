package com.ysiken.music.core.player

import androidx.media3.common.Player
import com.ysiken.music.domain.model.Song

object OfflinePlaybackHelper {

    data class FilteredOfflineQueue(
        val songs: List<Song>,
        val startIndex: Int,
        val totalOriginalCount: Int,
        val filteredOutCount: Int,
    )

    fun findNextPlayableOfflineIndex(
        currentIndex: Int,
        mediaItemCount: Int,
        repeatMode: Int,
        isPlayableOffline: (String) -> Boolean,
        getMediaIdAt: (Int) -> String,
        forward: Boolean = true,
    ): Int? {
        if (mediaItemCount <= 0) return null

        if (forward) {
            val start = (currentIndex + 1).coerceAtLeast(0)
            for (i in start until mediaItemCount) {
                val id = getMediaIdAt(i)
                if (isPlayableOffline(id)) {
                    return i
                }
            }

            if (repeatMode == Player.REPEAT_MODE_ALL) {
                for (i in 0 until currentIndex.coerceIn(0, mediaItemCount)) {
                    val id = getMediaIdAt(i)
                    if (isPlayableOffline(id)) {
                        return i
                    }
                }
            }
        } else {
            val start = (currentIndex - 1).coerceAtMost(mediaItemCount - 1)
            for (i in start downTo 0) {
                val id = getMediaIdAt(i)
                if (isPlayableOffline(id)) {
                    return i
                }
            }

            if (repeatMode == Player.REPEAT_MODE_ALL) {
                val wrapEnd = (currentIndex + 1).coerceAtLeast(0)
                for (i in (mediaItemCount - 1) downTo wrapEnd) {
                    val id = getMediaIdAt(i)
                    if (isPlayableOffline(id)) {
                        return i
                    }
                }
            }
        }

        return null
    }

    /**
     * P1 (perf-audit) — [filterPlayableQueue] çağrısından önce videoId→yerel
     * ses URI'si haritasını TEK geçişte kurar (O(N)). Önceki çağrı yeri her
     * parça için `songs.firstOrNull { it.videoId == id }` taraması yapıyordu
     * (O(N²) ana iş parçacığı maliyeti).
     *
     * Aynı videoId birden çok kez geçerse İLK kaydın değeri korunur — eski
     * `firstOrNull` semantiği birebir aynıdır.
     */
    fun localAudioUriByVideoId(songs: List<Song>): Map<String, String?> {
        val localAudioUris = HashMap<String, String?>(songs.size)
        for (song in songs) {
            if (!localAudioUris.containsKey(song.videoId)) {
                localAudioUris[song.videoId] = song.localAudioUri
            }
        }
        return localAudioUris
    }

    /**
     * D.15 — Çevrimdışı kuyruk başlatılırken yalnızca çalınabilir (indirilmiş veya tam-cache)
     * parçaları süzer ve kullanıcının tıkladığı [startIndex] (veya sonrasındaki ilk çalınabilir
     * parça) yeni listede hangi indekse denk geliyorsa onu [FilteredOfflineQueue.startIndex] olarak döner.
     */
    fun filterPlayableQueue(
        songs: List<Song>,
        startIndex: Int,
        isPlayableOffline: (String) -> Boolean,
    ): FilteredOfflineQueue {
        if (songs.isEmpty()) {
            return FilteredOfflineQueue(
                songs = emptyList(),
                startIndex = 0,
                totalOriginalCount = 0,
                filteredOutCount = 0,
            )
        }
        val safeStart = startIndex.coerceIn(0, songs.lastIndex)
        val playable = ArrayList<Song>(songs.size)
        var mappedStartIndex = -1

        for ((index, song) in songs.withIndex()) {
            if (isPlayableOffline(song.videoId)) {
                playable.add(song)
                if (mappedStartIndex < 0 && index >= safeStart) {
                    mappedStartIndex = playable.lastIndex
                }
            }
        }

        val finalStart = if (mappedStartIndex >= 0) mappedStartIndex else 0
        return FilteredOfflineQueue(
            songs = playable,
            startIndex = finalStart,
            totalOriginalCount = songs.size,
            filteredOutCount = songs.size - playable.size,
        )
    }
}


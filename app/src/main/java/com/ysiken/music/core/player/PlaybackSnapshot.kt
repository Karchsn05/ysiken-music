package com.ysiken.music.core.player

/**
 * P2 (perf-audit) — persist penceresinin değişmez anlık görüntüsü: pencere
 * öğeleri + sıralı videoId'ler. [PlaybackWindowCache] tarafından timeline
 * başına bir kez üretilir.
 */
internal data class PlaybackWindowSnapshot<T>(
    val items: List<T>,
    val mediaIds: List<String>,
)

/**
 * P2 (perf-audit) — [PlaybackService.persistSnapshot] her 10 sn'de ve her şarkı
 * geçişinde pencereyi `player.getMediaItemAt(i)` ile baştan okuyordu; değişen
 * kuyrukta aynı öğeler imza için ve persist listesi için İKİ kez okunuyordu.
 *
 * ExoPlayer her playlist değişiminde (ekleme/silme/taşıma/setMediaItems) yeni
 * bir [androidx.media3.common.Timeline] nesnesi üretir; nesne KİMLİĞİ (===)
 * O(1) bir "kuyruk sürümü" anahtarıdır. Anahtar + pencere sınırları değişmedikçe
 * öğeler ve videoId'ler önbellekten döner. Davranış aynıdır: imza yine tüm
 * pencere kimliklerini ve kaynak atamalarını kapsar.
 *
 * [T] üretimde `MediaItem`, testte saf `String`'dir; Android bağımlılığı yoktur.
 */
internal class PlaybackWindowCache<T> {
    private var hasEntry = false
    private var timelineIdentity: Any? = null
    private var itemCount = -1
    private var from = -1
    private var to = -1
    private var snapshot = PlaybackWindowSnapshot<T>(emptyList(), emptyList())

    fun snapshotFor(
        timelineIdentity: Any?,
        itemCount: Int,
        from: Int,
        to: Int,
        idOf: (T) -> String,
        readItem: (Int) -> T,
    ): PlaybackWindowSnapshot<T> {
        if (hasEntry && this.timelineIdentity === timelineIdentity &&
            this.itemCount == itemCount && this.from == from && this.to == to
        ) {
            return snapshot
        }
        val items = ArrayList<T>(to - from)
        for (index in from until to) {
            items.add(readItem(index))
        }
        val mediaIds = ArrayList<String>(items.size)
        for (item in items) {
            mediaIds.add(idOf(item))
        }
        val fresh = PlaybackWindowSnapshot(items = items, mediaIds = mediaIds)
        snapshot = fresh
        this.timelineIdentity = timelineIdentity
        this.itemCount = itemCount
        this.from = from
        this.to = to
        hasEntry = true
        return fresh
    }
}

package com.ysiken.music.core.player

/**
 * P0 (perf-audit) — PLAYER olayına göre seçici yenileme planı (saf; unit test
 * kontratı — PlayerRefreshPlanTest).
 *
 * Eski davranış: [PlayerConnection.onEvents] içinde listelenen HER olayda
 * `refreshAll()` çağrılıyordu ve bu, kuyruğun TAMAMINI binder üzerinden
 * `getMediaItemAt(i)` ile yeniden okuyordu (O(N) IPC, Main dispatcher).
 * BUFFERING↔READY ve metadata gibi sık olaylar kalabalık kuyrukta ana iş
 * parçacığını meşgul ediyordu.
 *
 * Yeni sözleşme (kuyruk UI güncelliği korunur):
 * - `TIMELINE_CHANGED` (gerçek kuyruk değişimi) → tam rescan.
 * - `MEDIA_ITEM_TRANSITION` → yalnız `isCurrent` işaretleri senkronlanır;
 *   kuyruk boyutu/index uyuşmazsa çağıran tam rescan'e düşer.
 * - `MEDIA_METADATA_CHANGED` → yalnız çalan kuyruk girdisi tazelenir.
 * - `PLAYBACK_STATE_CHANGED` / `IS_PLAYING_CHANGED` → yalnız taşıma alanları.
 * - Shuffle/repeat → yalnız kendi alanları.
 */
internal data class PlayerRefreshPlan(
    val transport: Boolean = false,
    val shuffleMode: Boolean = false,
    val repeatMode: Boolean = false,
    val syncQueueCurrentIndex: Boolean = false,
    val patchCurrentQueueEntry: Boolean = false,
    val rescanQueue: Boolean = false,
    val refreshNowPlaying: Boolean = false,
) {
    /** Debounce penceresinde biriken olayların birleşimi (idempotent). */
    fun merge(other: PlayerRefreshPlan): PlayerRefreshPlan = PlayerRefreshPlan(
        transport = transport || other.transport,
        shuffleMode = shuffleMode || other.shuffleMode,
        repeatMode = repeatMode || other.repeatMode,
        syncQueueCurrentIndex = syncQueueCurrentIndex || other.syncQueueCurrentIndex,
        patchCurrentQueueEntry = patchCurrentQueueEntry || other.patchCurrentQueueEntry,
        rescanQueue = rescanQueue || other.rescanQueue,
        refreshNowPlaying = refreshNowPlaying || other.refreshNowPlaying,
    )
}

/** Controller yeniden bağlandığında ve ilk açılışta gereken tam yenileme. */
internal val PLAYER_REFRESH_FULL = PlayerRefreshPlan(
    transport = true,
    shuffleMode = true,
    repeatMode = true,
    syncQueueCurrentIndex = true,
    patchCurrentQueueEntry = true,
    rescanQueue = true,
    refreshNowPlaying = true,
)

/**
 * `onEvents` bayraklarını seçici yenileme planına çevirir. İlgili olay yoksa
 * null döner (çağıran hiçbir iş yapmaz).
 */
internal fun planPlayerRefresh(
    timelineChanged: Boolean = false,
    mediaItemTransition: Boolean = false,
    metadataChanged: Boolean = false,
    playbackStateChanged: Boolean = false,
    isPlayingChanged: Boolean = false,
    shuffleModeChanged: Boolean = false,
    repeatModeChanged: Boolean = false,
): PlayerRefreshPlan? {
    // Gerçek kuyruk değişimi (ekleme/silme/taşıma/restore) tek tam rescan noktasıdır.
    if (timelineChanged) return PLAYER_REFRESH_FULL
    if (!mediaItemTransition && !metadataChanged && !playbackStateChanged &&
        !isPlayingChanged && !shuffleModeChanged && !repeatModeChanged
    ) {
        return null
    }
    return PlayerRefreshPlan(
        transport = mediaItemTransition || metadataChanged || playbackStateChanged || isPlayingChanged,
        shuffleMode = shuffleModeChanged,
        repeatMode = repeatModeChanged,
        syncQueueCurrentIndex = mediaItemTransition,
        patchCurrentQueueEntry = metadataChanged,
        refreshNowPlaying = mediaItemTransition || metadataChanged,
    )
}

/**
 * [entries] içinde yalnız [currentIndex] girdisini `isCurrent=true`, diğerlerini
 * `false` yapar. Değişiklik yoksa null döner (gereksiz StateFlow emisyonu yok);
 * index aralık dışındaysa null (çağıran tam rescan'e düşer).
 */
internal fun markCurrentQueueEntry(
    entries: List<QueueEntry>,
    currentIndex: Int,
): List<QueueEntry>? {
    if (currentIndex !in entries.indices) return null
    var changed = false
    val updated = entries.mapIndexed { index, entry ->
        val shouldBeCurrent = index == currentIndex
        if (entry.isCurrent == shouldBeCurrent) {
            entry
        } else {
            changed = true
            entry.copy(isCurrent = shouldBeCurrent)
        }
    }
    return if (changed) updated else null
}

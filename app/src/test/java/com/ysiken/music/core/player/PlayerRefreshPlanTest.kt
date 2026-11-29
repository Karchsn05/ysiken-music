package com.ysiken.music.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P0 (perf-audit) — [planPlayerRefresh] ve [markCurrentQueueEntry] saf karar
 * kontratı. Amaç: `PlayerConnection` her PLAYER olayında tam kuyruk rescan
 * yapmasın; tam rescan yalnız TIMELINE_CHANGED'de koşsun, kuyruk UI'sının
 * `isCurrent` bilgisi ve çalan parça görünümü kaybolmasın.
 */
class PlayerRefreshPlanTest {

    private fun entry(id: String, current: Boolean = false, occurrence: Int = 0) = QueueEntry(
        videoId = id,
        title = "Title $id",
        artist = "Artist $id",
        thumbnail = "thumb-$id",
        durationSec = 42L,
        isCurrent = current,
        occurrence = occurrence,
    )

    @Test
    fun `timeline degisimi tam rescan planlar`() {
        val plan = planPlayerRefresh(timelineChanged = true)!!
        assertTrue(plan.rescanQueue)
        assertTrue(plan.transport)
        assertTrue(plan.shuffleMode)
        assertTrue(plan.repeatMode)
        assertTrue(plan.refreshNowPlaying)
    }

    @Test
    fun `sadece playback state degisimi kuyrugu rescan etmez`() {
        val plan = planPlayerRefresh(playbackStateChanged = true)!!
        assertTrue(plan.transport)
        assertFalse(plan.rescanQueue)
        assertFalse(plan.syncQueueCurrentIndex)
        assertFalse(plan.patchCurrentQueueEntry)
        assertFalse(plan.refreshNowPlaying)
    }

    @Test
    fun `sadece is playing degisimi kuyrugu rescan etmez`() {
        val plan = planPlayerRefresh(isPlayingChanged = true)!!
        assertTrue(plan.transport)
        assertFalse(plan.rescanQueue)
        assertFalse(plan.refreshNowPlaying)
    }

    @Test
    fun `sarki gecisi tam rescan yerine current index senkronu ister`() {
        val plan = planPlayerRefresh(mediaItemTransition = true)!!
        assertTrue(plan.transport)
        assertTrue(plan.syncQueueCurrentIndex)
        assertTrue(plan.refreshNowPlaying)
        assertFalse(plan.rescanQueue)
        assertFalse(plan.patchCurrentQueueEntry)
    }

    @Test
    fun `metadata degisimi yalniz calan kuyruk girdisini tazeler`() {
        val plan = planPlayerRefresh(metadataChanged = true)!!
        assertTrue(plan.transport)
        assertTrue(plan.patchCurrentQueueEntry)
        assertTrue(plan.refreshNowPlaying)
        assertFalse(plan.rescanQueue)
        assertFalse(plan.syncQueueCurrentIndex)
    }

    @Test
    fun `shuffle ve repeat yalniz kendi alanlarini tazeler`() {
        val plan = planPlayerRefresh(shuffleModeChanged = true, repeatModeChanged = true)!!
        assertTrue(plan.shuffleMode)
        assertTrue(plan.repeatMode)
        assertFalse(plan.transport)
        assertFalse(plan.rescanQueue)
        assertFalse(plan.refreshNowPlaying)
    }

    @Test
    fun `ilgisiz olay yoksa plan null`() {
        assertNull(planPlayerRefresh())
    }

    @Test
    fun `debounce birlesimi bayraklari kaybetmez`() {
        val merged = planPlayerRefresh(isPlayingChanged = true)!!
            .merge(planPlayerRefresh(mediaItemTransition = true)!!)
            .merge(planPlayerRefresh(metadataChanged = true)!!)
        assertTrue(merged.transport)
        assertTrue(merged.syncQueueCurrentIndex)
        assertTrue(merged.patchCurrentQueueEntry)
        assertTrue(merged.refreshNowPlaying)
        assertFalse(merged.rescanQueue)
    }

    @Test
    fun `timeline birlesimi tam rescan baskınligini korur`() {
        val merged = planPlayerRefresh(isPlayingChanged = true)!!
            .merge(planPlayerRefresh(timelineChanged = true)!!)
        assertEquals(PLAYER_REFRESH_FULL, merged)
        assertTrue(merged.rescanQueue)
    }

    @Test
    fun `tam plan tum alanlari kapsar`() {
        assertEquals(
            PlayerRefreshPlan(
                transport = true,
                shuffleMode = true,
                repeatMode = true,
                syncQueueCurrentIndex = true,
                patchCurrentQueueEntry = true,
                rescanQueue = true,
                refreshNowPlaying = true,
            ),
            PLAYER_REFRESH_FULL,
        )
    }

    @Test
    fun `current index degisince yalniz isaretler guncellenir`() {
        val entries = listOf(entry("a", current = true), entry("b"), entry("c"))

        val updated = markCurrentQueueEntry(entries, currentIndex = 2)

        assertTrue(updated != null)
        val nonNull = updated!!
        assertEquals(listOf(false, false, true), nonNull.map { it.isCurrent })
        // Girdi alanlari korunur (occurrence/thumbnail/sure dahil).
        assertEquals(entries.map { it.copy(isCurrent = false) }, nonNull.map { it.copy(isCurrent = false) })
        assertEquals(0, nonNull[0].occurrence)
        assertEquals("thumb-a", nonNull[0].thumbnail)
    }

    @Test
    fun `current index ayniysa gereksiz liste uretilmez`() {
        val entries = listOf(entry("a"), entry("b", current = true), entry("c"))
        assertNull(markCurrentQueueEntry(entries, currentIndex = 1))
    }

    @Test
    fun `gecersiz current index null doner`() {
        val entries = listOf(entry("a", current = true))
        assertNull(markCurrentQueueEntry(entries, currentIndex = -1))
        assertNull(markCurrentQueueEntry(entries, currentIndex = 1))
        assertNull(markCurrentQueueEntry(emptyList(), currentIndex = 0))
    }
}

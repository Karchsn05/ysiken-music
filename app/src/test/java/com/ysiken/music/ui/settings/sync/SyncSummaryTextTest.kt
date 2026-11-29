package com.ysiken.music.ui.settings.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class SyncSummaryTextTest {

    private val zone = ZoneId.of("Europe/Istanbul")
    private val now = ZonedDateTime.of(2026, 10, 22, 15, 0, 0, 0, zone)
        .toInstant()
        .toEpochMilli()

    @Test
    fun `no previous sync returns null`() {
        assertNull(
            formatLastSyncSummary(
                lastSyncAtMillis = 0L,
                songCount = 0,
                playlistCount = 0,
                nowMillis = now,
                zoneId = zone,
            ),
        )
    }

    @Test
    fun `today sync includes time songs and playlists`() {
        val at = ZonedDateTime.of(2026, 10, 22, 13, 10, 0, 0, zone)
            .toInstant()
            .toEpochMilli()

        val text = formatLastSyncSummary(
            lastSyncAtMillis = at,
            songCount = 184,
            playlistCount = 8,
            nowMillis = now,
            zoneId = zone,
        )

        assertEquals("Son eşitleme: Bugün 13:10 — 184 şarkı, 8 çalma listesi", text)
    }

    @Test
    fun `yesterday is labelled and partial result is marked`() {
        val at = ZonedDateTime.of(2026, 10, 21, 9, 5, 0, 0, zone)
            .toInstant()
            .toEpochMilli()

        val text = formatLastSyncSummary(
            lastSyncAtMillis = at,
            songCount = 3,
            playlistCount = 0,
            partial = true,
            nowMillis = now,
            zoneId = zone,
        )

        assertTrue(text!!.startsWith("Son eşitleme: Dün 09:05 — 3 şarkı"))
        assertTrue(text.endsWith("(kısmi)"))
    }

    @Test
    fun `older sync uses full date`() {
        val at = ZonedDateTime.of(2026, 9, 1, 18, 30, 0, 0, zone)
            .toInstant()
            .toEpochMilli()

        val text = formatLastSyncSummary(
            lastSyncAtMillis = at,
            songCount = 0,
            playlistCount = 2,
            nowMillis = now,
            zoneId = zone,
        )

        assertEquals("Son eşitleme: 01.09.2026 18:30 — 2 çalma listesi", text)
    }
}

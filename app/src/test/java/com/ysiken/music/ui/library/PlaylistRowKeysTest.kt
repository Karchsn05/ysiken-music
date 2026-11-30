package com.ysiken.music.ui.library

import org.junit.Assert.assertEquals
import com.ysiken.music.ui.components.keyedSongRows
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PlaylistDetailScreen hızlı kaydırma çökmesi regresyon testi.
 *
 * Eski desen: `items(count = songs.size, key = { songs[it].videoId })`
 * - liste küçülünce eski indeksle `songs[it]` → IndexOutOfBoundsException
 * - aynı videoId iki kez → duplicate key → IllegalArgumentException
 * Yeni desen: anahtar ve içerik aynı satır modelinden gelir.
 */
class PlaylistRowKeysTest {

    private fun row(videoId: String) = mapOf("videoId" to videoId)

    @Test
    fun `300 sarki icin 300 benzersiz anahtar uretilir`() {
        val songs = (1..300).map { row("vid$it") }

        val rows = keyedSongRows(songs) { it["videoId"] }

        assertEquals(300, rows.size)
        assertEquals(300, rows.map { it.key }.toSet().size)
        assertEquals((0 until 300).toList(), rows.map { it.index })
        rows.forEachIndexed { i, r -> assertEquals(songs[i], r.item) }
    }

    @Test
    fun `ayni videoId iki kez gelse de anahtarlar cakismaz`() {
        val songs = listOf(row("dup"), row("other"), row("dup"), row("dup"))

        val keys = keyedSongRows(songs) { it["videoId"] }.map { it.key }

        assertEquals(songs.size, keys.size)
        assertEquals(songs.size, keys.toSet().size)
        assertEquals(listOf("dup", "other", "dup#1", "dup#2"), keys)
    }

    @Test
    fun `bos veya null videoId guvenli anahtar alir`() {
        val rows = keyedSongRows(listOf(row(""), row("ok"), row(""))) { it["videoId"] }

        assertEquals(3, rows.map { it.key }.toSet().size)
        assertTrue(rows.first().key.startsWith("row#"))
    }

    @Test
    fun `liste 300 den 60 a dusunce eski indeks erisimi yok`() {
        val full = keyedSongRows((1..300).map { row("vid$it") }) { it["videoId"] }
        // Yeni model yalnız güncel pencereyi taşır; Compose key/item okuması
        // bu modelden yapılır, dış listeye indeksle erişilmez.
        val shrunk = keyedSongRows((1..60).map { row("vid$it") }) { it["videoId"] }

        assertEquals(60, shrunk.size)
        shrunk.forEachIndexed { i, r -> assertEquals(i, r.index) }
        // Eski kod 300. satırı küçülmüş listede arasa çökerdi; artık getOrNull null döner.
        assertNull(shrunk.getOrNull(299))
        assertEquals("vid300", full[299].key)
    }
}

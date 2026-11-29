package com.ysiken.music.ui.player

import com.ysiken.music.core.player.QueueEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RR-UI-FIX1 — belgelenmiş kuyruk çökme-fix'inin (IndexOutOfBoundsException;
 * PlayerScreen.kt içindeki QueueVisualState dokümanına bak) birim test kontratı:
 * tek-snapshot görsel durum + tekrara dayanıklı anahtar üretimi + sınır-güvenli
 * satır anahtarı fallback'i. Bu test olmadıkça extend/reorder yollarında sessiz
 * regresyon riski taşıyordu (explorer_ui_1 bulgusu P1-3).
 */
class QueueVisualStateTest {

    @Test
    fun `duplicate videoIds get unique per-occurrence keys`() {
        val state = queueVisualOf(
            listOf(entry("a"), entry("b"), entry("a"), entry("a")),
        )

        assertEquals(listOf("a#0", "b#0", "a#1", "a#2"), state.keys)
        // TEK-snapshot invariant: anahtar sayısı listeyle birebir.
        assertEquals(state.items.size, state.keys.size)
    }

    @Test
    fun `keys stay unique when every entry repeats one videoId 300 times`() {
        val state = queueVisualOf((0 until 300).map { entry("repeat") })

        assertEquals(300, state.keys.size)
        // LazyColumn çökme-fix'inin temel sözü: anahtar tekrarsızlığı.
        assertEquals(state.keys.size, state.keys.toSet().size)
        assertEquals("repeat#299", state.keys.last())
    }

    @Test
    fun `moving an entry keeps its key following the entry`() {
        val before = queueVisualOf(listOf(entry("a"), entry("b"), entry("a")))
        val after = queueVisualOf(listOf(entry("a"), entry("a"), entry("b")))

        // "b" taşınınca anahtarı "b#0" olarak parçayla birlikte gezer; ikinci
        // "a" bulunduğu her konumda "a#1" kalır (tekrar sayacı POZİSYONA değil
        // parçaya bağlı) → reorder'da anahtar çakışması YOK.
        assertEquals(listOf("a#0", "a#1", "b#0"), after.keys)
        assertEquals(
            before.items.map { it.videoId }.sorted(),
            after.items.map { it.videoId }.sorted(),
        )
    }

    @Test
    fun `empty queue produces empty visual state`() {
        val state = queueVisualOf(emptyList())

        assertTrue(state.items.isEmpty())
        assertTrue(state.keys.isEmpty())
    }

    @Test
    fun `visual state snapshot carries the very list it was built from`() {
        val items = listOf(entry("x"), entry("y"))

        val state = queueVisualOf(items)

        // Çökmenin kök nedeni iki AYRI state'ti; kontrat: liste + anahtarlar
        // aynı snapshot nesnesinde YOLDAŞ olur.
        assertEquals(items, state.items)
        assertEquals(items.size, state.keys.size)
    }

    @Test
    fun `row key resolves fresh keys and falls back without collision`() {
        val state = queueVisualOf(listOf(entry("a"), entry("a"), entry("b")))
        val displayed = listOf(0, 1, 2)

        // Gerçek anahtar yolu: görüntülenen index → taze anahtar.
        assertEquals("a#0", queueRowKeyFor(state.keys, displayed, 0))
        assertEquals("a#1", queueRowKeyFor(state.keys, displayed, 1))
        assertEquals("b#0", queueRowKeyFor(state.keys, displayed, 2))
        // Görüntü-eşlemesi bayat/kısa → ham listIdx'e güvenli düşüş.
        assertEquals("b#0", queueRowKeyFor(state.keys, listOf(2), 0))
        // Anahtar listesi bayat/kısa → sınır-güvenli fallback.
        assertEquals("queueRow#2", queueRowKeyFor(emptyList(), displayed, 2))
        assertEquals("queueRow#0", queueRowKeyFor(emptyList(), emptyList(), 0))
        // Fallback asla gerçek anahtar kümesiyle çakışmaz ("videoId#tekrar" biçimi).
        assertTrue(state.keys.none { it.startsWith("queueRow#") })
        assertTrue(
            (0..2).map { queueRowKeyFor(emptyList(), displayed, it) }.toSet().size == 3,
        )
    }

    private fun entry(videoId: String, isCurrent: Boolean = false) = QueueEntry(
        videoId = videoId,
        title = "Title $videoId",
        artist = "Artist",
        thumbnail = "thumb-$videoId",
        durationSec = 180L,
        isCurrent = isCurrent,
    )
}

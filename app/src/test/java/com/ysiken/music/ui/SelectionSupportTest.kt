package com.ysiken.music.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * REV10 Görev C (K8) — Set-tabanlı seçim toggle'ı SAF çekirdek testleri.
 * [toggleSelectionId] PlaylistDetailViewModel VE LibraryViewModel tarafından
 * paylaşılan TEK doğruluk kaynağıdır (kopya yok — çoklu-kopya avı kapanışı).
 */
class SelectionSupportTest {

    @Test
    fun `boş kümeden toggle ekler ve seçim modu açılır`() {
        val next = toggleSelectionId(emptySet(), "a")
        assertEquals(setOf("a"), next)
        assertTrue(next.isNotEmpty()) // mod = küme boş değil
    }

    @Test
    fun `kümede varken toggle çıkarır`() {
        val next = toggleSelectionId(setOf("a", "b"), "a")
        assertEquals(setOf("b"), next)
    }

    @Test
    fun `son seçim kalkınca küme boşalır ve mod kapanır`() {
        val next = toggleSelectionId(setOf("a"), "a")
        assertTrue(next.isEmpty())
    }

    @Test
    fun `toggle orijinal kümeyi mutasyonla bozmaz`() {
        val current = setOf("a", "b")
        toggleSelectionId(current, "c")
        assertEquals(setOf("a", "b"), current)
        assertFalse(current.contains("c"))
    }
}

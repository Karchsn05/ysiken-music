package com.ysiken.music.data.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcParserTest {

    @Test
    fun `parses standard lrc lines sorted by time`() {
        val lrc = """
            [00:12.50]İkinci satır
            [00:03.10]İlk satır
            [01:02.00]Üçüncü satır
        """.trimIndent()
        val lines = LrcParser.parse(lrc)
        assertEquals(3, lines.size)
        assertEquals(3100L, lines[0].timeMs)
        assertEquals("İlk satır", lines[0].text)
        assertEquals(12500L, lines[1].timeMs)
        assertEquals(62000L, lines[2].timeMs)
    }

    @Test
    fun `supports colon and dot fraction formats`() {
        val lines = LrcParser.parse("[00:05:250]a\n[00:06.75]b")
        assertEquals(5250L, lines[0].timeMs)
        assertEquals(6750L, lines[1].timeMs)
    }

    @Test
    fun `timestamps beyond two minute digits round-trip without overflowing`() {
        val longTrackLine = LyricLine(6_000_000L, "uzun parça")
        val formatted = LrcParser.format(listOf(longTrackLine))
        assertTrue(formatted.startsWith("[100:00.00]"))
        assertEquals(listOf(longTrackLine), LrcParser.parse(formatted))
        val maximumTimestamp = LyricLine(Long.MAX_VALUE, "son sınır")
        assertEquals(listOf(maximumTimestamp), LrcParser.parse(LrcParser.format(listOf(maximumTimestamp))))
        assertTrue(LrcParser.parse("[153722867280912:59.999]taşma").isEmpty())
    }

    @Test
    fun `malformed lines are skipped`() {
        val lines = LrcParser.parse("geçersiz\n[xx:yy]bozuk\n[00:60.00]saniye sınırı\n[00:01.00]geçerli")
        assertEquals(1, lines.size)
        assertEquals("geçerli", lines[0].text)
    }

    @Test
    fun `activeLineIndex finds current line by position`() {
        val lyrics = SyncedLyrics(
            lines = listOf(
                LyricLine(0, "bir"),
                LyricLine(10_000, "iki"),
                LyricLine(30_000, "üç"),
            ),
            plainLyrics = null,
        )
        assertEquals(0, lyrics.activeLineIndex(0))
        assertEquals(0, lyrics.activeLineIndex(9_999))
        assertEquals(1, lyrics.activeLineIndex(10_000))
        assertEquals(2, lyrics.activeLineIndex(99_000))
        assertTrue(lyrics.activeLineIndex(-1) == -1 || lyrics.activeLineIndex(-1) == 0)
    }

    @Test
    fun `empty lyrics yield empty parse`() {
        assertEquals(0, LrcParser.parse("").size)
        assertEquals(0, LrcParser.parse("[ar:Sanatçı]\n[ti:Şarkı]").size)
    }

    @Test
    fun `duplicate timestamps preserve simultaneous line timing and source order`() {
        val lines = LrcParser.parse("[00:10.00]bir\n[00:10.00]iki")
        assertEquals(2, lines.size)
        assertEquals(10000L, lines[0].timeMs)
        assertEquals(10000L, lines[1].timeMs)
        assertEquals("bir", lines[0].text)
        assertEquals("iki", lines[1].text)
        assertEquals(1, SyncedLyrics(lines, null).activeLineIndex(10_000L))
    }

    @Test
    fun `multiple leading timestamps produce separate lines with clean text`() {
        val lines = LrcParser.parse("[00:12.00][01:30.00]söz")
        assertEquals(2, lines.size)
        assertEquals(12000L, lines[0].timeMs)
        assertEquals("söz", lines[0].text)
        assertEquals(90000L, lines[1].timeMs)
        assertEquals("söz", lines[1].text)
    }
}

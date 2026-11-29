package com.ysiken.music.core.network.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParseHelpersTest {

    @Test
    fun `lowRes repairs previously corrupted urls and stays idempotent`() {
        val raw = "https://i.ytimg.com/vi/abc123/mqdefault.jpg?sqp=-oay&rs=xyz"
        val once = lowResThumbnail(raw)
        val twice = lowResThumbnail(once)
        val triple = lowResThumbnail("https://i.ytimg.com/vi/abc123/mqmqmqdefault.jpg")

        assertEquals("https://i.ytimg.com/vi/abc123/mqdefault.jpg?sqp=-oay&rs=xyz", once)
        assertEquals(once, twice)
        assertEquals("https://i.ytimg.com/vi/abc123/mqdefault.jpg", triple)
    }

    @Test
    fun `highRes normalizes every variant including stacked corruption`() {
        assertEquals(
            "https://i.ytimg.com/vi/abc/maxresdefault.jpg",
            highResThumbnail("https://i.ytimg.com/vi/abc/hqdefault.jpg"),
        )
        assertEquals(
            "https://i.ytimg.com/vi/abc/maxresdefault.jpg",
            highResThumbnail("https://i.ytimg.com/vi/abc/default.jpg"),
        )
        assertEquals(
            "https://i.ytimg.com/vi/abc/maxresdefault.jpg?sqp=1",
            highResThumbnail("https://i.ytimg.com/vi/abc/mqmaxresmaxresdefault.jpg?sqp=1"),
        )
        // already high-res stays put
        assertEquals(
            "https://i.ytimg.com/vi/abc/maxresdefault.jpg",
            highResThumbnail("https://i.ytimg.com/vi/abc/maxresdefault.jpg"),
        )
    }

    @Test
    fun `ytimg hq720 variant is handled`() {
        assertEquals("https://i.ytimg.com/vi/abc/mqdefault.jpg", lowResThumbnail("https://i.ytimg.com/vi/abc/hq720.jpg"))
        assertEquals("https://i.ytimg.com/vi/abc/maxresdefault.jpg", highResThumbnail("https://i.ytimg.com/vi/abc/hq720.webp"))
    }

    @Test
    fun `googleusercontent urls rewrite size params idempotently`() {
        val url = "https://yt3.googleusercontent.com/xyz=w120-h120-p-k-no-nu"
        val low = lowResThumbnail(url)
        assertEquals("https://yt3.googleusercontent.com/xyz=w226-h226-l90-rj", low)
        assertEquals(low, lowResThumbnail(low))
        val high = highResThumbnail(url)
        assertEquals("https://yt3.googleusercontent.com/xyz=w1200-h1200-l90-rj", high)
        assertEquals(high, highResThumbnail(high))
    }

    @Test
    fun `blank and foreign urls pass through untouched`() {
        assertEquals("", lowResThumbnail(""))
        assertEquals("https://example.com/cover.jpg", lowResThumbnail("https://example.com/cover.jpg"))
        assertEquals("https://example.com/cover.jpg", highResThumbnail("https://example.com/cover.jpg"))
    }

    @Test
    fun `regex never matches outside the filename segment`() {
        val url = "https://i.ytimg.com/vi/abc/mqdefault.jpg?sqp=AAdefaultBB"
        // sqp param is base64 (no dots), so no accidental rewrite there
        assertFalse(highResThumbnail(url).contains("maxresdefault.jpg?sqp=AAdefaultBBmaxres"))
    }

    @Test
    fun `parseDuration handles minute and hour forms`() {
        assertEquals(201L, parseDuration("3:21"))
        assertEquals(3671L, parseDuration("1:01:11"))
        assertEquals(0L, parseDuration("n/a"))
        assertEquals(0L, parseDuration(null))
    }
}
